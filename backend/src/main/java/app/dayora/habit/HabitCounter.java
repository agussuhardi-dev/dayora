package app.dayora.habit;

import app.dayora.focus.application.FocusService;
import app.dayora.focus.domain.FocusSession;
import app.dayora.push.AccountEvents;
import java.time.Instant;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class HabitCounter {
  public record Entry(UUID id, UUID habitId, String name, Instant startedAt, Instant endedAt, LocalDate date, boolean checkedIn) {
    public boolean counted() {
      return endedAt != null && Duration.between(startedAt, endedAt).compareTo(Duration.ofMinutes(3)) > 0;
    }

    @com.fasterxml.jackson.annotation.JsonProperty("counted")
    public boolean getCounted() { return counted(); }
  }
  public record Status(Entry current, Entry latest, long epochMillis) {}

  private static final String ENTRIES = """
      select t.id, t.habit_id, h.name, t.started_at, t.ended_at, u.timezone
      from habit_timer t join habit h on (h.owner_id, h.id)=(t.owner_id, t.habit_id)
      join app_user u on u.id=t.owner_id
      where t.owner_id=?
      """;
  private static final RowMapper<Entry> ENTRY = (row, index) -> {
    var ended = row.getObject("ended_at", OffsetDateTime.class);
    LocalDate date = ended == null ? null : ended.atZoneSameInstant(ZoneId.of(row.getString("timezone"))).toLocalDate();
    return new Entry(row.getObject("id", UUID.class), row.getObject("habit_id", UUID.class),
        row.getString("name"), row.getObject("started_at", OffsetDateTime.class).toInstant(),
        ended == null ? null : ended.toInstant(), date, false);
  };

  private final JdbcTemplate jdbc;
  private final AccountEvents events;
  private final FocusService focus;
  private final HabitCheckIns logs;

  public HabitCounter(JdbcTemplate jdbc, AccountEvents events, FocusService focus, HabitCheckIns logs) {
    this.jdbc = jdbc;
    this.events = events;
    this.focus = focus;
    this.logs = logs;
  }

  @Transactional(readOnly = true)
  public Status status(UUID owner) {
    var entries = jdbc.query(ENTRIES + " order by (t.ended_at is null) desc, t.started_at desc, t.id desc limit 1", ENTRY, owner);
    var last = entries.isEmpty() ? null : entries.getFirst();
    return last != null && last.endedAt() == null
        ? new Status(last, null, System.currentTimeMillis())
        : new Status(null, withCheckIn(owner, last), System.currentTimeMillis());
  }

  public Entry start(UUID owner, UUID habit) {
    events.lock(owner);
    var active = jdbc.query(ENTRIES + " and t.ended_at is null", ENTRY, owner).stream().findFirst().orElse(null);
    if (active != null) {
      if (habit.equals(active.habitId())) return active;
      throw new FocusSession.Conflict();
    }
    String name = jdbc.query("""
        select name from habit where owner_id=? and id=? and deleted_at is null and not archived
        """, (row, index) -> row.getString(1), owner, habit).stream().findFirst().orElseThrow(NoSuchElementException::new);
    focus.current(owner).filter(session -> session.state() == FocusSession.State.RUNNING)
        .ifPresent(session -> focus.transition(owner, session.id(), FocusSession.Action.PAUSE));
    UUID id = UUID.randomUUID();
    Instant started = Instant.now();
    jdbc.update("insert into habit_timer(id, owner_id, habit_id, started_at) values (?, ?, ?, ?)",
        id, owner, habit, started.atOffset(ZoneOffset.UTC));
    events.invalidate(owner);
    return new Entry(id, habit, name, started, null, null, false);
  }

  public Entry finish(UUID owner, UUID id) {
    events.lock(owner);
    Entry entry = get(owner, id);
    if (entry.endedAt() == null) {
      jdbc.update("update habit_timer set ended_at=greatest(started_at,clock_timestamp()) where owner_id=? and id=?", owner, id);
      entry = get(owner, id);
      if (!entry.counted() || !logs.record(owner, entry.habitId(), entry.date())) events.invalidate(owner);
    }
    return withCheckIn(owner, entry);
  }

  public Entry checkIn(UUID owner, UUID id) {
    events.lock(owner);
    Entry entry = get(owner, id);
    if (!entry.counted()) throw new FocusSession.Conflict();
    if (!Boolean.TRUE.equals(jdbc.queryForObject(
        "select exists(select 1 from habit where owner_id=? and id=? and deleted_at is null and not archived)",
        Boolean.class, owner, entry.habitId()))) throw new NoSuchElementException("habit unavailable");
    logs.record(owner, entry.habitId(), entry.date());
    return withCheckIn(owner, entry);
  }

  private Entry get(UUID owner, UUID id) {
    return jdbc.query(ENTRIES + " and t.id=?", ENTRY, owner, id).stream().findFirst().orElseThrow(NoSuchElementException::new);
  }

  private Entry withCheckIn(UUID owner, Entry entry) {
    if (entry == null) return null;
    return new Entry(entry.id(), entry.habitId(), entry.name(), entry.startedAt(), entry.endedAt(), entry.date(),
        logs.exists(owner, entry.habitId(), entry.date()));
  }
}
