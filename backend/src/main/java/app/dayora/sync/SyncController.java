package app.dayora.sync;

import app.dayora.calendar.application.CalendarService;
import app.dayora.calendar.domain.CalendarEvent;
import app.dayora.habit.HabitSchedule;
import app.dayora.note.Note.BodyFormat;
import app.dayora.push.AccountEvents;
import app.dayora.task.application.TaskService;
import app.dayora.task.domain.*;
import java.security.Principal;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.*;

@RestController @RequestMapping("/api/sync")
public class SyncController {
 private final SyncService service; SyncController(SyncService service){this.service=service;}
 @GetMapping("/bootstrap") SyncService.Page bootstrap(@RequestParam UUID deviceId,Principal p){return service.bootstrap(owner(p),deviceId);}
 @GetMapping("/pull") SyncService.Page pull(@RequestParam UUID deviceId,@RequestParam long cursor,@RequestParam(defaultValue="500") int limit,Principal p){return service.pull(owner(p),deviceId,cursor,limit);}
 @PostMapping("/push") SyncService.PushResult push(@RequestBody SyncService.Push request,Principal p){return service.push(owner(p),request);}
 private static UUID owner(Principal p){return UUID.fromString(p.getName());}
}

@Service class SyncService {
 record Change(long cursor,String entityType,UUID entityId,long revision,boolean deleted,JsonNode payload){}
 record Page(long cursor,List<Change> changes,boolean hasMore){}
 record Operation(UUID operationId,String entityType,UUID entityId,long baseRevision,String action,JsonNode payload){}
 record Push(UUID deviceId,List<Operation> operations){}
 record Result(UUID operationId,String entityType,UUID entityId,long revision,boolean deleted,JsonNode payload){}
 record PushResult(long cursor,List<Result> results){}
 static class Conflict extends SyncConflict {}
 private final JdbcTemplate jdbc; private final ObjectMapper json; private final TaskService tasks; private final CalendarService calendar;
 private final AccountEvents events;
 SyncService(JdbcTemplate jdbc,ObjectMapper json,TaskService tasks,CalendarService calendar,AccountEvents events){
  this.jdbc=jdbc;this.json=json;this.tasks=tasks;this.calendar=calendar;this.events=events;
 }
 @Transactional Page bootstrap(UUID owner,UUID device){
  tasks.lock(owner); touch(owner,device);
  var rows=jdbc.query("select entity_type,entity_id,revision,deleted,payload::text from sync_entity where owner_id=? order by entity_type,entity_id",(r,n)->new Change(0,r.getString(1),r.getObject(2,UUID.class),r.getLong(3),r.getBoolean(4),json.readTree(r.getString(5))),owner);
  return new Page(current(owner),rows,false);
 }
 @Transactional Page pull(UUID owner,UUID device,long cursor,int limit){if(cursor<0||limit<1||limit>1000)throw new IllegalArgumentException();touchExisting(owner,device);return page(owner,cursor,limit);}
 private Page page(UUID owner,long after,int limit){
  var rows=jdbc.query("select cursor,entity_type,entity_id,revision,deleted,payload::text from sync_change where owner_id=? and cursor>? order by cursor limit ?",(r,n)->new Change(r.getLong(1),r.getString(2),r.getObject(3,UUID.class),r.getLong(4),r.getBoolean(5),json.readTree(r.getString(6))),owner,after,limit+1);
  boolean more=rows.size()>limit; if(more)rows=new ArrayList<>(rows.subList(0,limit)); long cursor=rows.stream().mapToLong(Change::cursor).max().orElse(after); if(after==0&&cursor==0)cursor=current(owner); return new Page(cursor,rows,more);
 }
 @Transactional PushResult push(UUID owner,Push push){
  if(push==null||push.deviceId()==null||push.operations()==null||push.operations().isEmpty()||push.operations().size()>100)throw new IllegalArgumentException(); tasks.lock(owner); touchExisting(owner,push.deviceId());
  var out=new ArrayList<Result>();
  boolean invalidate=false;
  for(var op:push.operations()){
   validate(op); String encoded=json.writeValueAsString(op); var prior=jdbc.query("select request::text,response::text from sync_receipt where owner_id=? and device_id=? and operation_id=?",(r,n)->List.of(r.getString(1),r.getString(2)),owner,push.deviceId(),op.operationId()).stream().findFirst();
   if(prior.isPresent()){if(!json.readTree(prior.get().get(0)).equals(json.readTree(encoded)))throw new Conflict();out.add(json.readValue(prior.get().get(1),Result.class));continue;}
   Result saved=apply(owner,op);
   // Task and Calendar services publish their own invalidations.
   if (!op.entityType().equals("TASK") && !op.entityType().equals("CALENDAR_EVENT")
       && saved.revision() > op.baseRevision()) invalidate=true;
   Result result=new Result(op.operationId(),saved.entityType(),saved.entityId(),saved.revision(),saved.deleted(),saved.payload()); jdbc.update("insert into sync_receipt values(?,?,?,cast(? as jsonb),cast(? as jsonb))",owner,push.deviceId(),op.operationId(),encoded,json.writeValueAsString(result)); out.add(result);
  }
  if(invalidate)events.invalidate(owner);
  return new PushResult(current(owner),out);
 }
 private Result apply(UUID owner,Operation op){
  JsonNode p=op.payload();
  var revisions=jdbc.query("select revision from sync_entity where owner_id=? and entity_type=? and entity_id=?",(r,n)->r.getLong(1),owner,op.entityType(),op.entityId());
  if((revisions.isEmpty()?0:revisions.getFirst())!=op.baseRevision())throw new Conflict();
  if(op.action().equals("DELETE")&&op.baseRevision()==0)throw new Conflict();
  String notes=nullable(p,"notes"); if(notes!=null&&notes.length()>10000)throw new IllegalArgumentException();
  if(op.entityType().equals("HABIT_LOG")) return applyHabitLog(owner,op);
  if(op.entityType().equals("HABIT")) return applyHabit(owner,op);
  if(op.entityType().equals("NOTE")) return applyNote(owner,op);
  if(op.entityType().equals("PROJECT")) return applyProject(owner,op);
   if(op.entityType().equals("TASK")){
   Task t;if(op.action().equals("DELETE")){tasks.delete(owner,op.entityId(),op.baseRevision());return entity(owner,"TASK",op.entityId());}
   else if(op.baseRevision()==0)t=tasks.createIdempotent(owner,op.entityId(),text(p,"title"),nullable(p,"notes"),enumValue(p,"priority",Priority.class,Priority.NONE),date(p,"dueDate"),uuid(p,"workspaceId"),enumValue(p,"status",TaskStatus.class,TaskStatus.TODO),instant(p,"completedAt"),uuid(p,"statusId"));
   else t=tasks.update(owner,op.entityId(),op.baseRevision(),text(p,"title"),nullable(p,"notes"),enumValue(p,"priority",Priority.class,Priority.NONE),date(p,"dueDate"),instant(p,"completedAt"),uuid(p,"workspaceId"),enumValue(p,"status",TaskStatus.class,null),uuid(p,"statusId"));
   if(p.has("projectId"))tasks.assignProject(owner,t.id(),t.revision(),uuid(p,"projectId"));
   return entity(owner,"TASK",t.id());
  }
  if(op.entityType().equals("WORKSPACE")){
   if(op.action().equals("DELETE")) throw new IllegalArgumentException("workspace deletion is not supported");
   String name=text(p,"name").strip(); if(name.isEmpty()||name.length()>120)throw new IllegalArgumentException();
   if(op.baseRevision()==0)jdbc.update("insert into workspace(id,owner_id,name,created_at) values(?,?,?,now())",op.entityId(),owner,name);
   else jdbc.update("update workspace set name=? where owner_id=? and id=?",name,owner,op.entityId());
   return entity(owner,"WORKSPACE",op.entityId());
  }
  if(op.entityType().equals("SETTINGS")){
   if(op.action().equals("DELETE")||!op.entityId().equals(owner))throw new IllegalArgumentException();
   JsonNode settings=p.has("settings")?p.get("settings"):p; app.dayora.identity.adapter.in.web.SettingsController.validateSettings(settings); String value=json.writeValueAsString(settings); if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>16384)throw new IllegalArgumentException();
   jdbc.update("insert into account_settings(owner_id,revision,settings) values(?,?,cast(? as jsonb)) on conflict(owner_id) do update set revision=excluded.revision,settings=excluded.settings,updated_at=now()",owner,op.baseRevision()+1,value);
   return entity(owner,"SETTINGS",owner);
  }
  if(op.entityType().equals("CALENDAR_EVENT")){
   if(op.action().equals("DELETE"))calendar.delete(owner,op.entityId(),op.baseRevision());
   else if(op.baseRevision()==0)calendar.create(owner,op.entityId(),uuid(p,"taskId"),text(p,"title"),requiredInstant(p,"startsAt"),requiredInstant(p,"endsAt"),text(p,"timezone"),nullable(p,"category"),nullable(p,"color"),uuid(p,"workspaceId"),new CalendarEvent.Planning(enumValue(p,"kind",CalendarEvent.Kind.class,null),uuid(p,"projectId")));
   else calendar.update(owner,op.entityId(),op.baseRevision(),uuid(p,"taskId"),text(p,"title"),requiredInstant(p,"startsAt"),requiredInstant(p,"endsAt"),text(p,"timezone"),nullable(p,"category"),nullable(p,"color"),uuid(p,"workspaceId"),new CalendarEvent.Planning(enumValue(p,"kind",CalendarEvent.Kind.class,null),uuid(p,"projectId")));
   return entity(owner,"CALENDAR_EVENT",op.entityId());
  }
  throw new IllegalArgumentException("unsupported entity type");
 }
 private Result applyProject(UUID owner,Operation op){
  JsonNode payload=op.payload();
  UUID workspace=uuid(payload,"workspaceId");
  tasks.workspaces().require(owner,workspace);
  if(op.action().equals("DELETE")){
   int changed=jdbc.update("""
       update project set deleted_at=now(),revision=revision+1,updated_at=now()
       where owner_id=? and workspace_id=? and id=? and revision=? and deleted_at is null
       """,owner,workspace,op.entityId(),op.baseRevision());
   if(changed!=1)throw new Conflict();
   jdbc.update("""
       update task set project_id=null,revision=revision+1,updated_at=now()
       where owner_id=? and workspace_id=? and project_id=? and deleted_at is null
       """,owner,workspace,op.entityId());
  } else {
   String name=text(payload,"name").strip(),color=nullable(payload,"color");
   if(name.isEmpty()||name.length()>160||(color!=null&&!color.matches("#[0-9a-fA-F]{6}")))throw new IllegalArgumentException();
   boolean archived=payload.path("archived").asBoolean(false);
   if(op.baseRevision()==0){
    jdbc.update("insert into project(id,owner_id,workspace_id,name,color,archived) values(?,?,?,?,?,?)",
        op.entityId(),owner,workspace,name,color,archived);
   } else if(jdbc.update("""
       update project set name=?,color=?,archived=?,revision=revision+1,updated_at=now()
       where owner_id=? and workspace_id=? and id=? and revision=? and deleted_at is null
       """,name,color,archived,owner,workspace,op.entityId(),op.baseRevision())!=1){
    throw new Conflict();
   }
  }
  return entity(owner,"PROJECT",op.entityId());
 }
 private Result applyNote(UUID owner,Operation op){
  JsonNode payload=op.payload();
  UUID workspace=uuid(payload,"workspaceId");
  if(op.action().equals("DELETE")){
   if(jdbc.update("""
       update note set deleted_at=now(),revision=revision+1,updated_at=now()
       where owner_id=? and id=? and revision=? and deleted_at is null and workspace_id=coalesce(?,workspace_id)
       """,owner,op.entityId(),op.baseRevision(),workspace)!=1)throw new Conflict();
  } else {
   String title=text(payload,"title"), body=text(payload,"body");
   if(title.isBlank()||title.length()>240)throw new IllegalArgumentException("invalid note title");
   BodyFormat format=enumValue(payload,"bodyFormat",BodyFormat.class,null);
   if(op.baseRevision()==0){
    tasks.workspaces().require(owner,workspace);
    jdbc.update("""
        insert into note(id,owner_id,workspace_id,title,body,body_format) values(?,?,?,?,?,?)
        """,op.entityId(),owner,workspace,title,body,format==null ? BodyFormat.PLAIN_TEXT.name() : format.name());
   } else if(jdbc.update("""
       update note set title=?,body=?,body_format=coalesce(?,body_format),revision=revision+1,updated_at=now()
       where owner_id=? and id=? and revision=? and deleted_at is null and workspace_id=coalesce(?,workspace_id)
       """,title,body,format==null ? null : format.name(),owner,op.entityId(),op.baseRevision(),workspace)!=1){
    throw new Conflict();
   }
  }
  return entity(owner,"NOTE",op.entityId());
 }
 private Result applyHabit(UUID owner,Operation op){
  JsonNode payload=op.payload();
  UUID workspace=uuid(payload,"workspaceId");
  if(op.action().equals("DELETE")){
   int changed=jdbc.update("""
     update habit set deleted_at=now(),revision=revision+1,updated_at=now()
     where owner_id=? and id=? and revision=? and deleted_at is null
      and workspace_id=coalesce(?,workspace_id)
     """,owner,op.entityId(),op.baseRevision(),workspace);
   if(changed!=1)throw new Conflict();
  } else {
   tasks.workspaces().require(owner,workspace);
   String name=text(payload,"name"), color=nullable(payload,"color");
   String frequency=text(payload,"frequency"), weekdays=nullable(payload,"weekdays");
   boolean archived=payload.path("archived").asBoolean(false);
   HabitSchedule.validate(name,color,frequency,weekdays);
   if(op.baseRevision()==0){
    jdbc.update("""
      insert into habit(id,owner_id,workspace_id,name,color,frequency,weekdays,archived) values(?,?,?,?,?,?,?,?)
      """,op.entityId(),owner,workspace,name.strip(),color,frequency,weekdays,archived);
   } else if(jdbc.update("""
      update habit set name=?,color=?,frequency=?,weekdays=?,archived=?,revision=revision+1,updated_at=now()
      where owner_id=? and workspace_id=? and id=? and revision=? and deleted_at is null
      """,name.strip(),color,frequency,weekdays,archived,owner,workspace,op.entityId(),op.baseRevision())!=1){
    throw new Conflict();
   }
  }
  return entity(owner,"HABIT",op.entityId());
 }
 private Result applyHabitLog(UUID owner,Operation op){
  UUID habit=uuid(op.payload(),"habitId");
  LocalDate day;
  try {
   day=LocalDate.parse(text(op.payload(),"completedDate"));
  } catch(DateTimeException e){
   throw new IllegalArgumentException("invalid completion date",e);
  }
  UUID entityId=jdbc.query("""
    select habit_log_sync_id(id, ?)
    from habit where owner_id=? and id=? and deleted_at is null
    """, (r,n)->r.getObject(1,UUID.class),day,owner,habit)
    .stream().findFirst().orElseThrow(()->new IllegalArgumentException("habit unavailable"));
  if(!entityId.equals(op.entityId()))throw new IllegalArgumentException("invalid habit log ID");
  if(op.action().equals("DELETE")){
   jdbc.update("delete from habit_log where owner_id=? and habit_id=? and completed_date=?",owner,habit,day);
  } else {
   jdbc.update("insert into habit_log(habit_id,owner_id,completed_date) values(?,?,?) on conflict(habit_id,completed_date) do nothing",habit,owner,day);
  }
  return entity(owner,"HABIT_LOG",entityId);
 }
 private Result entity(UUID owner,String type,UUID id){return jdbc.queryForObject("select entity_type,entity_id,revision,deleted,payload::text from sync_entity where owner_id=? and entity_type=? and entity_id=?",(r,n)->new Result(null,r.getString(1),r.getObject(2,UUID.class),r.getLong(3),r.getBoolean(4),json.readTree(r.getString(5))),owner,type,id);}
 private void touch(UUID o,UUID d){jdbc.update("insert into sync_device values(?,?,now()) on conflict(owner_id,id) do update set last_seen_at=now()",o,d);}
 private void touchExisting(UUID o,UUID d){if(jdbc.update("update sync_device set last_seen_at=now() where owner_id=? and id=?",o,d)!=1)throw new IllegalArgumentException("unknown device");}
 private long current(UUID o){return jdbc.query("select coalesce(max(cursor),0) from sync_change where owner_id=?",r->{r.next();return r.getLong(1);},o);}
 private static void validate(Operation o){if(o==null||o.operationId()==null||o.entityId()==null||o.baseRevision()<0||!("UPSERT".equals(o.action())||"DELETE".equals(o.action()))||o.entityType()==null||o.payload()==null||"FOCUS_SESSION".equals(o.entityType()))throw new IllegalArgumentException();}
 private static String text(JsonNode p,String k){var n=p.get(k);if(n==null||!n.isTextual())throw new IllegalArgumentException();return n.asText();} private static String nullable(JsonNode p,String k){var n=p.get(k);return n==null||n.isNull()?null:n.asText();}
 private static UUID uuid(JsonNode p,String k){String s=nullable(p,k);return s==null?null:UUID.fromString(s);} private static Instant instant(JsonNode p,String k){String s=nullable(p,k);return s==null?null:Instant.parse(s);} private static Instant requiredInstant(JsonNode p,String k){var i=instant(p,k);if(i==null)throw new IllegalArgumentException();return i;} private static LocalDate date(JsonNode p,String k){String s=nullable(p,k);return s==null?null:LocalDate.parse(s);} private static <T extends Enum<T>> T enumValue(JsonNode p,String k,Class<T> c,T d){String s=nullable(p,k);return s==null?d:Enum.valueOf(c,s);}
}
