package app.dayora.tracking;

import app.dayora.sync.SyncConflict;
import app.dayora.task.application.TaskService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/time-entries")
@Transactional
public class TimeEntryController {
  private static final String COLUMNS = """
      id, workspace_id, task_id, focus_session_id, source, started_at, ended_at, duration_seconds,
      revision, created_at, updated_at
      """;
  private static final RowMapper<Entry> ENTRY = (row, index) -> new Entry(
      row.getObject("id", UUID.class), row.getObject("workspace_id", UUID.class),
      row.getObject("task_id", UUID.class), row.getObject("focus_session_id", UUID.class),
      row.getString("source"), row.getObject("started_at", OffsetDateTime.class).toInstant(),
      row.getObject("ended_at", OffsetDateTime.class).toInstant(), row.getLong("duration_seconds"),
      row.getLong("revision"), row.getObject("created_at", OffsetDateTime.class).toInstant(),
      row.getObject("updated_at", OffsetDateTime.class).toInstant());

  private final JdbcTemplate jdbc;
  private final TaskService tasks;
  private final app.dayora.push.AccountEvents events;

  public TimeEntryController(JdbcTemplate jdbc, TaskService tasks, app.dayora.push.AccountEvents events) {
    this.jdbc = jdbc;
    this.tasks = tasks;
    this.events = events;
  }

  record Input(UUID workspaceId, UUID taskId, @NotNull Instant startedAt, @NotNull Instant endedAt) {}
  record Entry(UUID id, UUID workspaceId, UUID taskId, UUID focusSessionId, String source,
               Instant startedAt, Instant endedAt, long durationSeconds, long revision, Instant createdAt, Instant updatedAt) {}

  @GetMapping
  @Transactional(readOnly = true)
  List<Entry> list(@RequestParam Instant from, @RequestParam Instant to,
                   @RequestParam(required = false) UUID workspaceId, Principal principal) {
    UUID owner = owner(principal);
    if (!to.isAfter(from) || Duration.between(from, to).compareTo(Duration.ofDays(366)) > 0) {
      throw new IllegalArgumentException("range must be positive and at most 366 days");
    }
    String query = "select " + COLUMNS + """
        from time_entry where owner_id=? and deleted_at is null and started_at<?
          and (ended_at>? or started_at>=?)
        """;
    if (workspaceId == null) {
      return jdbc.query(query + " order by started_at,id", ENTRY, owner, utc(to), utc(from), utc(from));
    }
    tasks.workspaces().require(owner, workspaceId);
    return jdbc.query(query + " and workspace_id=? order by started_at,id", ENTRY, owner, utc(to), utc(from), utc(from), workspaceId);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  Entry create(@Valid @RequestBody Input input, Principal principal) {
    UUID owner = owner(principal);
    events.lock(owner);
    UUID workspace = tasks.workspaces().resolve(owner, input.workspaceId());
    validateTask(owner, workspace, input.taskId());
    Instant start = micros(input.startedAt()), end = micros(input.endedAt());
    long duration = duration(start, end);
    Entry saved = jdbc.queryForObject("""
        insert into time_entry(id, owner_id, workspace_id, task_id, source, started_at, ended_at, duration_seconds)
        values (?,?,?,?,'MANUAL',?,?,?) returning
        """ + COLUMNS, ENTRY, UUID.randomUUID(), owner, workspace, input.taskId(), utc(start), utc(end), duration);
    events.invalidate(owner);
    return saved;
  }

  @PutMapping("/{id}")
  Entry update(@PathVariable UUID id, @RequestParam long baseRevision, @Valid @RequestBody Input input, Principal principal) {
    UUID owner = owner(principal);
    events.lock(owner);
    Entry old = manual(owner, id, baseRevision);
    if (input.workspaceId() != null && !old.workspaceId().equals(input.workspaceId())) {
      throw new IllegalArgumentException("cannot move entry between workspaces");
    }
    if (!Objects.equals(old.taskId(), input.taskId())) validateTask(owner, old.workspaceId(), input.taskId());
    Instant start = micros(input.startedAt()), end = micros(input.endedAt());
    long duration = duration(start, end);
    Entry saved = jdbc.queryForObject("""
        update time_entry set task_id=?, started_at=?, ended_at=?, duration_seconds=?, revision=revision+1, updated_at=now()
        where owner_id=? and id=? returning
        """ + COLUMNS, ENTRY, input.taskId(), utc(start), utc(end), duration, owner, id);
    events.invalidate(owner);
    return saved;
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(@PathVariable UUID id, @RequestParam long baseRevision, Principal principal) {
    UUID owner = owner(principal);
    events.lock(owner);
    manual(owner, id, baseRevision);
    jdbc.update("""
        update time_entry set deleted_at=now(), updated_at=now(), revision=revision+1
        where owner_id=? and id=?
        """, owner, id);
    events.invalidate(owner);
  }

  private Entry manual(UUID owner, UUID id, long revision) {
    Entry entry = jdbc.query("select " + COLUMNS + """
        from time_entry where owner_id=? and id=? and source='MANUAL' and deleted_at is null
        """, ENTRY, owner, id).stream().findFirst().orElseThrow(NoSuchElementException::new);
    if (entry.revision() != revision) throw new SyncConflict();
    return entry;
  }

  private void validateTask(UUID owner, UUID workspace, UUID task) {
    if (task != null && tasks.find(owner, task).filter(t -> workspace.equals(t.workspaceId())).isEmpty()) {
      throw new IllegalArgumentException("task unavailable in workspace");
    }
  }

  private static long duration(Instant start, Instant end) {
    long seconds = Duration.between(start, end).toSeconds();
    if (seconds < 1) throw new IllegalArgumentException("entry must be at least one second");
    return seconds;
  }

  private static Instant micros(Instant instant) {
    return instant.truncatedTo(ChronoUnit.MICROS);
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }

  private static UUID owner(Principal principal) {
    return UUID.fromString(principal.getName());
  }
}
