package app.dayora.project;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "DAYORA_POSTGRES_TEST", matches = "true")
class ProjectApiIntegrationTest {
  @Autowired WebApplicationContext context;
  @Autowired AccountService accounts;
  @Autowired WorkspaceService workspaces;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate jdbc;

  @Test
  void taskCreationStoresTheProjectAndRejectsUnavailableProjectsWithoutCreatingATask() throws Exception {
    UUID owner = accounts.create("project-task-" + UUID.randomUUID(), "integration-password", "UTC", Account.Role.USER).id();
    UUID workspace = workspaces.personal(owner), otherWorkspace = workspaces.create(owner, "Other").id();
    UUID project = UUID.randomUUID(), foreign = UUID.randomUUID(), archived = UUID.randomUUID(), key = UUID.randomUUID();
    jdbc.update("insert into project(id,owner_id,workspace_id,name,archived) values(?,?,?,'Planning',false)", project, owner, workspace);
    jdbc.update("insert into project(id,owner_id,workspace_id,name,archived) values(?,?,?,'Other',false)", foreign, owner, otherWorkspace);
    jdbc.update("insert into project(id,owner_id,workspace_id,name,archived) values(?,?,?,'Archived',true)", archived, owner, workspace);
    var mvc = MockMvcBuilders.webAppContextSetup(context).build();
    String input = """
        {"title":"Draft agenda","workspaceId":"%s","projectId":"%s"}
        """.formatted(workspace, project);
    for (int attempt = 0; attempt < 2; attempt++) {
      mvc.perform(post("/api/tasks").principal(owner::toString).header("Idempotency-Key", key)
          .contentType(MediaType.APPLICATION_JSON).content(input))
          .andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(key.toString()))
          .andExpect(jsonPath("$.projectId").value(project.toString()));
    }
    for (UUID invalidProject : new UUID[]{foreign, archived, UUID.randomUUID()}) {
      mvc.perform(post("/api/tasks").principal(owner::toString).contentType(MediaType.APPLICATION_JSON)
          .content(input.replace(project.toString(), invalidProject.toString())))
          .andExpect(status().isBadRequest());
    }
    mvc.perform(get("/api/tasks").principal(owner::toString).param("workspaceId", workspace.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.totalElements").value(1))
        .andExpect(jsonPath("$.content[0].projectId").value(project.toString()));
  }

  @Test
  void omittedArchivedDefaultsToFalseOnCreateAndPreservesStateOnUpdate() throws Exception {
    UUID owner = accounts.create("project-" + UUID.randomUUID(),"integration-password","UTC",Account.Role.USER).id();
    String path = "/api/workspaces/" + workspaces.personal(owner) + "/projects";
    var mvc = MockMvcBuilders.webAppContextSetup(context).build();

    var created = mvc.perform(post(path).principal(owner::toString).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Planning\"}"))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.archived").value(false))
        .andReturn().getResponse();
    String id = json.readTree(created.getContentAsString()).get("id").asText();

    mvc.perform(put(path + "/{id}",id).principal(owner::toString).param("baseRevision","1")
        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Planning\",\"archived\":true}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.archived").value(true));
    mvc.perform(put(path + "/{id}",id).principal(owner::toString).param("baseRevision","2")
        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"Renamed\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Renamed"))
        .andExpect(jsonPath("$.archived").value(true));
  }
}
