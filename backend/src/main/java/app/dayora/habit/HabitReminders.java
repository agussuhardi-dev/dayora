package app.dayora.habit;

import app.dayora.push.AccountEvents;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class HabitReminders {
  private static final Logger LOG = LoggerFactory.getLogger(HabitReminders.class);
  public record Due(UUID ownerId, UUID habitId, LocalDate date) {}
  record Reminder(LocalTime localTime, String timezone) {}
  private record Candidate(UUID ownerId, UUID habitId) {}
  private record Schedule(LocalTime time, Instant due, ZoneId zone, String frequency, String weekdays) {}

  private final JdbcTemplate jdbc;
  private final AccountEvents events;
  private final ApplicationEventPublisher publisher;
  private final TransactionTemplate transaction;

  HabitReminders(JdbcTemplate jdbc, AccountEvents events, ApplicationEventPublisher publisher, PlatformTransactionManager manager) {
    this.jdbc = jdbc;
    this.events = events;
    this.publisher = publisher;
    this.transaction = new TransactionTemplate(manager);
  }

  @Transactional(readOnly = true)
  public Reminder get(UUID owner, UUID workspace, UUID habit) {
    ZoneId zone = timezone(owner,workspace,habit);
    return jdbc.query("select local_time from habit_reminder where owner_id=? and habit_id=?",
        (row,index) -> new Reminder(row.getObject(1,LocalTime.class),zone.getId()),owner,habit)
        .stream().findFirst().orElseThrow(NoSuchElementException::new);
  }

  @Transactional
  public Reminder put(UUID owner, UUID workspace, UUID habit, LocalTime localTime, Instant now) {
    if (!localTime.equals(localTime.truncatedTo(ChronoUnit.MINUTES))) {
      throw new IllegalArgumentException("reminders use minute precision");
    }
    events.lock(owner);
    ZoneId zone = timezone(owner,workspace,habit);
    jdbc.update("""
        insert into habit_reminder (habit_id,owner_id,local_time,next_fire_at) values (?,?,?,?)
        on conflict (habit_id) do update set local_time=excluded.local_time,next_fire_at=excluded.next_fire_at
        where habit_reminder.local_time is distinct from excluded.local_time
        """,habit,owner,localTime,utc(next(now,zone,localTime)));
    return new Reminder(localTime,zone.getId());
  }

  @Transactional
  public void delete(UUID owner, UUID workspace, UUID habit) {
    events.lock(owner);
    timezone(owner,workspace,habit);
    jdbc.update("delete from habit_reminder where owner_id=? and habit_id=?",owner,habit);
  }

  @Scheduled(fixedDelay = 30_000)
  void tick() {
    dispatchDue(Instant.now());
  }

  void dispatchDue(Instant now) {
    var candidates = jdbc.query("""
        select r.owner_id,r.habit_id from habit_reminder r
        join habit h on h.id=r.habit_id and h.owner_id=r.owner_id
        join app_user u on u.id=r.owner_id
        where r.next_fire_at<=? and h.deleted_at is null and not h.archived and u.status='ACTIVE'
        order by r.next_fire_at,r.habit_id limit 100
        """,(row,index) -> new Candidate(row.getObject(1,UUID.class),row.getObject(2,UUID.class)),utc(now));
    for (Candidate candidate : candidates) {
      try {
        transaction.executeWithoutResult(status -> dispatch(candidate,now));
      } catch (RuntimeException e) {
        LOG.warn("Habit reminder processing failed for habit {}",candidate.habitId(),e);
      }
    }
  }

  private void dispatch(Candidate candidate, Instant now) {
    UUID owner = candidate.ownerId(), habit = candidate.habitId();
    events.lock(owner);
    var schedule = jdbc.query("""
        select r.local_time,r.next_fire_at,u.timezone,h.frequency,h.weekdays from habit_reminder r
        join habit h on h.id=r.habit_id and h.owner_id=r.owner_id
        join app_user u on u.id=r.owner_id
        where r.owner_id=? and r.habit_id=? and r.next_fire_at<=?
          and h.deleted_at is null and not h.archived and u.status='ACTIVE'
        """,(row,index) -> new Schedule(row.getObject(1,LocalTime.class),row.getObject(2,OffsetDateTime.class).toInstant(),
        ZoneId.of(row.getString(3)),row.getString(4),row.getString(5)),owner,habit,utc(now)).stream().findFirst();
    if (schedule.isEmpty()) return;
    Schedule reminder = schedule.get();
    jdbc.update("update habit_reminder set next_fire_at=? where owner_id=? and habit_id=?",
        utc(next(now,reminder.zone(),reminder.time())),owner,habit);

    LocalDate date = now.atZone(reminder.zone()).toLocalDate();
    if (reminder.due().isBefore(now.minus(Duration.ofMinutes(15))) || !reminder.due().atZone(reminder.zone()).toLocalDate().equals(date)) return;
    if (!"DAILY".equals(reminder.frequency()) && !HabitSchedule.days(reminder.weekdays()).contains(date.getDayOfWeek().getValue())) return;
    if (Boolean.TRUE.equals(jdbc.queryForObject(
        "select exists(select 1 from habit_log where owner_id=? and habit_id=? and completed_date=?)",
        Boolean.class,owner,habit,date))) return;
    publisher.publishEvent(new Due(owner,habit,date));
  }

  private ZoneId timezone(UUID owner, UUID workspace, UUID habit) {
    return jdbc.query("""
        select u.timezone from habit h join app_user u on u.id=h.owner_id
        where h.owner_id=? and h.workspace_id=? and h.id=? and h.deleted_at is null
        """,(row,index) -> ZoneId.of(row.getString(1)),owner,workspace,habit)
        .stream().findFirst().orElseThrow(NoSuchElementException::new);
  }

  static Instant next(Instant now, ZoneId zone, LocalTime time) {
    LocalDate day = now.atZone(zone).toLocalDate();
    Instant today = day.atTime(time).atZone(zone).toInstant();
    return today.isAfter(now) ? today : day.plusDays(1).atTime(time).atZone(zone).toInstant();
  }

  private static OffsetDateTime utc(Instant instant) { return instant.atOffset(ZoneOffset.UTC); }
}
