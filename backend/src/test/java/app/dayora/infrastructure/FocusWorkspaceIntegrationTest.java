package app.dayora.infrastructure;

import app.dayora.focus.application.FocusService;
import app.dayora.focus.domain.FocusSession;
import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.workspace.WorkspaceService;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named="DAYORA_POSTGRES_TEST", matches="true")
class FocusWorkspaceIntegrationTest {
  @Autowired FocusService focus;
  @Autowired WorkspaceService workspaces;
  @Autowired AccountService accounts;
  @Autowired JdbcTemplate jdbc;
  private UUID owner() {
    String name="focus-"+UUID.randomUUID();
    accounts.create(name,"integration-password","UTC",Account.Role.USER);
    return accounts.byUsername(name).id();
  }
  @Test void workspaceSurvivesCompletionAndPomodoroNext() {
    UUID owner=owner(),workspace=workspaces.create(owner,"Work").id();
    var session=focus.start(owner,workspace,null,FocusSession.Mode.POMODORO,null,1,1,1);
    var completed=focus.transition(owner,session.id(),FocusSession.Action.COMPLETE);
    assertEquals(workspace,completed.workspaceId());
    assertEquals(workspace,jdbc.queryForObject("select workspace_id from time_entry where focus_session_id=?",UUID.class,session.id()));
    var next=focus.next(owner,session.id());
    assertEquals(workspace,next.workspaceId());
    assertEquals(workspace,focus.get(owner,next.id()).workspaceId());
    assertEquals(2,focus.history(owner,workspace).size());
    assertTrue(focus.history(owner,workspaces.personal(owner)).isEmpty());
  }
  @Test void legacyUsesPersonal() {
    UUID owner=owner();
    assertEquals(workspaces.personal(owner),focus.start(owner,null,60).workspaceId());
    assertTrue(focus.history(owner()).isEmpty());
  }

  @Test void authoritativeStatusFollowsPauseResumeFinishCancelAndNext() {
    UUID owner=owner(), workspace=workspaces.personal(owner);
    var session=focus.start(owner,workspace,null,FocusSession.Mode.POMODORO,null,1,1,1);
    assertEquals(session.id(),focus.status(owner).current().id());
    focus.transition(owner,session.id(),FocusSession.Action.PAUSE);
    var paused=focus.status(owner);
    assertEquals(FocusSession.State.PAUSED,paused.current().state());
    assertNull(paused.current().runningSince());
    assertTrue(paused.epochMillis()>0);
    focus.transition(owner,session.id(),FocusSession.Action.RESUME);
    assertNotNull(focus.status(owner).current().runningSince());
    focus.transition(owner,session.id(),FocusSession.Action.COMPLETE);
    assertNull(focus.status(owner).current());
    assertEquals(FocusSession.State.COMPLETED,focus.status(owner).latest().state());
    var next=focus.next(owner,session.id());
    assertEquals(FocusSession.Phase.SHORT_BREAK,next.phase());
    assertEquals(next.id(),focus.status(owner).current().id());
    focus.transition(owner,next.id(),FocusSession.Action.CANCEL);
    var stopped=focus.status(owner);
    assertNull(stopped.current());
    assertEquals(next.id(),stopped.latest().id());
    assertEquals(FocusSession.State.CANCELLED,stopped.latest().state());
    assertNull(focus.status(owner()).latest());
  }

  @Test void expiredCountUpIsOnlyReturnedAsTerminalHistory() {
    UUID owner=owner(), workspace=workspaces.personal(owner), id=UUID.randomUUID();
    Instant started=Instant.now().minusSeconds(100);
    jdbc.update("""
        insert into focus_session(id,owner_id,workspace_id,state,mode,phase,duration_seconds,started_at,running_since)
        values(?,?,?,'RUNNING','NORMAL','FOCUS',60,?,?)
        """,id,owner,workspace,Timestamp.from(started),Timestamp.from(started));
    var status=focus.status(owner);
    assertNull(status.current());
    assertEquals(id,status.latest().id());
    assertEquals(60,status.latest().activeDurationSeconds());
    assertTrue(focus.current(owner).isEmpty());
    assertEquals(1L,jdbc.queryForObject("select count(*) from time_entry where focus_session_id=?",Long.class,id));
  }

  @Test void recoveringOverdueFocusCreatesOneTimeEntryAndStartsOneBreak() {
    UUID owner=owner(), workspace=workspaces.personal(owner), session=UUID.randomUUID();
    Instant started=Instant.now().minusSeconds(600);
    jdbc.update("""
        insert into focus_session(id,owner_id,workspace_id,state,mode,phase,duration_seconds,started_at,running_since)
        values(?,?,?,'RUNNING','POMODORO','FOCUS',60,?,?)
        """,session,owner,workspace,Timestamp.from(started),Timestamp.from(started));
    Instant recovery=Instant.now();
    focus.advanceExpiredPomodoros();
    focus.advanceExpiredPomodoros();
    var active=focus.current(owner).orElseThrow();
    assertEquals(FocusSession.Phase.SHORT_BREAK,active.phase());
    assertEquals(1,active.completedFocusCount());
    assertFalse(active.startedAt().isBefore(recovery));
    assertEquals(2,focus.history(owner,workspace).size());
    assertEquals(1L,jdbc.queryForObject("select count(*) from time_entry where focus_session_id=?",Long.class,session));
    assertEquals(60L,jdbc.queryForObject("select duration_seconds from time_entry where focus_session_id=?",Long.class,session));
  }
}
