package app.dayora.tracking;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import app.dayora.focus.application.FocusService;
import app.dayora.focus.domain.FocusSession;
import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.security.Principal;
import java.time.Instant;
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
    jdbc.update("insert into habit(id,owner_id,workspace_id,name,frequency) values (?,?,?,'Read','DAILY')",
        habit, owner, workspace);
    Principal principal = owner::toString;
    String start = """
        {"workspaceId":"%s","habitId":"%s","durationSeconds":60}
        """.formatted(workspace, habit);
    UUID otherWorkspace = workspaces.create(owner, "Work").id();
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
    jdbc.update("insert into habit(id,owner_id,workspace_id,name,frequency) values (?,?,?,'Read','DAILY')",
        habit, owner, workspace);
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

  private UUID owner() {
    return accounts.create("time-" + UUID.randomUUID(), "integration-password", "UTC", Account.Role.USER).id();
  }
}
