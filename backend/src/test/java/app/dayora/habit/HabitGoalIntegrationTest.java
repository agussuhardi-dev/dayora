package app.dayora.habit;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@EnabledIfEnvironmentVariable(named = "DAYORA_POSTGRES_TEST", matches = "true")
class HabitGoalIntegrationTest {
  private static final ZoneId ZONE = ZoneId.of("Asia/Makassar");
  private static final String INSERT_GOAL =
      "insert into habit_goal (owner_id,habit_id,effective_week,target_count) values (?,?,?,?)";

  @Autowired WebApplicationContext context;
  @Autowired AccountService accounts;
  @Autowired WorkspaceService workspaces;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper json;
  private MockMvc mvc;

  @BeforeEach
  void setup() {
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
  }

  @Test
  void targetsApplyByWeekAndDeactivationPreservesHistory() throws Exception {
    UUID owner = owner();
    var habit = createHabit(owner);
    String path = habit.path() + "/goal";
    LocalDate monday = currentWeek();
    LocalDate previous = monday.minusWeeks(1), next = monday.plusWeeks(1);
    jdbc.update(INSERT_GOAL, owner, habit.id(), previous, 2);

    for (LocalDate date : new LocalDate[]{previous.minusDays(1), previous, previous.plusDays(6), monday, next}) {
      mvc.perform(post(habit.path() + "/logs/{date}", date).principal(owner::toString)).andExpect(status().isOk());
    }
    mvc.perform(get(path).principal(owner::toString).param("week", previous.plusDays(6).toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.weekStart").value(previous.toString()))
        .andExpect(jsonPath("$.weekEndExclusive").value(monday.toString()))
        .andExpect(jsonPath("$.targetCount").value(2)).andExpect(jsonPath("$.completedCount").value(2))
        .andExpect(jsonPath("$.reached").value(true));

    for (int retry = 0; retry < 2; retry++) {
      mvc.perform(put(path).principal(owner::toString).contentType(MediaType.APPLICATION_JSON)
          .content("""
              {"targetCount":3}
              """))
          .andExpect(status().isOk()).andExpect(jsonPath("$.effectiveWeek").value(monday.toString()))
          .andExpect(jsonPath("$.targetCount").value(3)).andExpect(jsonPath("$.completedCount").value(1));
    }
    assertEquals(1, jdbc.queryForObject("select count(*) from habit_goal where habit_id=? and effective_week=?",
        Integer.class, habit.id(), monday));

    mvc.perform(delete(habit.path() + "/logs/{date}", monday).principal(owner::toString)).andExpect(status().isNoContent());
    mvc.perform(get(path).principal(owner::toString))
        .andExpect(status().isOk()).andExpect(jsonPath("$.weekStart").value(monday.toString()))
        .andExpect(jsonPath("$.completedCount").value(0));
    mvc.perform(get(path).principal(owner::toString).param("week", next.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.targetCount").value(3))
        .andExpect(jsonPath("$.completedCount").value(0));
    mvc.perform(delete(path).principal(owner::toString).param("effectiveWeek", next.toString()))
        .andExpect(status().isNoContent());
    mvc.perform(get(path).principal(owner::toString).param("week", next.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.targetCount").isEmpty())
        .andExpect(jsonPath("$.effectiveWeek").value(next.toString())).andExpect(jsonPath("$.reached").value(false));
    mvc.perform(get(path).principal(owner::toString)).andExpect(status().isOk()).andExpect(jsonPath("$.targetCount").value(3));
    mvc.perform(get(path).principal(owner::toString).param("week", previous.toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.targetCount").value(2)).andExpect(jsonPath("$.reached").value(true));
  }

  @Test
  void goalIsScopedToHabitAndRejectsInvalidTargetsAndEffectiveWeeks() throws Exception {
    UUID owner = owner(), other = owner();
    var habit = createHabit(owner);
    String path = habit.path() + "/goal";
    LocalDate monday = currentWeek();
    mvc.perform(get(path).principal(owner::toString))
        .andExpect(status().isOk()).andExpect(jsonPath("$.targetCount").isEmpty())
        .andExpect(jsonPath("$.completedCount").value(0));

    mvc.perform(get(path).principal(other::toString)).andExpect(status().isNotFound());
    mvc.perform(put(path).principal(other::toString).contentType(MediaType.APPLICATION_JSON).content("{\"targetCount\":3}"))
        .andExpect(status().isNotFound());
    mvc.perform(delete(path).principal(other::toString)).andExpect(status().isNotFound());
    String wrongWorkspace = path.replace(habit.workspace().toString(), workspaces.create(owner, "Other").id().toString());
    mvc.perform(get(wrongWorkspace).principal(owner::toString)).andExpect(status().isNotFound());

    for (String invalid : new String[]{
        "{\"targetCount\":0}", "{\"targetCount\":8}", "{}",
        "{\"targetCount\":3,\"effectiveWeek\":\"" + monday.minusWeeks(1) + "\"}",
        "{\"targetCount\":3,\"effectiveWeek\":\"" + monday.plusDays(1) + "\"}"}) {
      mvc.perform(put(path).principal(owner::toString).contentType(MediaType.APPLICATION_JSON).content(invalid))
          .andExpect(status().isBadRequest());
    }
    mvc.perform(delete(path).principal(owner::toString).param("effectiveWeek", monday.minusWeeks(1).toString()))
        .andExpect(status().isBadRequest());

    assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(INSERT_GOAL, other, habit.id(), monday, 3));
    assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(INSERT_GOAL, owner, habit.id(), monday, 8));
    assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(INSERT_GOAL, owner, habit.id(), monday.plusDays(1), 3));
  }

  private UUID owner() {
    return accounts.create("goal-" + UUID.randomUUID(), "integration-password", ZONE.getId(), Account.Role.USER).id();
  }

  private Habit createHabit(UUID owner) throws Exception {
    UUID workspace = workspaces.personal(owner);
    String habits = "/api/workspaces/" + workspace + "/habits";
    var response = mvc.perform(post(habits).principal(owner::toString).contentType(MediaType.APPLICATION_JSON)
        .content("{\"name\":\"Exercise\",\"frequency\":\"DAILY\"}"))
        .andExpect(status().isCreated()).andReturn().getResponse();
    UUID id = UUID.fromString(json.readTree(response.getContentAsString()).get("id").asText());
    return new Habit(id, workspace, habits + "/" + id);
  }

  private static LocalDate currentWeek() {
    return LocalDate.now(ZONE).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
  }

  private record Habit(UUID id, UUID workspace, String path) {}
}
