package app.dayora.focus.application;

import app.dayora.habit.HabitCheckIns;
import app.dayora.push.AccountEvents;
import app.dayora.workspace.WorkspaceService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class FocusHabitCheckIn {
  public record Candidate(UUID sessionId, UUID habitId, String name, LocalDate date, boolean checkedIn) {}

  private static final String CANDIDATES = """
      select f.id, h.id habit_id, h.name, f.ended_at, u.timezone
      from focus_session f
      join habit h on (h.owner_id, h.workspace_id, h.id) = (f.owner_id, f.workspace_id, f.habit_id)
      join app_user u on u.id=f.owner_id
      where f.owner_id=? and f.state='COMPLETED' and f.phase='FOCUS'
        and h.deleted_at is null and not h.archived
      """;
  private record EligibleSession(UUID id, UUID habitId, String name, LocalDate date) {
    Candidate checkIn(boolean checkedIn) { return new Candidate(id, habitId, name, date, checkedIn); }
  }

  private static final RowMapper<EligibleSession> SESSION = (row, index) -> new EligibleSession(
      row.getObject("id", UUID.class), row.getObject("habit_id", UUID.class), row.getString("name"),
      row.getTimestamp("ended_at").toInstant().atZone(ZoneId.of(row.getString("timezone"))).toLocalDate());

  private final JdbcTemplate jdbc;
  private final WorkspaceService workspaces;
  private final AccountEvents events;
  private final HabitCheckIns checkIns;

  public FocusHabitCheckIn(JdbcTemplate jdbc, WorkspaceService workspaces, AccountEvents events, HabitCheckIns checkIns) {
    this.jdbc = jdbc;
    this.workspaces = workspaces;
    this.events = events;
    this.checkIns = checkIns;
  }

  public Candidate latest(UUID owner, UUID workspace) {
    workspaces.require(owner, workspace);
    return jdbc.query(CANDIDATES + " and f.workspace_id=? order by f.ended_at desc, f.id desc limit 1",
        SESSION, owner, workspace).stream().findFirst().map(session ->
            session.checkIn(checkIns.exists(owner, session.habitId(), session.date()))).orElse(null);
  }

  @Transactional
  public Candidate complete(UUID owner, UUID session) {
    events.lock(owner);
    EligibleSession candidate = jdbc.query(CANDIDATES + " and f.id=?", SESSION, owner, session)
        .stream().findFirst().orElseThrow(FocusService.NotFound::new);
    checkIns.record(owner, candidate.habitId(), candidate.date());
    return candidate.checkIn(true);
  }
}
