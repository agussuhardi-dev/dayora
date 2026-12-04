package app.dayora.activity;

import static app.dayora.activity.ActivityTypes.*;

import app.dayora.push.AccountEvents;
import app.dayora.sync.SyncConflict;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
class ActivityRecords {
  record DeviceInput(@NotBlank @Size(max=100) String name, @NotNull Platform platform, @NotNull Boolean syncEnabled) {}
  record Device(UUID id, String name, Platform platform, boolean syncEnabled) {}
  record Input(@NotNull UUID id, @NotNull Kind kind, @NotNull TargetType targetType,
               @NotBlank @Size(max=253) String target, @Size(max=253) String application, Category category, @NotNull Instant startedAt, Instant endedAt) {}
  record Batch(@Size(min=1,max=500) @NotNull List<@NotNull @Valid Input> events) {}
  record Result(int stored, int duplicates, int ignored) {}
  record TargetInput(@NotNull TargetType targetType, @NotBlank @Size(max=253) String target) {}
  record PurgeResult(int deleted) {}

  private static final RowMapper<Device> DEVICE = (row, i) -> new Device(row.getObject("id", UUID.class),
      row.getString("name"), Platform.valueOf(row.getString("platform")), row.getBoolean("sync_enabled"));
  private static final RowMapper<Input> EVENT = (row, i) -> new Input(row.getObject("id", UUID.class),
      Kind.valueOf(row.getString("kind")), TargetType.valueOf(row.getString("target_type")), row.getString("target"), row.getString("application"),
      Category.valueOf(row.getString("category")), row.getObject("started_at", OffsetDateTime.class).toInstant(),
      instant(row.getObject("ended_at", OffsetDateTime.class)));

  private static Instant instant(OffsetDateTime time) { return time == null ? null : time.toInstant(); }

  private final JdbcTemplate jdbc;
  private final AccountEvents events;

  ActivityRecords(JdbcTemplate jdbc, AccountEvents events) {
    this.jdbc = jdbc;
    this.events = events;
  }

  @Transactional(readOnly=true)
  public List<Device> devices(UUID owner) {
    return jdbc.query("select * from activity_device where owner_id=? order by created_at,id", DEVICE, owner);
  }

  Device device(UUID owner, UUID id) {
    return jdbc.query("select * from activity_device where owner_id=? and id=?", DEVICE, owner, id)
        .stream().findFirst().orElseThrow(NoSuchElementException::new);
  }

  public Device saveDevice(UUID owner, UUID id, DeviceInput input) {
    events.lock(owner);
    jdbc.update("""
        insert into activity_device(owner_id,id,name,platform,sync_enabled) values (?,?,?,?,?)
        on conflict(owner_id,id) do update set name=excluded.name,platform=excluded.platform,
          sync_enabled=excluded.sync_enabled,updated_at=now()
        """, owner, id, input.name().strip(), input.platform().name(), input.syncEnabled());
    return device(owner, id);
  }

  public Result ingest(UUID owner, UUID deviceId, Batch batch) {
    events.lock(owner);
    if (!device(owner, deviceId).syncEnabled()) throw new SyncConflict();
    Instant now = Instant.now();
    var exclusions = exclusions(owner).stream().map(input -> Target.of(input.targetType(), input.target())).toList();
    int stored = 0, duplicates = 0, ignored = 0;
    for (Input input : batch.events()) {
      Input event = normalize(input, now);
      Target target = new Target(event.targetType(), event.target());
      if (exclusions.stream().anyMatch(item -> item.covers(target)
          || (event.application() != null && item.covers(new Target(TargetType.APP,event.application()))))
          || wasPurged(owner, deviceId, event)) {
        ignored++;
        continue;
      }
      int inserted = jdbc.update("""
          insert into activity_event(owner_id,device_id,id,kind,target_type,target,application,category,started_at,ended_at)
          values (?,?,?,?,?,?,?,?,?,?) on conflict(owner_id,device_id,id) do nothing
          """, owner, deviceId, event.id(), event.kind().name(), event.targetType().name(), event.target(), event.application(),
          event.category().name(), utc(event.startedAt()), utc(event.endedAt()));
      if (inserted == 1) stored++;
      else {
        Input original = jdbc.queryForObject("""
            select * from activity_event where owner_id=? and device_id=? and id=?
            """, EVENT, owner, deviceId, event.id());
        if (!event.equals(original)) throw new SyncConflict();
        duplicates++;
      }
    }
    return new Result(stored, duplicates, ignored);
  }

