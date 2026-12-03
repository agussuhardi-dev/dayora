package app.dayora.sync;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import app.dayora.push.AccountEvents;
import app.dayora.workspace.WorkspaceService;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@RecordApplicationEvents
class SyncIntegrationTest {
 @Autowired SyncService sync; @Autowired AccountService accounts; @Autowired WorkspaceService workspaces; @Autowired ObjectMapper json;
 @Autowired JdbcTemplate jdbc;
 @Autowired ApplicationEvents events;
 private UUID owner(){return accounts.create("sync-"+UUID.randomUUID(),"integration-password","UTC",Account.Role.USER).id();}
 @Test void bootstrapPushIdempotencyConflictDeleteAndCursor(){
  UUID owner=owner(),device=UUID.randomUUID(),id=UUID.randomUUID(),workspace=workspaces.personal(owner); sync.bootstrap(owner,device);
  var payload=json.createObjectNode().put("title","offline").put("workspaceId",workspace.toString()).put("priority","NONE").put("status","TODO");
  var op=new SyncService.Operation(UUID.randomUUID(),"TASK",id,0,"UPSERT",payload); var request=new SyncService.Push(device,List.of(op));
  var first=sync.push(owner,request); assertEquals(1,first.results().getFirst().revision());
  assertEquals(first.results(),sync.push(owner,request).results());
  var changed=payload.deepCopy().put("title","changed");
  assertThrows(SyncConflict.class,()->sync.push(owner,new SyncService.Push(device,List.of(new SyncService.Operation(UUID.randomUUID(),"TASK",id,0,"UPSERT",changed)))));
  var deleted=sync.push(owner,new SyncService.Push(device,List.of(new SyncService.Operation(UUID.randomUUID(),"TASK",id,1,"DELETE",json.createObjectNode()))));
  assertTrue(deleted.results().getFirst().deleted()); assertFalse(sync.pull(owner,device,first.cursor(),100).changes().isEmpty());
  assertThrows(IllegalArgumentException.class,()->sync.pull(owner,UUID.randomUUID(),0,100));
 }
 @Test void deviceCannotCrossAccounts(){UUID owner=owner(),other=owner(),device=UUID.randomUUID();sync.bootstrap(owner,device);assertThrows(IllegalArgumentException.class,()->sync.pull(other,device,0,10));}

 @Test void habitLogIsScopedToOwnerAndSynchronizesDeletion(){
  UUID owner=owner(),other=owner(),writer=UUID.randomUUID(),reader=UUID.randomUUID(),otherDevice=UUID.randomUUID();
  UUID habit=UUID.randomUUID(),workspace=workspaces.personal(owner);
  sync.bootstrap(owner,writer);
  sync.bootstrap(other,otherDevice);
  var habitPayload=json.createObjectNode().put("workspaceId",workspace.toString()).put("name","Read").put("frequency","DAILY");
  sync.push(owner,new SyncService.Push(writer,List.of(new SyncService.Operation(UUID.randomUUID(),"HABIT",habit,0,"UPSERT",habitPayload))));
  long cursor=sync.bootstrap(owner,reader).cursor();
  String date="2026-12-02";
  UUID logId=jdbc.queryForObject("select md5(?)::uuid",UUID.class,habit+":"+date);
  var logPayload=json.createObjectNode().put("habitId",habit.toString()).put("completedDate",date);
  var create=new SyncService.Operation(UUID.randomUUID(),"HABIT_LOG",logId,0,"UPSERT",logPayload);
  assertThrows(IllegalArgumentException.class,()->sync.push(other,new SyncService.Push(otherDevice,List.of(create))));
  assertThrows(DataIntegrityViolationException.class,()->jdbc.update(
      "insert into habit_log(habit_id,owner_id,completed_date) values(?,?,cast(? as date))",habit,other,date));
  var mismatched=new SyncService.Operation(UUID.randomUUID(),"HABIT_LOG",UUID.randomUUID(),0,"UPSERT",logPayload);
  assertThrows(IllegalArgumentException.class,()->sync.push(owner,new SyncService.Push(writer,List.of(mismatched))));

  var request=new SyncService.Push(writer,List.of(create));
  var created=sync.push(owner,request);
  assertEquals(created.results(),sync.push(owner,request).results());
  var changes=sync.pull(owner,reader,cursor,100).changes();
  assertEquals(1,changes.size());
  assertEquals(logId,changes.getFirst().entityId());
  assertFalse(changes.getFirst().deleted());

  var delete=new SyncService.Operation(UUID.randomUUID(),"HABIT_LOG",logId,1,"DELETE",logPayload);
  sync.push(owner,new SyncService.Push(writer,List.of(delete)));
  var removed=sync.pull(owner,reader,created.cursor(),100).changes().getFirst();
  assertEquals(logId,removed.entityId());
  assertEquals(2,removed.revision());
  assertTrue(removed.deleted());
 }

