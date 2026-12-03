package app.dayora.habit;

import app.dayora.push.AccountEvents;
import app.dayora.sync.SyncConflict;
import java.security.Principal;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/workspaces/{workspaceId}/habits") @org.springframework.transaction.annotation.Transactional
public class HabitController {
 private final JdbcTemplate jdbc; private final AccountEvents events;
 public HabitController(JdbcTemplate jdbc,AccountEvents events){this.jdbc=jdbc;this.events=events;}
 public record Input(String name,String color,String frequency,String weekdays,Boolean archived){}
 record Habit(UUID id,UUID workspaceId,String name,String color,String frequency,String weekdays,boolean archived,long revision,Instant createdAt,Instant updatedAt){}
 record Log(UUID habitId,LocalDate date,Instant createdAt){} record Streak(int current){}
 private UUID owner(Principal p){return UUID.fromString(p.getName());} private void lock(UUID o){events.lock(o);} private void changed(UUID o){events.invalidate(o);}
 private void scope(UUID o,UUID w){if(!Boolean.TRUE.equals(jdbc.queryForObject("select exists(select 1 from workspace where owner_id=? and id=?)",Boolean.class,o,w)))throw new IllegalArgumentException("workspace unavailable");}
 private Habit one(UUID o,UUID w,UUID id){return jdbc.query("select id,workspace_id,name,color,frequency,weekdays,archived,revision,created_at,updated_at from habit where owner_id=? and workspace_id=? and id=? and deleted_at is null",(r,n)->new Habit(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getBoolean(7),r.getLong(8),r.getTimestamp(9).toInstant(),r.getTimestamp(10).toInstant()),o,w,id).stream().findFirst().orElseThrow(()->new NoSuchElementException("habit unavailable"));}
 private void valid(Input input){
  if(input==null)throw new IllegalArgumentException("invalid habit");
  HabitSchedule.validate(input.name(),input.color(),input.frequency(),input.weekdays());
 }
 private static Set<DayOfWeek> schedule(Habit h){if("DAILY".equals(h.frequency()))return EnumSet.allOf(DayOfWeek.class);return HabitSchedule.days(h.weekdays()).stream().map(DayOfWeek::of).collect(java.util.stream.Collectors.toSet());}
 @GetMapping List<Habit> list(@PathVariable UUID workspaceId,Principal p){UUID o=owner(p);scope(o,workspaceId);return jdbc.query("select id,workspace_id,name,color,frequency,weekdays,archived,revision,created_at,updated_at from habit where owner_id=? and workspace_id=? and deleted_at is null order by created_at,id",(r,n)->new Habit(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),r.getString(5),r.getString(6),r.getBoolean(7),r.getLong(8),r.getTimestamp(9).toInstant(),r.getTimestamp(10).toInstant()),o,workspaceId);}
 @PostMapping @ResponseStatus(HttpStatus.CREATED) Habit create(@PathVariable UUID workspaceId,@RequestBody Input i,Principal p){UUID o=owner(p);lock(o);scope(o,workspaceId);valid(i);UUID id=UUID.randomUUID();jdbc.update("insert into habit(id,owner_id,workspace_id,name,color,frequency,weekdays,archived) values(?,?,?,?,?,?,?,?)",id,o,workspaceId,i.name().strip(),i.color(),i.frequency(),i.weekdays(),Boolean.TRUE.equals(i.archived()));changed(o);return one(o,workspaceId,id);}
 @PutMapping("/{id}") Habit update(@PathVariable UUID workspaceId,@PathVariable UUID id,@RequestParam long baseRevision,@RequestBody Input i,Principal p){valid(i);UUID o=owner(p);lock(o);Habit h=one(o,workspaceId,id);if(h.revision()!=baseRevision)throw new SyncConflict();if(jdbc.update("update habit set name=?,color=?,frequency=?,weekdays=?,archived=?,revision=revision+1,updated_at=now() where owner_id=? and workspace_id=? and id=? and revision=?",i.name().strip(),i.color(),i.frequency(),i.weekdays(),Boolean.TRUE.equals(i.archived()),o,workspaceId,id,baseRevision)!=1)throw new SyncConflict();changed(o);return one(o,workspaceId,id);}
 @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void delete(@PathVariable UUID workspaceId,@PathVariable UUID id,@RequestParam long baseRevision,Principal p){UUID o=owner(p);lock(o);Habit h=one(o,workspaceId,id);if(h.revision()!=baseRevision||jdbc.update("update habit set deleted_at=now(),revision=revision+1,updated_at=now() where owner_id=? and workspace_id=? and id=? and revision=?",o,workspaceId,id,baseRevision)!=1)throw new SyncConflict();changed(o);}
 @PostMapping("/{id}/logs/{date}") Log complete(@PathVariable UUID workspaceId,@PathVariable UUID id,@PathVariable LocalDate date,Principal p){UUID o=owner(p);lock(o);one(o,workspaceId,id);jdbc.update("insert into habit_log(habit_id,owner_id,completed_date) values(?,?,?) on conflict(habit_id,completed_date) do nothing",id,o,date);changed(o);return jdbc.queryForObject("select habit_id,completed_date,created_at from habit_log where habit_id=? and completed_date=?",(r,n)->new Log(r.getObject(1,UUID.class),r.getDate(2).toLocalDate(),r.getTimestamp(3).toInstant()),id,date);}
 @DeleteMapping("/{id}/logs/{date}") @ResponseStatus(HttpStatus.NO_CONTENT) void uncomplete(@PathVariable UUID workspaceId,@PathVariable UUID id,@PathVariable LocalDate date,Principal p){UUID o=owner(p);lock(o);one(o,workspaceId,id);jdbc.update("delete from habit_log where owner_id=? and habit_id=? and completed_date=?",o,id,date);changed(o);}
 @GetMapping("/{id}/logs") List<Log> logs(@PathVariable UUID workspaceId,@PathVariable UUID id,@RequestParam LocalDate from,@RequestParam LocalDate to,Principal p){UUID o=owner(p);one(o,workspaceId,id);if(to.isBefore(from)||to.isAfter(from.plusYears(1)))throw new IllegalArgumentException("invalid log range");return jdbc.query("select habit_id,completed_date,created_at from habit_log where owner_id=? and habit_id=? and completed_date between ? and ? order by completed_date",(r,n)->new Log(r.getObject(1,UUID.class),r.getDate(2).toLocalDate(),r.getTimestamp(3).toInstant()),o,id,from,to);}
 @GetMapping("/{id}/streak") Streak streak(@PathVariable UUID workspaceId,@PathVariable UUID id,@RequestParam(required=false) LocalDate date,Principal p){UUID o=owner(p);Habit h=one(o,workspaceId,id);LocalDate end=date==null?LocalDate.now():date;Set<LocalDate> done=new HashSet<>(jdbc.query("select completed_date from habit_log where owner_id=? and habit_id=? and completed_date<=?",(r,n)->r.getDate(1).toLocalDate(),o,id,end));return new Streak(HabitStreak.current(end,done,schedule(h)));}
}
