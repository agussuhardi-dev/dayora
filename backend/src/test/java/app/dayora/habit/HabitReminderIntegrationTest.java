package app.dayora.habit;

import static org.junit.jupiter.api.Assertions.*;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

@SpringBootTest
@RecordApplicationEvents
@EnabledIfEnvironmentVariable(named = "DAYORA_POSTGRES_TEST", matches = "true")
class HabitReminderIntegrationTest {
  @Autowired HabitReminders reminders;
  @Autowired HabitController habits;
  @Autowired AccountService accounts;
  @Autowired WorkspaceService workspaces;
  @Autowired JdbcTemplate jdbc;
  @Autowired ApplicationEvents events;

  @Test
  void emitsOnlyOnceOnAScheduledIncompleteDayAndSkipsCompletedAndOffScheduleDays() {
    UUID owner = owner(), workspace = workspaces.personal(owner);
    var habit = habits.create(workspace,new HabitController.Input("Read",null,"WEEKLY","1,3",false),owner::toString);
    Instant beforeMonday = Instant.parse("2035-01-07T23:00:00Z");
    assertEquals(LocalTime.of(8,0),reminders.put(owner,workspace,habit.id(),LocalTime.of(8,0),beforeMonday).localTime());
    assertEquals("Asia/Makassar",reminders.get(owner,workspace,habit.id()).timezone());
    assertThrows(java.util.NoSuchElementException.class, () -> reminders.get(owner(),workspace,habit.id()));

    Instant monday = Instant.parse("2035-01-08T00:00:00Z");
    reminders.dispatchDue(monday);
    reminders.dispatchDue(monday);
    assertEquals(1,events.stream(HabitReminders.Due.class).filter(event -> event.habitId().equals(habit.id())).count());
    assertEquals(LocalDate.parse("2035-01-08"),
        events.stream(HabitReminders.Due.class).filter(event -> event.habitId().equals(habit.id())).findFirst().orElseThrow().date());

    reminders.dispatchDue(monday.plusSeconds(86_400));
    habits.complete(workspace,habit.id(),LocalDate.parse("2035-01-10"),owner::toString);
    reminders.dispatchDue(monday.plusSeconds(2*86_400));
    assertEquals(1,events.stream(HabitReminders.Due.class).filter(event -> event.habitId().equals(habit.id())).count());
    assertEquals(monday.plusSeconds(3*86_400), jdbc.queryForObject(
        "select next_fire_at from habit_reminder where habit_id=?",
        (row,index) -> row.getObject(1,OffsetDateTime.class).toInstant(),habit.id()));

    reminders.delete(owner,workspace,habit.id());
    assertThrows(java.util.NoSuchElementException.class, () -> reminders.get(owner,workspace,habit.id()));
  }

  private UUID owner() {
    return accounts.create("reminder-" + UUID.randomUUID(),"integration-password","Asia/Makassar",Account.Role.USER).id();
  }
}
