package app.dayora.habit;

import app.dayora.push.AccountEvents;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/workspaces/{workspaceId}/habits/{habitId}/goal")
@Transactional
public class HabitGoalController {
  private final JdbcTemplate jdbc;
  private final AccountEvents events;

  public HabitGoalController(JdbcTemplate jdbc, AccountEvents events) {
    this.jdbc = jdbc;
    this.events = events;
  }

  record Input(@NotNull @Min(1) @Max(7) Integer targetCount, LocalDate effectiveWeek) {}
  record Progress(LocalDate weekStart, LocalDate weekEndExclusive, LocalDate effectiveWeek,
                  Integer targetCount, int completedCount, boolean reached) {}

  @GetMapping
  @Transactional(readOnly = true)
  Progress get(@PathVariable UUID workspaceId, @PathVariable UUID habitId,
               @RequestParam(required = false) LocalDate week, Principal principal) {
    UUID owner = owner(principal);
    LocalDate today = today(owner, workspaceId, habitId);
    return progress(owner, habitId, weekStart(week == null ? today : week), today);
  }

  @PutMapping
  Progress put(@PathVariable UUID workspaceId, @PathVariable UUID habitId,
               @Valid @RequestBody Input input, Principal principal) {
    UUID owner = owner(principal);
    events.lock(owner);
    LocalDate today = today(owner, workspaceId, habitId);
    LocalDate effectiveWeek = effectiveWeek(input.effectiveWeek(), today);
    save(owner, habitId, effectiveWeek, input.targetCount());
    return progress(owner, habitId, effectiveWeek, today);
  }

  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void deactivate(@PathVariable UUID workspaceId, @PathVariable UUID habitId,
                  @RequestParam(required = false) LocalDate effectiveWeek, Principal principal) {
    UUID owner = owner(principal);
    events.lock(owner);
    LocalDate today = today(owner, workspaceId, habitId);
    save(owner, habitId, effectiveWeek(effectiveWeek, today), null);
  }

  private LocalDate today(UUID owner, UUID workspace, UUID habit) {
    String timezone = jdbc.query("""
        select u.timezone from habit h join app_user u on u.id=h.owner_id
        where h.owner_id=? and h.workspace_id=? and h.id=? and h.deleted_at is null
        """, (row, index) -> row.getString(1), owner, workspace, habit)
        .stream().findFirst().orElseThrow(NoSuchElementException::new);
    return LocalDate.now(ZoneId.of(timezone));
  }

  private Progress progress(UUID owner, UUID habit, LocalDate start, LocalDate today) {
    LocalDate end = start.plusWeeks(1);
    return jdbc.queryForObject("""
        select goal.effective_week, goal.target_count, logs.completed_count
        from (
          select count(*) as completed_count
          from habit_log
          where owner_id=? and habit_id=? and completed_date>=? and completed_date<? and completed_date<=?
        ) logs
        left join lateral (
          select effective_week, target_count
          from habit_goal
          where owner_id=? and habit_id=? and effective_week<=?
          order by effective_week desc limit 1
        ) goal on true
        """, (row, index) -> {
          Integer target = row.getObject("target_count", Integer.class);
          int completed = row.getInt("completed_count");
          return new Progress(start, end, row.getObject("effective_week", LocalDate.class),
              target, completed, target != null && completed >= target);
        }, owner, habit, start, end, today, owner, habit, start);
  }

  private void save(UUID owner, UUID habit, LocalDate week, Integer target) {
    jdbc.update("""
        insert into habit_goal (owner_id, habit_id, effective_week, target_count) values (?, ?, ?, ?)
        on conflict (habit_id, effective_week) do update
        set target_count=excluded.target_count, updated_at=now()
        where habit_goal.target_count is distinct from excluded.target_count
        """, owner, habit, week, target);
  }

  private static LocalDate effectiveWeek(LocalDate requestedWeek, LocalDate today) {
    LocalDate currentWeek = weekStart(today);
    if (requestedWeek == null) return currentWeek;
    if (requestedWeek.getDayOfWeek() != DayOfWeek.MONDAY || requestedWeek.isBefore(currentWeek)) {
      throw new IllegalArgumentException("effective week must be a Monday in the current week or later");
    }
    // The exclusive end of the selected week must also be representable.
    requestedWeek.plusWeeks(1);
    return requestedWeek;
  }

  private static LocalDate weekStart(LocalDate date) {
    return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
  }

  private static UUID owner(Principal principal) {
    return UUID.fromString(principal.getName());
  }
}
