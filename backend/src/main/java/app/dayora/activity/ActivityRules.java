package app.dayora.activity;

import static app.dayora.activity.ActivityTypes.*;

import app.dayora.focus.application.FocusService;
import app.dayora.focus.domain.FocusSession;
import app.dayora.push.AccountEvents;
import app.dayora.sync.SyncConflict;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Max;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class ActivityRules {
  enum Mode { BLOCK_NOW, SCHEDULE, DAILY_LIMIT, SESSION_LIMIT, FOCUS }

  record Schedule(@NotBlank @Size(max=64) String timezone, @NotNull LocalTime startsAt, @NotNull LocalTime endsAt,
                  @NotNull @Size(min=1,max=7) List<@NotNull Integer> weekdays) {}
  record Input(UUID deviceId, @NotNull TargetType targetType, @NotBlank @Size(max=253) String target,
               @NotNull Mode mode, @NotNull Boolean enabled, Instant until, @jakarta.validation.Valid Schedule schedule,
               Integer limitSeconds, @Size(max=64) String limitTimezone) {}
  record Rule(UUID id, UUID deviceId, TargetType targetType, String target, Mode mode, boolean enabled, Instant until,
              Schedule schedule, Integer limitSeconds, String limitTimezone, long revision) {}
  record DailyLimit(@NotNull @Min(1) @Max(86_400) Integer limitSeconds, @NotBlank @Size(max=64) String timezone) {}
  record EffectiveRule(Rule rule, boolean blockingNow, boolean requiresLocalUsage) {}
  record Policy(UUID deviceId, boolean syncEnabled, Instant evaluatedAt, boolean focusRunning,
                List<EffectiveRule> rules, List<ActivityRecords.TargetInput> exclusions) {}

  private static final RowMapper<Rule> RULE = (row, i) -> {
    Mode mode = Mode.valueOf(row.getString("mode"));
    String zone = row.getString("timezone");
    OffsetDateTime until = row.getObject("until_at", OffsetDateTime.class);
    Schedule schedule = null;
    if (mode == Mode.SCHEDULE) {
      var days = row.getArray("weekdays");
      try {
        schedule = new Schedule(zone, row.getObject("starts_at", LocalTime.class), row.getObject("ends_at", LocalTime.class),
            Arrays.stream((Object[]) days.getArray()).map(day -> ((Number) day).intValue()).toList());
      } finally {
        days.free();
      }
    }
    return new Rule(row.getObject("id", UUID.class), row.getObject("device_id", UUID.class),
        TargetType.valueOf(row.getString("target_type")), row.getString("target"), mode, row.getBoolean("enabled"),
        until == null ? null : until.toInstant(), schedule, row.getObject("limit_seconds", Integer.class),
        mode == Mode.DAILY_LIMIT ? zone : null, row.getLong("revision"));
  };
  private static final String DEVICE_DAILY_LIMIT = " where owner_id=? and device_id=? and target=? and target_type='APP' and mode='DAILY_LIMIT'";

  private final JdbcTemplate jdbc;
  private final ActivityRecords records;
  private final AccountEvents events;
  private final FocusService focus;

  ActivityRules(JdbcTemplate jdbc, ActivityRecords records, AccountEvents events, FocusService focus) {
    this.jdbc = jdbc;
    this.records = records;
    this.events = events;
    this.focus = focus;
  }

  @Transactional(readOnly=true)
  public List<Rule> list(UUID owner) {
    return jdbc.query("select * from activity_rule where owner_id=? order by id", RULE, owner);
  }

  public Rule create(UUID owner, Input input) { return save(owner, UUID.randomUUID(), null, input); }

  public Rule update(UUID owner, UUID id, long revision, Input input) { return save(owner, id, revision, input); }

  private Rule save(UUID owner, UUID id, Long revision, Input input) {
    events.lock(owner);
    return saveLocked(owner, id, revision, input);
  }

  public void setDailyLimit(UUID owner, UUID device, String app, DailyLimit limit) {
    events.lock(owner);
    records.device(owner, device);
    var target = Target.of(TargetType.APP, app).value();
    if (limit == null) {
      if (jdbc.update("delete from activity_rule" + DEVICE_DAILY_LIMIT, owner, device, target) > 0) events.invalidate(owner);
      return;
    }
    var previous = jdbc.query("select * from activity_rule" + DEVICE_DAILY_LIMIT + " order by id", RULE, owner, device, target)
        .stream().findFirst().orElse(null);
    var input = new Input(device, TargetType.APP, target, Mode.DAILY_LIMIT, true, null, null,
        limit.limitSeconds(), ZoneId.of(limit.timezone()).getId());
    if (previous == null) {
      saveLocked(owner, UUID.randomUUID(), null, input);
      return;
    }
    int duplicates = jdbc.update("delete from activity_rule" + DEVICE_DAILY_LIMIT + " and id<>?", owner, device, target, previous.id());
    if (!previous.enabled() || !previous.limitSeconds().equals(input.limitSeconds()) || !previous.limitTimezone().equals(input.limitTimezone())) {
      saveLocked(owner, previous.id(), previous.revision(), input);
    } else if (duplicates > 0) events.invalidate(owner);
  }

  private Rule saveLocked(UUID owner, UUID id, Long revision, Input input) {
    Target target = Target.of(input.targetType(), input.target());
    if (target.type() == TargetType.DEVICE) throw new IllegalArgumentException("device state cannot be blocked");
    if (input.deviceId() != null) records.device(owner, input.deviceId());
    validate(input);
    Schedule schedule = input.schedule();
    String zone = schedule != null ? ZoneId.of(schedule.timezone()).getId() :
        input.mode() == Mode.DAILY_LIMIT ? ZoneId.of(input.limitTimezone() == null ? "UTC" : input.limitTimezone()).getId() : null;
    String weekdays = schedule == null ? null : new TreeSet<>(schedule.weekdays()).stream()
        .map(String::valueOf).collect(Collectors.joining(",", "{", "}"));
    Object[] values = {input.deviceId(), target.type().name(), target.value(), input.mode().name(),
        input.enabled(), utc(input.until()), zone, schedule == null ? null : schedule.startsAt(),
        schedule == null ? null : schedule.endsAt(), weekdays, input.limitSeconds(), owner, id};
    if (revision == null) {
      jdbc.update("""
          insert into activity_rule(device_id,target_type,target,mode,enabled,until_at,timezone,starts_at,ends_at,weekdays,
            limit_seconds,owner_id,id) values (?,?,?,?,?,?,?,?,?,?::smallint[],?,?,?)
          """, values);
    } else {
      Object[] args = Arrays.copyOf(values, values.length+1);
      args[values.length] = revision;
      if (jdbc.update("""
          update activity_rule set device_id=?,target_type=?,target=?,mode=?,enabled=?,until_at=?,timezone=?,
            starts_at=?,ends_at=?,weekdays=?::smallint[],limit_seconds=?,revision=revision+1
          where owner_id=? and id=? and revision=?
          """, args) != 1) throw missingOrStale(owner, id);
    }
    events.invalidate(owner);
    return get(owner, id);
  }

  public void delete(UUID owner, UUID id, long revision) {
    events.lock(owner);
    if (jdbc.update("delete from activity_rule where owner_id=? and id=? and revision=?", owner, id, revision) != 1) {
      throw missingOrStale(owner,id);
    }
    events.invalidate(owner);
  }

  private RuntimeException missingOrStale(UUID owner, UUID id) {
    get(owner,id);
    return new SyncConflict();
  }

  private Rule get(UUID owner, UUID id) {
    return jdbc.query("select * from activity_rule where owner_id=? and id=?", RULE, owner, id)
        .stream().findFirst().orElseThrow(NoSuchElementException::new);
  }

  private void validate(Input input) {
    boolean limit = input.mode() == Mode.DAILY_LIMIT || input.mode() == Mode.SESSION_LIMIT;
    if ((input.schedule() != null) != (input.mode() == Mode.SCHEDULE) || limit != (input.limitSeconds() != null)
        || (input.limitSeconds() != null && (input.limitSeconds() < 1 || input.limitSeconds() > 86_400))
        || (input.limitTimezone() != null && input.mode() != Mode.DAILY_LIMIT)
        || (input.until() != null && input.mode() != Mode.BLOCK_NOW)) {
      throw new IllegalArgumentException("invalid options for activity rule");
    }
    if (input.until() != null) Range.of(Instant.parse("2000-01-01T00:00:00Z"), input.until());
    if (input.schedule() != null) {
      Schedule schedule = input.schedule();
      if (schedule.startsAt().equals(schedule.endsAt()) || schedule.weekdays().stream().anyMatch(day -> day < 1 || day > 7)
          || schedule.startsAt().getNano() != 0 || schedule.endsAt().getNano() != 0) {
        throw new IllegalArgumentException("invalid schedule");
      }
    }
  }

  public Policy policy(UUID owner, UUID device) {
    var settings = records.device(owner, device);
    boolean focusRunning = focus.current(owner)
        .filter(session -> session.state() == FocusSession.State.RUNNING && session.phase() == FocusSession.Phase.FOCUS)
        .isPresent();
    Instant now = Instant.now();
    var rules = jdbc.query("""
        select * from activity_rule where owner_id=? and (device_id is null or device_id=?) order by id
        """, RULE, owner, device);
    return new Policy(device, settings.syncEnabled(), now, focusRunning,
        rules.stream().map(rule -> new EffectiveRule(rule, active(rule, now, focusRunning),
            rule.enabled() && (rule.mode() == Mode.DAILY_LIMIT || rule.mode() == Mode.SESSION_LIMIT))).toList(),
        records.exclusions(owner));
  }

  static boolean active(Rule rule, Instant now, boolean focusRunning) {
    if (!rule.enabled()) return false;
    return switch (rule.mode()) {
      case BLOCK_NOW -> rule.until() == null || now.isBefore(rule.until());
      case FOCUS -> focusRunning;
      case DAILY_LIMIT, SESSION_LIMIT -> false; // The device applies the limit using its local usage.
      case SCHEDULE -> inSchedule(rule.schedule(), now);
    };
  }

  private static boolean inSchedule(Schedule schedule, Instant now) {
    var local = now.atZone(ZoneId.of(schedule.timezone()));
    var time = local.toLocalTime();
    boolean beforeEnd = time.isBefore(schedule.endsAt());
    boolean afterStart = !time.isBefore(schedule.startsAt());
    if (schedule.startsAt().isBefore(schedule.endsAt())) {
      return afterStart && beforeEnd && schedule.weekdays().contains(local.getDayOfWeek().getValue());
    }
    return (afterStart && schedule.weekdays().contains(local.getDayOfWeek().getValue()))
        || (beforeEnd && schedule.weekdays().contains(local.minusDays(1).getDayOfWeek().getValue()));
  }
}
