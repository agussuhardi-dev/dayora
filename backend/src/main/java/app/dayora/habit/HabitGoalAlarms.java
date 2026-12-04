package app.dayora.habit;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HabitGoalAlarms {
  public record Due(UUID ownerId, UUID timerId, String habitName) {}

  private final JdbcTemplate jdbc;
  private final ApplicationEventPublisher publisher;

  HabitGoalAlarms(JdbcTemplate jdbc, ApplicationEventPublisher publisher) {
    this.jdbc = jdbc;
    this.publisher = publisher;
  }

  @Scheduled(fixedDelay = 3_000)
  @Transactional
  public void tick() {
    var now = Instant.now().atOffset(ZoneOffset.UTC);
    var alarms = jdbc.query("""
        with due as (
          select t.id, h.name from habit_timer t
          join habit h on h.owner_id=t.owner_id and h.id=t.habit_id
          join app_user u on u.id=t.owner_id
          where t.goal_alarm_sent_at is null and t.goal_alarm_at between ? and ?
            and (t.ended_at is null or t.ended_at >= t.goal_alarm_at)
            and h.deleted_at is null and not h.archived and u.status='ACTIVE'
          order by t.goal_alarm_at, t.id limit 100 for update of t skip locked
        )
        update habit_timer t set goal_alarm_sent_at=?
        from due where t.id=due.id returning t.owner_id, t.id, due.name
        """, (row, index) -> new Due(row.getObject(1, UUID.class), row.getObject(2, UUID.class), row.getString(3)),
        now.minusMinutes(5), now, now);
    alarms.forEach(publisher::publishEvent);
  }
}
