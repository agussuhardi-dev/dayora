package app.dayora.activity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import app.dayora.focus.application.FocusService;
import app.dayora.focus.domain.FocusSession;
import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.Principal;
import java.time.Instant;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Base64;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest
@EnabledIfEnvironmentVariable(named="DAYORA_POSTGRES_TEST", matches="true")
class ActivityIntegrationTest {
  private static final Instant START = Instant.parse("2026-01-02T08:00:00Z");
  @Autowired WebApplicationContext context;
  @Autowired AccountService accounts;
  @Autowired WorkspaceService workspaces;
  @Autowired FocusService focus;
  @Autowired JdbcTemplate jdbc;
  @Autowired ObjectMapper json;
  private MockMvc mvc;

  @BeforeEach
  void setup() { mvc = MockMvcBuilders.webAppContextSetup(context).build(); }

  @Test
  void syncsIconsOnlyForRecordedAppsAndRemovesOrphansWithHistory() throws Exception {
    Principal user = account()::toString, other = account()::toString;
    UUID phone = UUID.randomUUID(), otherPhone = UUID.randomUUID();
    register(user, phone, "ANDROID", true);
    register(other, otherPhone, "ANDROID", false);
    String reader = "com.example.reader", notes = "com.example.notes";
    upload(user, phone, usage(UUID.randomUUID(), "APP", reader, 1, 10) + "," +
        usage(UUID.randomUUID(), "APP", notes, 2, 12)).andExpect(status().isOk());
    String missing = "/api/activity/devices/{id}/icons/missing";
    mvc.perform(get(missing, phone).principal(user)).andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2));
    var bytes = new ByteArrayOutputStream();
    ImageIO.write(new BufferedImage(48, 48, BufferedImage.TYPE_INT_ARGB), "png", bytes);
    String icon = Base64.getEncoder().encodeToString(bytes.toByteArray());
    String uploadPath = "/api/activity/devices/{id}/icons";
    String body = """
        {"icons":[{"target":"%s","png":"%s"},{"target":"com.example.unused","png":"%s"}]}
        """.formatted(reader, icon, icon);
    mvc.perform(put(uploadPath, otherPhone).principal(other).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isConflict());
    mvc.perform(put(uploadPath, phone).principal(user).contentType(MediaType.APPLICATION_JSON)
        .content(body.replace(icon, "AAAA")))
        .andExpect(status().isBadRequest());
    mvc.perform(put(uploadPath, phone).principal(user).contentType(MediaType.APPLICATION_JSON).content(body))
        .andExpect(status().isNoContent());
    mvc.perform(get(missing, phone).principal(user)).andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0]").value(notes));
    String read = "/api/activity/icons";
    mvc.perform(get(read).principal(user).param("targets", reader + ",com.example.unused"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].target").value(reader)).andExpect(jsonPath("$[0].png").isNotEmpty());
    mvc.perform(get(read).principal(other).param("targets", reader)).andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
    mvc.perform(delete("/api/activity/history").principal(user)
        .param("from", START.toString()).param("to", START.plusSeconds(60).toString()))
        .andExpect(status().isOk());
    mvc.perform(get(read).principal(user).param("targets", reader)).andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
  }

  @Test
  void recordsIndependentlyOfTimersAndReportsOverlapsOnce() throws Exception {
    UUID owner = account(), phone = UUID.randomUUID(), computer = UUID.randomUUID();
    Principal user = owner::toString;
    register(user,phone,"ANDROID",true);
    register(user,computer,"MACOS",true);
    UUID chrome = UUID.randomUUID(), website = UUID.randomUUID(), blocked = UUID.randomUUID();
    upload(user,phone, String.join(",",
        usage(chrome,"APP","com.android.chrome",0,60),
        usage(website,"DOMAIN","youtube.com",20,40),
        event(blocked,"BLOCKED","FEATURE","youtube.com/shorts",55,null)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(3));
    upload(user,computer,usage(UUID.randomUUID(),"APP","com.apple.safari",40,80)).andExpect(status().isOk());

    UUID workspace = workspaces.personal(owner), focusId = UUID.randomUUID();
    jdbc.update("""
        insert into focus_session(id,owner_id,workspace_id,state,duration_seconds,started_at,running_since)
        values (?,?,?,'RUNNING',20,?,?)
        """,focusId,owner,workspace,at(10),at(10));
    jdbc.update("update focus_session set state='COMPLETED',ended_at=?,running_since=null where id=?",at(30),focusId);
    UUID habit = UUID.randomUUID();
    jdbc.update("insert into habit(id,owner_id,name,frequency) values (?,?,'Read','DAILY')",habit,owner);
    jdbc.update("insert into habit_timer(id,owner_id,habit_id,started_at,ended_at) values (?,?,?,?,?)",
        UUID.randomUUID(),owner,habit,at(50),at(70));

    mvc.perform(get("/api/activity/report").principal(user).param("from","2026-01-02").param("to","2026-01-03"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.total.totalMillis").value(80_000))
        .andExpect(jsonPath("$.total.focusMillis").value(20_000)).andExpect(jsonPath("$.total.habitMillis").value(20_000))
        .andExpect(jsonPath("$.total.outsideTimerMillis").value(40_000)).andExpect(jsonPath("$.total.blockedAttempts").value(1))
        .andExpect(jsonPath("$.devices.length()").value(2)).andExpect(jsonPath("$.targets.length()").value(4))
        .andExpect(jsonPath("$.days[1].time.totalMillis").value(0));
    mvc.perform(get("/api/activity/report").principal(user).param("from","2026-01-02").param("to","2026-01-02")
        .param("deviceId",phone.toString())).andExpect(status().isOk()).andExpect(jsonPath("$.total.totalMillis").value(60_000));

    var first = timeline(user, null).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value(blocked.toString()))
        .andExpect(jsonPath("$.items[0].time.totalMillis").value(0)).andReturn().getResponse();
    String cursor = json.readTree(first.getContentAsString()).get("nextCursor").asText();
    timeline(user,cursor).andExpect(status().isOk()).andExpect(jsonPath("$.items[0].target").value("com.apple.safari"));
    mvc.perform(get("/api/activity/contexts").principal(user).param("from",START.toString())
        .param("to",START.plusSeconds(100).toString())).andExpect(status().isOk())
        .andExpect(jsonPath("$[0].context").value("FOCUS")).andExpect(jsonPath("$[0].from").value(START.plusSeconds(10).toString()))
        .andExpect(jsonPath("$[1].context").value("HABIT"));
  }

  @Test
  void tracksDeviceStateAndAttributesBrowserUsageWithoutCountingItTwice() throws Exception {
    UUID owner = account(), desktop = UUID.randomUUID();
    Principal user = owner::toString;
    register(user,desktop,"LINUX",true);
    String domain = usage(UUID.randomUUID(),"DOMAIN","example.com",0,50)
        .replace("\"target\":", "\"application\":\"Firefox\",\"target\":");
    upload(user,desktop,String.join(",",usage(UUID.randomUUID(),"APP","firefox",0,60),domain,
        event(UUID.randomUUID(),"STATE","DEVICE","locked",50,60)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(3));
    mvc.perform(get("/api/activity/report").principal(user).param("from","2026-01-02").param("to","2026-01-02"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.total.totalMillis").value(50_000))
        .andExpect(jsonPath("$.states[0].key").value("locked"))
        .andExpect(jsonPath("$.states[0].time.totalMillis").value(10_000));
    mvc.perform(get("/api/activity/timeline").principal(user).param("from",START.toString())
        .param("to",START.plusSeconds(100).toString())).andExpect(status().isOk())
        .andExpect(jsonPath("$.items[?(@.target=='example.com')].application").value(org.hamcrest.Matchers.contains("firefox")));
  }

  @Test
  void recordsPreviouslyExcludedTargetsAndEnforcesDeviceConsentAndPurge() throws Exception {
    UUID owner = account(), stranger = account(), device = UUID.randomUUID();
    Principal user = owner::toString;
    register(user, device, "WINDOWS", false);
    String saved = usage(UUID.randomUUID(),"APP","notepad.exe",0,20);
    upload(user,device,saved).andExpect(status().isConflict());
    upload(stranger::toString,device,saved).andExpect(status().isNotFound());
    register(user, device, "WINDOWS", true);
    jdbc.update("insert into activity_exclusion(owner_id,target_type,target) values (?,?,?)",
        owner, "DOMAIN", "example.com");
    mvc.perform(get("/api/activity/devices/{id}/policy", device).principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$.exclusions").isEmpty());
    upload(user,device,saved+","+usage(UUID.randomUUID(),"FEATURE","m.example.com/reels",0,20))
        .andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(2)).andExpect(jsonPath("$.ignored").value(0));
    upload(user,device,saved).andExpect(status().isOk()).andExpect(jsonPath("$.duplicates").value(1));
    upload(user,device,saved.replace("notepad.exe","calc.exe")).andExpect(status().isConflict());
    upload(user,device,usage(UUID.randomUUID(),"DOMAIN","https://example.com/private?id=42",0,20))
        .andExpect(status().isBadRequest());

    mvc.perform(delete("/api/activity/history").principal(user).param("deviceId",device.toString())
        .param("from", START.toString()).param("to", START.plusSeconds(60).toString()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.deleted").value(2));
    upload(user,device,saved).andExpect(status().isOk()).andExpect(jsonPath("$.ignored").value(1));
    timeline(user,null).andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(0));
  }

  @Test
  void servesEffectiveRulesAndRejectsStaleUpdates() throws Exception {
    UUID owner=account(), device=UUID.randomUUID(), personal=workspaces.personal(owner);
    Principal user=owner::toString;
    register(user,device,"ANDROID",false);
    String input = """
        {"targetType":"APP","target":"com.example.game","mode":"FOCUS","enabled":true}
        """;
    var response = mvc.perform(post("/api/activity/rules").principal(user).contentType(MediaType.APPLICATION_JSON).content(input))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.revision").value(1)).andReturn().getResponse();
    String rule = json.readTree(response.getContentAsString()).get("id").asText();
    var session=focus.start(owner,personal,null,FocusSession.Mode.POMODORO,null,25,5,15);
    mvc.perform(get("/api/activity/devices/{id}/policy",device).principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$.syncEnabled").value(false))
        .andExpect(jsonPath("$.rules[0].blockingNow").value(true));
    focus.transition(owner,session.id(),FocusSession.Action.PAUSE);
    assertEquals(1,jdbc.queryForObject("""
        select count(*) from activity_focus_period where session_id=? and ended_at is not null
        """,Integer.class,session.id()));
    mvc.perform(get("/api/activity/devices/{id}/policy",device).principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$.rules[0].blockingNow").value(false));
    mvc.perform(put("/api/activity/rules/{id}",rule).principal(user).param("baseRevision","1")
        .contentType(MediaType.APPLICATION_JSON).content(input.replace("true","false")))
        .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2));
    mvc.perform(put("/api/activity/rules/{id}",rule).principal(user).param("baseRevision","1")
        .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isConflict());
    mvc.perform(post("/api/activity/rules").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"targetType":"DOMAIN","target":"example.com","mode":"SCHEDULE","enabled":true,
             "schedule":{"timezone":"Asia/Makassar","startsAt":"22:00","endsAt":"06:00","weekdays":[5]}}
            """)).andExpect(status().isCreated()).andExpect(jsonPath("$.schedule.weekdays[0]").value(5));
    mvc.perform(post("/api/activity/rules").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"targetType":"FEATURE","target":"com.google.android.youtube/shorts","mode":"BLOCK_NOW","enabled":true}
            """)).andExpect(status().isCreated());
    mvc.perform(get("/api/activity/devices/{id}/policy",device).principal(user))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rules[?(@.rule.target == 'com.google.android.youtube/shorts' && @.blockingNow == true)]").isNotEmpty());
    mvc.perform(post("/api/activity/rules").principal(user).contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"targetType":"FEATURE","target":"com.facebook.katana/reels","mode":"DAILY_LIMIT","enabled":true,
             "limitSeconds":900,"limitTimezone":"Asia/Makassar"}
            """)).andExpect(status().isCreated());
    mvc.perform(get("/api/activity/devices/{id}/policy",device).principal(user))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rules[?(@.rule.target == 'com.facebook.katana/reels' && @.requiresLocalUsage == true && @.rule.limitSeconds == 900)]").isNotEmpty());
  }

  @Test
  void eveningRuleContinuesIntoTheNextLocalDay() {
    var schedule = new ActivityRules.Schedule("Asia/Makassar",LocalTime.of(22,0),LocalTime.of(6,0),List.of(5));
    var rule = new ActivityRules.Rule(UUID.randomUUID(),null,ActivityTypes.TargetType.APP,"com.example.game",
        ActivityRules.Mode.SCHEDULE,true,null,schedule,null,null,1);
    assertTrue(ActivityRules.active(rule,Instant.parse("2026-01-02T17:30:00Z"),false));
    assertFalse(ActivityRules.active(rule,Instant.parse("2026-01-02T22:00:00Z"),false));
  }

  private ResultActions timeline(Principal user, String after) throws Exception {
    var request = get("/api/activity/timeline").principal(user).param("from",START.toString())
        .param("to",START.plusSeconds(100).toString()).param("size","1");
    if (after != null) request.param("after",after);
    return mvc.perform(request);
  }

  @Test
  void replacesAndRemovesOnlyTheSelectedDevicesDailyLimit() throws Exception {
    UUID owner = account(), phone = UUID.randomUUID(), tablet = UUID.randomUUID();
    Principal user = owner::toString;
    UUID other = account();
    Principal stranger = other::toString;
    register(user,phone,"ANDROID",false);
    register(user,tablet,"ANDROID",false);
    String app = "com.example.reader";
    String path = "/api/activity/devices/" + phone + "/daily-limits/" + app;
    String limit = "{\"limitSeconds\":1800,\"timezone\":\"Asia/Makassar\"}";
    mvc.perform(put(path).principal(stranger).contentType(MediaType.APPLICATION_JSON).content(limit))
        .andExpect(status().isNotFound());
    mvc.perform(put(path).principal(user).contentType(MediaType.APPLICATION_JSON).content(limit.replace("1800","0")))
        .andExpect(status().isBadRequest());
    mvc.perform(put(path).principal(user).contentType(MediaType.APPLICATION_JSON).content(limit.replace("Asia/Makassar","Invalid/Zone")))
        .andExpect(status().isBadRequest());
    for (int retry = 0; retry < 2; retry++) {
      mvc.perform(put(path).principal(user).contentType(MediaType.APPLICATION_JSON).content(limit))
          .andExpect(status().isNoContent());
    }
    mvc.perform(get("/api/activity/devices/{id}/policy",phone).principal(user))
        .andExpect(status().isOk()).andExpect(jsonPath("$.focusRunning").value(false))
        .andExpect(jsonPath("$.rules.length()").value(1))
        .andExpect(jsonPath("$.rules[0].requiresLocalUsage").value(true))
        .andExpect(jsonPath("$.rules[0].rule.limitTimezone").value("Asia/Makassar"))
        .andExpect(jsonPath("$.rules[0].rule.limitSeconds").value(1800))
        .andExpect(jsonPath("$.rules[0].rule.revision").value(1));
    mvc.perform(post("/api/activity/rules").principal(user).contentType(MediaType.APPLICATION_JSON).content("""
        {"deviceId":"%s","targetType":"APP","target":"com.example.reader","mode":"DAILY_LIMIT","enabled":true,"limitSeconds":300}
        """.formatted(phone))).andExpect(status().isCreated());
    mvc.perform(put(path).principal(user).contentType(MediaType.APPLICATION_JSON).content(limit.replace("1800","3600")))
        .andExpect(status().isNoContent());
    mvc.perform(get("/api/activity/devices/{id}/policy",phone).principal(user))
        .andExpect(jsonPath("$.rules.length()").value(1)).andExpect(jsonPath("$.rules[0].rule.limitSeconds").value(3600));
    mvc.perform(get("/api/activity/devices/{id}/policy",tablet).principal(user))
        .andExpect(jsonPath("$.rules.length()").value(0));

    mvc.perform(post("/api/activity/rules").principal(user).contentType(MediaType.APPLICATION_JSON).content("""
        {"targetType":"APP","target":"com.example.reader","mode":"DAILY_LIMIT","enabled":true,"limitSeconds":7200}
        """)).andExpect(status().isCreated());
    for (int retry = 0; retry < 2; retry++) {
      mvc.perform(delete(path).principal(user)).andExpect(status().isNoContent());
    }
    mvc.perform(get("/api/activity/devices/{id}/policy",phone).principal(user))
        .andExpect(jsonPath("$.rules.length()").value(1))
        .andExpect(jsonPath("$.rules[0].rule.limitSeconds").value(7200));
  }

  private void register(Principal principal, UUID device, String platform, boolean sync) throws Exception {
    mvc.perform(put("/api/activity/devices/{id}",device).principal(principal).contentType(MediaType.APPLICATION_JSON)
        .content("""
            {"name":"Device","platform":"%s","syncEnabled":%s}
            """.formatted(platform,sync))).andExpect(status().isOk());
  }

  private ResultActions upload(Principal principal, UUID device, String events) throws Exception {
    return mvc.perform(post("/api/activity/devices/{id}/events",device).principal(principal)
        .contentType(MediaType.APPLICATION_JSON).content("{\"events\":["+events+"]}"));
  }

  private static OffsetDateTime at(int seconds) { return START.plusSeconds(seconds).atOffset(ZoneOffset.UTC); }

  private static String usage(UUID id, String type, String target, int start, int end) {
    return event(id,"USAGE",type,target,start,end);
  }

  private static String event(UUID id, String kind, String type, String target, int start, Integer end) {
    return """
        {"id":"%s","kind":"%s","targetType":"%s","target":"%s","startedAt":"%s","endedAt":%s}
        """.formatted(id,kind,type,target,START.plusSeconds(start),end == null ? "null" : "\"" + START.plusSeconds(end) + "\"");
  }

  private UUID account() {
    return accounts.create("activity-"+UUID.randomUUID(),"activity-audit-password","UTC",Account.Role.USER).id();
  }
}