  private boolean wasPurged(UUID owner, UUID device, Input event) {
    boolean point = event.endedAt() == null;
    return Boolean.TRUE.equals(jdbc.queryForObject("""
        select exists(select 1 from activity_purge where owner_id=? and (device_id is null or device_id=?)
          and span && tstzrange(?,?,?))
        """, Boolean.class, owner, device, utc(event.startedAt()), utc(point ? event.startedAt() : event.endedAt()),
        point ? "[]" : "[)"));
  }

  private Input normalize(Input input, Instant now) {
    Target target = Target.of(input.targetType(), input.target());
    Instant started = input.startedAt().truncatedTo(ChronoUnit.MICROS);
    Instant ended = input.endedAt() == null ? null : input.endedAt().truncatedTo(ChronoUnit.MICROS);
    boolean interval = input.kind() != Kind.BLOCKED;
    if ((input.kind() == Kind.STATE) != (target.type() == TargetType.DEVICE)
        || (input.application() != null && target.type() != TargetType.DOMAIN && target.type() != TargetType.FEATURE)) {
      throw new IllegalArgumentException("invalid activity target for event");
    }
    if (started.isBefore(Instant.parse("2000-01-01T00:00:00Z")) || started.isAfter(now.plusSeconds(30))
        || interval != (ended != null)
        || (interval && (!ended.isAfter(started) || ended.isAfter(now.plusSeconds(30))
        || Duration.between(started, ended).compareTo(Duration.ofDays(1)) > 0))) {
      throw new IllegalArgumentException("invalid activity timestamps");
    }
    String application = input.application() == null ? null : Target.of(TargetType.APP,input.application()).value();
    return new Input(input.id(), input.kind(), target.type(), target.value(), application,
        input.category() == null ? Category.OTHER : input.category(), started, ended);
  }

  @Transactional(readOnly=true)
  public List<TargetInput> exclusions(UUID owner) {
    return jdbc.query("select target_type,target from activity_exclusion where owner_id=? order by target_type,target",
        (row, i) -> new TargetInput(TargetType.valueOf(row.getString(1)), row.getString(2)), owner);
  }

  public TargetInput exclude(UUID owner, TargetInput input) {
    events.lock(owner);
    Target target = Target.of(input.targetType(), input.target());
    if (target.type() == TargetType.DEVICE) throw new IllegalArgumentException("device state cannot be excluded");
    int changed = jdbc.update("""
        insert into activity_exclusion(owner_id,target_type,target) values (?,?,?) on conflict do nothing
        """, owner, target.type().name(), target.value());
    if (changed != 0) events.invalidate(owner);
    return new TargetInput(target.type(), target.value());
  }

  public void include(UUID owner, TargetInput input) {
    events.lock(owner);
    Target target = Target.of(input.targetType(), input.target());
    if (jdbc.update("delete from activity_exclusion where owner_id=? and target_type=? and target=?",
        owner, target.type().name(), target.value()) != 0) events.invalidate(owner);
  }

  public PurgeResult purge(UUID owner, UUID device, Range range) {
    events.lock(owner);
    if (device != null) device(owner, device);
    jdbc.update("insert into activity_purge(owner_id,device_id,span) values (?,?,tstzrange(?,?,'[)'))",
        owner, device, range.start(), range.end());
    int removed = jdbc.update("""
        delete from activity_event where owner_id=? and (?::uuid is null or device_id=?)
          and span && tstzrange(?,?,'[)')
        """, owner, device, device, range.start(), range.end());
    if (removed > 0) ActivityAppIcons.prune(jdbc, owner);
    events.invalidate(owner);
    return new PurgeResult(removed);
  }
}
