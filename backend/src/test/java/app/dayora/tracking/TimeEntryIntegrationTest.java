package app.dayora.tracking;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import app.dayora.focus.application.FocusService;
import app.dayora.focus.domain.FocusSession;
import app.dayora.habit.HabitCounter;
import app.dayora.habit.HabitGoalAlarms;
import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.security.Principal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "DAYORA_POSTGRES_TEST", matches = "true")
class TimeEntryIntegrationTest {
  @Autowired WebApplicationContext context;
  @Autowired AccountService accounts;
  @Autowired WorkspaceService workspaces;
  @Autowired FocusService focus;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper json;
  @Autowired HabitCounter habitCounter;
  @Autowired HabitGoalAlarms habitGoalAlarms;

  private MockMvc mvc;

  @BeforeEach
  void setup() {
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
  }

  @Test
  void manualEntryReportsTimeAcrossLocalMidnightAndPublishesDeletion() throws Exception {
    UUID owner = owner(), other = owner(), workspace = workspaces.personal(owner);
    Principal principal = owner::toString;
    String request = """
        {"workspaceId":"%s","startedAt":"2026-12-02T15:30:00Z","endedAt":"2026-12-02T16:30:00Z"}
        """.formatted(workspace);
    var response = mvc.perform(post("/api/time-entries").principal(principal).contentType(MediaType.APPLICATION_JSON).content(request))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.durationSeconds").value(3600))
        .andExpect(jsonPath("$.source").value("MANUAL")).andReturn().getResponse();
    String id = json.readTree(response.getContentAsString()).get("id").asText();

    for (String date : new String[]{"2026-12-02", "2026-12-03"}) {
      mvc.perform(get("/api/analytics/summary").principal(principal).param("from", date).param("to", date)
          .param("timezone", "Asia/Makassar").param("workspaceId", workspace.toString()))
          .andExpect(status().isOk()).andExpect(jsonPath("$.manualSeconds").value(1800))
          .andExpect(jsonPath("$.focusSeconds").value(0)).andExpect(jsonPath("$.completedSessions").value(0));
    }

    mvc.perform(get("/api/analytics/daily").principal(principal)
        .param("from","2026-12-01").param("to","2026-12-03")
        .param("timezone","Asia/Makassar").param("workspaceId",workspace.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(3))
        .andExpect(jsonPath("$[0].manualSeconds").value(0))
        .andExpect(jsonPath("$[1].date").value("2026-12-02")).andExpect(jsonPath("$[1].manualSeconds").value(1800))
        .andExpect(jsonPath("$[2].date").value("2026-12-03")).andExpect(jsonPath("$[2].manualSeconds").value(1800));
    mvc.perform(get("/api/time-entries").principal(other::toString)
        .param("from", "2026-12-02T15:00:00Z").param("to", "2026-12-02T17:00:00Z"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
    mvc.perform(delete("/api/time-entries/{id}", id).principal(other::toString).param("baseRevision", "1"))
        .andExpect(status().isNotFound());
    mvc.perform(put("/api/time-entries/{id}", id).principal(principal).param("baseRevision", "1")
        .contentType(MediaType.APPLICATION_JSON).content(request.replace("16:30", "17:00")))
        .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2))
        .andExpect(jsonPath("$.durationSeconds").value(5400));
    mvc.perform(delete("/api/time-entries/{id}", id).principal(principal).param("baseRevision", "1"))
        .andExpect(status().isConflict());
    mvc.perform(delete("/api/time-entries/{id}", id).principal(principal).param("baseRevision", "2"))
        .andExpect(status().isNoContent());
    assertTrue(jdbc.queryForObject("""
        select deleted and revision=3 from sync_entity where owner_id=? and entity_type='TIME_ENTRY' and entity_id=?
        """, Boolean.class, owner, UUID.fromString(id)));
  }

  @Test
  void focusEntryIsStillCreatedAndManualApiCannotDeleteIt() throws Exception {
    UUID owner = owner();
    var session = focus.start(owner, null, 60);
    focus.transition(owner, session.id(), FocusSession.Action.COMPLETE);
    UUID entry = jdbc.queryForObject("select id from time_entry where focus_session_id=? and source='FOCUS'", UUID.class, session.id());
    mvc.perform(delete("/api/time-entries/{id}", entry).principal(owner::toString).param("baseRevision", "1"))
        .andExpect(status().isNotFound());
  }

  @Test
  void focusHabitUsesCompletionDateAndCountsOneCheckIn() throws Exception {
    UUID owner = accounts.create("habit-focus-" + UUID.randomUUID(), "integration-password",
        "Asia/Makassar", Account.Role.USER).id();
    UUID workspace = workspaces.personal(owner), habit = UUID.randomUUID();
    jdbc.update("insert into habit(id,owner_id,name,frequency) values (?,?,'Read','DAILY')",
        habit, owner);
    Principal principal = owner::toString;
    String start = """
        {"workspaceId":"%s","habitId":"%s","durationSeconds":60}
        """.formatted(workspace, habit);
    UUID otherWorkspace = workspaces.personal(owner());
    mvc.perform(post("/api/focus").principal(principal).contentType(MediaType.APPLICATION_JSON)
        .content(start.replace(workspace.toString(), otherWorkspace.toString()))).andExpect(status().isBadRequest());

    var response = mvc.perform(post("/api/focus").principal(principal).contentType(MediaType.APPLICATION_JSON).content(start))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.habitId").value(habit.toString())).andReturn().getResponse();
    String session = json.readTree(response.getContentAsString()).get("id").asText();
    mvc.perform(post("/api/focus/{id}/habit-check-in", session).principal(principal)).andExpect(status().isNotFound());

    // Backdate the active clock so settlement finishes just after midnight in Makassar.
    var started = java.sql.Timestamp.from(Instant.parse("2026-11-09T15:59:30Z"));
    jdbc.update("update focus_session set started_at=?, running_since=? where id=?", started, started, UUID.fromString(session));
    mvc.perform(post("/api/focus/{id}/complete", session).principal(principal)).andExpect(status().isOk());
    mvc.perform(get("/api/focus/habit-check-in").principal(principal).param("workspaceId", workspace.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.checkIn.date").value("2026-11-10"))
        .andExpect(jsonPath("$.checkIn.checkedIn").value(false));
    try (var clients = Executors.newVirtualThreadPerTaskExecutor()) {
      var web = clients.submit(() -> mvc.perform(post("/api/focus/{id}/habit-check-in", session).principal(principal)));
      var android = clients.submit(() -> mvc.perform(post("/api/focus/{id}/habit-check-in", session).principal(principal)));
      web.get(5, TimeUnit.SECONDS).andExpect(status().isOk()).andExpect(jsonPath("$.checkedIn").value(true));
      android.get(5, TimeUnit.SECONDS).andExpect(status().isOk()).andExpect(jsonPath("$.checkedIn").value(true));
    }
    mvc.perform(get("/api/analytics/summary").principal(principal).param("workspaceId", workspace.toString())
        .param("from", "2026-11-09").param("to", "2026-11-10").param("timezone", "Asia/Makassar"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.focusSeconds").value(60))
        .andExpect(jsonPath("$.completedSessions").value(1)).andExpect(jsonPath("$.completedHabits").value(1));
  }

  @Test
  void pomodoroKeepsHabitAcrossPhasesButBreaksAndCanceledSessionsCannotCheckIn() throws Exception {
    UUID owner = owner(), workspace = workspaces.personal(owner), habit = UUID.randomUUID();
    jdbc.update("insert into habit(id,owner_id,name,frequency) values (?,?,'Read','DAILY')",
        habit, owner);
    Principal principal = owner::toString;
    String body = """
        {"workspaceId":"%s","habitId":"%s","mode":"POMODORO","focusDurationMinutes":1}
        """.formatted(workspace, habit);
    var response = mvc.perform(post("/api/focus").principal(principal).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isCreated()).andReturn().getResponse();
    String canceled = json.readTree(response.getContentAsString()).get("id").asText();
    mvc.perform(post("/api/focus/{id}/cancel", canceled).principal(principal)).andExpect(status().isOk());
    mvc.perform(post("/api/focus/{id}/habit-check-in", canceled).principal(principal)).andExpect(status().isNotFound());

    response = mvc.perform(post("/api/focus").principal(principal).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isCreated()).andReturn().getResponse();
    String session = json.readTree(response.getContentAsString()).get("id").asText();
    mvc.perform(post("/api/focus/{id}/complete", session).principal(principal)).andExpect(status().isOk());
    response = mvc.perform(post("/api/focus/{id}/next", session).principal(principal))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.habitId").value(habit.toString()))
        .andExpect(jsonPath("$.phase").value("SHORT_BREAK")).andReturn().getResponse();
    String rest = json.readTree(response.getContentAsString()).get("id").asText();
    mvc.perform(get("/api/focus/habit-check-in").principal(principal).param("workspaceId", workspace.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.checkIn.sessionId").value(session));
    mvc.perform(post("/api/focus/{id}/complete", rest).principal(principal)).andExpect(status().isOk());
    mvc.perform(post("/api/focus/{id}/habit-check-in", rest).principal(principal)).andExpect(status().isNotFound());
    mvc.perform(post("/api/focus/{id}/next", rest).principal(principal))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.phase").value("FOCUS"))
        .andExpect(jsonPath("$.habitId").value(habit.toString()));
  }

  @Test
  void accountHabitCounterPausesPomodoroAndReportsAcrossWorkspaces() throws Exception {
    UUID owner = owner(), other = owner();
    UUID personal = workspaces.personal(owner), work = workspaces.create(owner, "Work").id();
    Principal principal = owner::toString;
    var created = mvc.perform(post("/api/habits").principal(principal).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Read\",\"frequency\":\"DAILY\",\"emoji\":\"📚\",\"dailyTargetMinutes\":5}"))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.emoji").value("📚"))
        .andExpect(jsonPath("$.dailyTargetMinutes").value(5)).andReturn().getResponse();
    String habit = json.readTree(created.getContentAsString()).get("id").asText();
    mvc.perform(get("/api/workspaces/{workspace}/habits", work).principal(principal))
        .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '%s')]".formatted(habit)).isNotEmpty());

    var pomodoro = focus.start(owner, personal, null, FocusSession.Mode.POMODORO, null, 25, 5, 15);
    String start = "{\"habitId\":\"" + habit + "\"}";
    mvc.perform(post("/api/habit-counter").principal(other::toString).contentType(MediaType.APPLICATION_JSON).content(start))
        .andExpect(status().isNotFound());
    String timer;
    try (var clients = Executors.newVirtualThreadPerTaskExecutor()) {
      var first = clients.submit(() -> mvc.perform(post("/api/habit-counter").principal(principal)
          .contentType(MediaType.APPLICATION_JSON).content(start)));
      var second = clients.submit(() -> mvc.perform(post("/api/habit-counter").principal(principal)
          .contentType(MediaType.APPLICATION_JSON).content(start)));
      var firstResponse = first.get(5, TimeUnit.SECONDS).andExpect(status().isOk()).andReturn().getResponse();
      timer = json.readTree(firstResponse.getContentAsString()).get("id").asText();
      second.get(5, TimeUnit.SECONDS).andExpect(status().isOk()).andExpect(jsonPath("$.id").value(timer));
    }
    mvc.perform(get("/api/focus/status").principal(principal)).andExpect(status().isOk())
        .andExpect(jsonPath("$.current.state").value("PAUSED"))
        .andExpect(jsonPath("$.habitCounterRunning").value(true));
    mvc.perform(post("/api/focus/{id}/resume", pomodoro.id()).principal(principal)).andExpect(status().isConflict());

    jdbc.update("update habit_timer set started_at=clock_timestamp()-interval '240 seconds' where id=?", UUID.fromString(timer));
    var finished = mvc.perform(post("/api/habit-counter/{id}/finish", timer).principal(principal))
        .andExpect(status().isOk()).andExpect(jsonPath("$.counted").value(true))
        .andExpect(jsonPath("$.checkedIn").value(true)).andReturn().getResponse();
    String date = json.readTree(finished.getContentAsString()).get("date").asText();
    mvc.perform(get("/api/focus/status").principal(principal)).andExpect(status().isOk())
        .andExpect(jsonPath("$.current.state").value("PAUSED"))
        .andExpect(jsonPath("$.habitCounterRunning").value(false));
    mvc.perform(post("/api/focus/{id}/resume", pomodoro.id()).principal(principal)).andExpect(status().isOk());
    for (int retry=0; retry<2; retry++) {
      mvc.perform(post("/api/habit-counter/{id}/check-in", timer).principal(principal))
          .andExpect(status().isOk()).andExpect(jsonPath("$.checkedIn").value(true));
    }
    var shortStart = mvc.perform(post("/api/habit-counter").principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content(start)).andExpect(status().isOk()).andReturn().getResponse();
    String shortTimer = json.readTree(shortStart.getContentAsString()).get("id").asText();
    mvc.perform(post("/api/habit-counter/{id}/finish", shortTimer).principal(principal))
        .andExpect(status().isOk()).andExpect(jsonPath("$.counted").value(false));
    mvc.perform(post("/api/habit-counter/{id}/check-in", shortTimer).principal(principal)).andExpect(status().isConflict());
    jdbc.update("update habit_timer set ended_at=started_at+interval '3 minutes' where id=?", UUID.fromString(shortTimer));
    mvc.perform(post("/api/habit-counter/{id}/finish", shortTimer).principal(principal))
        .andExpect(status().isOk()).andExpect(jsonPath("$.counted").value(false));
    var dailyGoal = mvc.perform(get("/api/habits/daily-progress").principal(principal).param("date", date))
        .andExpect(status().isOk()).andExpect(jsonPath("$[0].habitId").value(habit)).andReturn().getResponse();
    assertTrue(json.readTree(dailyGoal.getContentAsString()).get(0).get("trackedSeconds").asLong() < 300);
    for (UUID workspace : new UUID[]{personal, work}) {
      var report = mvc.perform(get("/api/analytics/summary").principal(principal)
          .param("workspaceId",workspace.toString()).param("from",LocalDate.parse(date).minusDays(1).toString())
          .param("to",date).param("timezone","UTC"))
          .andExpect(status().isOk()).andExpect(jsonPath("$.completedHabits").value(1))
          .andExpect(jsonPath("$.focusSeconds").value(0)).andReturn().getResponse();
      assertTrue(json.readTree(report.getContentAsString()).get("habitSeconds").asLong() >= 240);
    }
  }

  @Test
  void habitGoalAlarmIsClaimedOnceAndIgnoresEarlyFinish() {
    UUID owner = owner(), habit = UUID.randomUUID();
    jdbc.update("insert into habit(id,owner_id,name,frequency,daily_target_minutes) values (?,?,'Exercise','DAILY',5)",
        habit, owner);
    var early = habitCounter.start(owner, habit);
    assertEquals(Duration.ofMinutes(5), Duration.between(early.startedAt(), early.goalAlarmAt()));
    jdbc.update("""
        update habit_timer set started_at=now()-interval '6 minutes', ended_at=now()-interval '2 minutes',
            goal_alarm_at=now()-interval '1 minute' where id=?
        """, early.id());

    var due = habitCounter.start(owner, habit);
    jdbc.update("""
        update habit_timer set started_at=now()-interval '6 minutes', goal_alarm_at=now()-interval '1 minute' where id=?
        """, due.id());
    habitGoalAlarms.tick();
    var sent = jdbc.queryForObject("select goal_alarm_sent_at from habit_timer where id=?", OffsetDateTime.class, due.id());
    assertNotNull(sent);
    habitGoalAlarms.tick();
    assertEquals(sent, jdbc.queryForObject("select goal_alarm_sent_at from habit_timer where id=?", OffsetDateTime.class, due.id()));
    assertNull(jdbc.queryForObject("select goal_alarm_sent_at from habit_timer where id=?", OffsetDateTime.class, early.id()));
    habitCounter.finish(owner, due.id());
    jdbc.update("update habit set daily_target_minutes=null where id=?", habit);
    assertNull(habitCounter.start(owner, habit).goalAlarmAt());
  }

  @Test
  void migratedHabitCatalogOffersTemplatesWithoutAddingAccountHabits() throws Exception {
    UUID owner = owner();
    Principal principal = owner::toString;
    int before = jdbc.queryForObject("select count(*) from habit where owner_id=?", Integer.class, owner);
    assertEquals(4, before);
    mvc.perform(get("/api/habits/templates").principal(principal))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(org.hamcrest.Matchers.greaterThanOrEqualTo(70)))
        .andExpect(jsonPath("$[?(@.code == 'eat' && @.nameId == 'Makan')]").isNotEmpty())
        .andExpect(jsonPath("$[?(@.code == 'walk' && @.frequency == 'DAILY' && @.dailyTargetMinutes == 20)]").isNotEmpty())
        .andExpect(jsonPath("$[?(@.code == 'video_games' && @.category == 'Leisure')]").isNotEmpty())
        .andExpect(jsonPath("$[?(@.code == 'meal_prep' && @.frequency == 'WEEKLY' && @.weekdays == '6,7')]").isNotEmpty());
    assertEquals(before, jdbc.queryForObject("select count(*) from habit where owner_id=?", Integer.class, owner));
    mvc.perform(post("/api/habits").principal(principal).contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"name":"Weekend meal prep","emoji":"🍲","frequency":"WEEKLY","weekdays":"6,7","dailyTargetMinutes":40}
            """))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.dailyTargetMinutes").value(40));
    assertEquals(30, jdbc.queryForObject(
        "select daily_target_minutes from habit_template where code='meal_prep'", Integer.class));
  }

  @Test
  void detectedSleepUsesAccountPresetAndAvoidsDuplicateOrOverlappingEntries() throws Exception {
    UUID owner = owner(), other = owner();
    Principal principal = owner::toString;
    UUID sleep = jdbc.queryForObject("select id from habit where owner_id=? and preset_key='SLEEP'", UUID.class, owner);
    assertEquals(4, jdbc.queryForObject("select count(*) from habit where owner_id=?", Integer.class, owner));

    var end = java.time.Instant.now().minusSeconds(60);
    var start = end.minusSeconds(28800);
    String input = """
        {"startedAt":"%s","endedAt":"%s"}
        """.formatted(start,end);
    for (int retry=0; retry<2; retry++) {
      mvc.perform(post("/api/habit-counter/detected-sleep").principal(principal)
          .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isNoContent());
    }
    mvc.perform(get("/api/habit-counter").principal(principal)).andExpect(status().isOk())
        .andExpect(jsonPath("$.latest.habitId").value(sleep.toString()))
        .andExpect(jsonPath("$.latest.source").value("ANDROID_SLEEP_ESTIMATE"))
        .andExpect(jsonPath("$.latest.checkedIn").value(true));
    assertEquals(1, jdbc.queryForObject("select count(*) from habit_timer where owner_id=?", Integer.class, owner));
    assertEquals(0, jdbc.queryForObject("select count(*) from habit_timer where owner_id=?", Integer.class, other));

    UUID otherSleep = jdbc.queryForObject("select id from habit where owner_id=? and preset_key='SLEEP'", UUID.class, other);
    jdbc.update("insert into habit_timer(id,owner_id,habit_id,started_at,ended_at) values (?,?,?,?,?)",
        UUID.randomUUID(), other, otherSleep, start.atOffset(java.time.ZoneOffset.UTC), end.atOffset(java.time.ZoneOffset.UTC));
    mvc.perform(post("/api/habit-counter/detected-sleep").principal(other::toString)
        .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isNoContent());
    assertEquals(0, jdbc.queryForObject("""
        select count(*) from habit_timer where owner_id=? and source='ANDROID_SLEEP_ESTIMATE'
        """, Integer.class, other));
  }

  private UUID owner() {
    return accounts.create("time-" + UUID.randomUUID(), "integration-password", "UTC", Account.Role.USER).id();
  }
}