 @Test void timeBlockKeepsItsPlanningFieldsWhenUpdatedByAnOlderDevice(){
  UUID owner=owner(),device=UUID.randomUUID(),workspace=workspaces.personal(owner);
  UUID project=UUID.randomUUID(),calendarId=UUID.randomUUID();
  sync.bootstrap(owner,device);
  var projectPayload=json.createObjectNode().put("workspaceId",workspace.toString()).put("name","Planning");
  var blockPayload=json.createObjectNode().put("workspaceId",workspace.toString()).put("title","Block")
      .put("startsAt","2026-12-02T15:30:00Z").put("endsAt","2026-12-02T16:30:00Z").put("timezone","Asia/Makassar");
  var newPayload=blockPayload.deepCopy().put("kind","TIME_BLOCK").put("projectId",project.toString());
  sync.push(owner,new SyncService.Push(device,List.of(
      new SyncService.Operation(UUID.randomUUID(),"PROJECT",project,0,"UPSERT",projectPayload),
      new SyncService.Operation(UUID.randomUUID(),"CALENDAR_EVENT",calendarId,0,"UPSERT",newPayload))));
  var edit=new SyncService.Operation(UUID.randomUUID(),"CALENDAR_EVENT",calendarId,1,"UPSERT",blockPayload.put("title","Edited"));
  var result=sync.push(owner,new SyncService.Push(device,List.of(edit))).results().getFirst();
  assertEquals("TIME_BLOCK",result.payload().get("kind").asText());
  assertEquals(project.toString(),result.payload().get("projectId").asText());
  assertEquals("Edited",result.payload().get("title").asText());
 }

 @Test void legacyNoteWritesPreserveMarkdownAndDeletePublishesTombstone(){
  UUID owner=owner(),device=UUID.randomUUID(),workspace=workspaces.personal(owner),id=UUID.randomUUID();
  sync.bootstrap(owner,device);
  var payload=json.createObjectNode().put("workspaceId",workspace.toString()).put("title","Plan")
      .put("body","**Important**").put("bodyFormat","MARKDOWN");
  var created=sync.push(owner,new SyncService.Push(device,List.of(
      new SyncService.Operation(UUID.randomUUID(),"NOTE",id,0,"UPSERT",payload))));
  assertEquals("MARKDOWN",created.results().getFirst().payload().get("bodyFormat").asText());
  payload.remove("bodyFormat");
  sync.push(owner,new SyncService.Push(device,List.of(
      new SyncService.Operation(UUID.randomUUID(),"NOTE",id,1,"UPSERT",payload.put("body","_Edited_")))));
  assertEquals("MARKDOWN",sync.pull(owner,device,created.cursor(),100).changes().getFirst().payload().get("bodyFormat").asText());
  var deleted=sync.push(owner,new SyncService.Push(device,List.of(
      new SyncService.Operation(UUID.randomUUID(),"NOTE",id,2,"DELETE",json.createObjectNode()))));
  assertTrue(deleted.results().getFirst().deleted());
 }

 @Test void projectSyncRejectsWrongWorkspaceAndInvalidatesOnlyNewChanges(){
  UUID owner=owner(),device=UUID.randomUUID(),workspace=workspaces.personal(owner);
  UUID otherWorkspace=workspaces.create(owner,"Other").id(), project=UUID.randomUUID(), task=UUID.randomUUID();
  sync.bootstrap(owner,device);
  var scope=json.createObjectNode().put("workspaceId",workspace.toString());
  sync.push(owner,new SyncService.Push(device,List.of(
      new SyncService.Operation(UUID.randomUUID(),"PROJECT",project,0,"UPSERT",scope.deepCopy().put("name","Planning")),
      new SyncService.Operation(UUID.randomUUID(),"TASK",task,0,"UPSERT",
          scope.deepCopy().put("title","Linked").put("projectId",project.toString())))));
  events.clear();

  var wrongScope=json.createObjectNode().put("workspaceId",otherWorkspace.toString());
  var wrong=new SyncService.Operation(UUID.randomUUID(),"PROJECT",project,1,"DELETE",wrongScope);
  assertThrows(SyncConflict.class,()->sync.push(owner,new SyncService.Push(device,List.of(wrong))));
  assertEquals(project,jdbc.queryForObject("select project_id from task where id=?",UUID.class,task));
  assertEquals(0,events.stream(AccountEvents.Committed.class).count());

  var delete=new SyncService.Operation(UUID.randomUUID(),"PROJECT",project,1,"DELETE",scope);
  var note=new SyncService.Operation(UUID.randomUUID(),"NOTE",UUID.randomUUID(),0,"UPSERT",
      scope.deepCopy().put("title","After planning").put("body",""));
  var batch=new SyncService.Push(device,List.of(delete,note));
  var result=sync.push(owner,batch);
  assertTrue(result.results().getFirst().deleted());
  assertNull(jdbc.queryForObject("select project_id from task where id=?",UUID.class,task));
  assertEquals(1,events.stream(AccountEvents.Committed.class).filter(e->e.owner().equals(owner)).count());
  assertEquals(result.results(),sync.push(owner,batch).results());
  assertEquals(1,events.stream(AccountEvents.Committed.class).filter(e->e.owner().equals(owner)).count());
 }
}
