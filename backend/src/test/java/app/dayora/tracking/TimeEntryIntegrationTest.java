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
import java.util.UUID;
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

  private UUID owner() {
    return accounts.create("time-" + UUID.randomUUID(), "integration-password", "UTC", Account.Role.USER).id();
  }
}
