package app.dayora.habit;

import app.dayora.push.AccountEvents;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class HabitCheckIns {
  private final JdbcTemplate jdbc;
  private final AccountEvents events;

  public HabitCheckIns(JdbcTemplate jdbc, AccountEvents events) {
    this.jdbc = jdbc;
    this.events = events;
  }

  public boolean record(UUID owner, UUID habit, LocalDate date) {
    return record(owner, habit, date, false);
  }

  public boolean record(UUID owner, UUID habit, LocalDate date, boolean counterChanged) {
    int inserted = jdbc.update("""
        insert into habit_log(habit_id, owner_id, completed_date) values (?, ?, ?)
        on conflict(habit_id, completed_date) do nothing
        """, habit, owner, date);
    if (inserted != 0 || counterChanged) events.invalidate(owner, counterChanged);
    return inserted != 0;
  }

  public boolean exists(UUID owner, UUID habit, LocalDate date) {
    return Boolean.TRUE.equals(jdbc.queryForObject("""
        select exists(select 1 from habit_log where owner_id=? and habit_id=? and completed_date=?)
        """, Boolean.class, owner, habit, date));
  }
}
