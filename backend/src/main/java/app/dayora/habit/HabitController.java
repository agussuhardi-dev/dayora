package app.dayora.habit;

import app.dayora.push.AccountEvents;
import app.dayora.sync.SyncConflict;
import java.security.Principal;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping({"/api/habits", "/api/workspaces/{workspaceId}/habits"}) @org.springframework.transaction.annotation.Transactional
public class HabitController {
 private final JdbcTemplate jdbc; private final AccountEvents events; private final HabitCheckIns checkIns;
 public HabitController(JdbcTemplate jdbc,AccountEvents events,HabitCheckIns checkIns){this.jdbc=jdbc;this.events=events;this.checkIns=checkIns;}
 public record Input(String name,String color,String frequency,String weekdays,Boolean archived,String emoji,Integer dailyTargetMinutes){
  public Input(String name,String color,String frequency,String weekdays,Boolean archived){
   this(name,color,frequency,weekdays,archived,null,null);
  }
 }
 record Habit(UUID id,String name,String color,String frequency,String weekdays,boolean archived,long revision,Instant createdAt,Instant updatedAt,String emoji,Integer dailyTargetMinutes,String presetKey){}
 record Log(UUID habitId,LocalDate date,Instant createdAt){} record Streak(int current){}
 private UUID owner(Principal p){return UUID.fromString(p.getName());} private void lock(UUID o){events.lock(o);} private void changed(UUID o){events.invalidate(o);}
 private Habit one(UUID o,UUID id){return jdbc.query("select id,name,color,frequency,weekdays,archived,revision,created_at,updated_at,emoji,daily_target_minutes,preset_key from habit where owner_id=? and id=? and deleted_at is null",(r,n)->new Habit(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getBoolean(6),r.getLong(7),r.getTimestamp(8).toInstant(),r.getTimestamp(9).toInstant(),r.getString(10),r.getObject(11,Integer.class),r.getString(12)),o,id).stream().findFirst().orElseThrow(()->new NoSuchElementException("habit unavailable"));}
 private void valid(Input input){
  if(input==null)throw new IllegalArgumentException("invalid habit");
  HabitSchedule.validate(input.name(),input.color(),input.frequency(),input.weekdays());
  if(input.emoji()!=null && (input.emoji().length()>16 || input.emoji().chars().anyMatch(Character::isISOControl)))throw new IllegalArgumentException("invalid habit icon");
  if(input.dailyTargetMinutes()!=null && (input.dailyTargetMinutes()<0 || input.dailyTargetMinutes()>1440))throw new IllegalArgumentException("invalid daily target");
 }
 private static Set<DayOfWeek> schedule(Habit h){if("DAILY".equals(h.frequency()))return EnumSet.allOf(DayOfWeek.class);return HabitSchedule.days(h.weekdays()).stream().map(DayOfWeek::of).collect(java.util.stream.Collectors.toSet());}
 @GetMapping List<Habit> list(@PathVariable(required=false) UUID workspaceId,Principal p){UUID o=owner(p);return jdbc.query("select id,name,color,frequency,weekdays,archived,revision,created_at,updated_at,emoji,daily_target_minutes,preset_key from habit where owner_id=? and deleted_at is null order by created_at,id",(r,n)->new Habit(r.getObject(1,UUID.class),r.getString(2),r.getString(3),r.getString(4),r.getString(5),r.getBoolean(6),r.getLong(7),r.getTimestamp(8).toInstant(),r.getTimestamp(9).toInstant(),r.getString(10),r.getObject(11,Integer.class),r.getString(12)),o);}
 @PostMapping @ResponseStatus(HttpStatus.CREATED) Habit create(@PathVariable(required=false) UUID workspaceId,@RequestBody Input i,Principal p){UUID o=owner(p);lock(o);valid(i);UUID id=UUID.randomUUID();jdbc.update("insert into habit(id,owner_id,name,color,frequency,weekdays,archived,emoji,daily_target_minutes) values(?,?,?,?,?,?,?,nullif(?,''),nullif(?,0))",id,o,i.name().strip(),i.color(),i.frequency(),i.weekdays(),Boolean.TRUE.equals(i.archived()),i.emoji(),i.dailyTargetMinutes());changed(o);return one(o,id);}
 @PutMapping("/{id}") Habit update(@PathVariable(required=false) UUID workspaceId,@PathVariable UUID id,@RequestParam long baseRevision,@RequestBody Input i,Principal p){valid(i);UUID o=owner(p);lock(o);Habit h=one(o,id);if(h.revision()!=baseRevision)throw new SyncConflict();if(jdbc.update("update habit set name=?,color=?,frequency=?,weekdays=?,archived=?,emoji=case when cast(? as varchar) is null then emoji else nullif(?,'') end,daily_target_minutes=case when cast(? as integer) is null then daily_target_minutes else nullif(?,0) end,revision=revision+1,updated_at=now() where owner_id=? and id=? and revision=?",i.name().strip(),i.color(),i.frequency(),i.weekdays(),Boolean.TRUE.equals(i.archived()),i.emoji(),i.emoji(),i.dailyTargetMinutes(),i.dailyTargetMinutes(),o,id,baseRevision)!=1)throw new SyncConflict();changed(o);return one(o,id);}
 @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void delete(@PathVariable(required=false) UUID workspaceId,@PathVariable UUID id,@RequestParam long baseRevision,Principal p){UUID o=owner(p);lock(o);Habit h=one(o,id);if(h.revision()!=baseRevision||jdbc.update("update habit set deleted_at=now(),revision=revision+1,updated_at=now() where owner_id=? and id=? and revision=?",o,id,baseRevision)!=1)throw new SyncConflict();changed(o);}
 @PostMapping("/{id}/logs/{date}") Log complete(@PathVariable(required=false) UUID workspaceId,@PathVariable UUID id,@PathVariable LocalDate date,Principal p){UUID o=owner(p);lock(o);one(o,id);checkIns.record(o,id,date);return jdbc.queryForObject("select habit_id,completed_date,created_at from habit_log where habit_id=? and completed_date=?",(r,n)->new Log(r.getObject(1,UUID.class),r.getDate(2).toLocalDate(),r.getTimestamp(3).toInstant()),id,date);}
 @DeleteMapping("/{id}/logs/{date}") @ResponseStatus(HttpStatus.NO_CONTENT) void uncomplete(@PathVariable(required=false) UUID workspaceId,@PathVariable UUID id,@PathVariable LocalDate date,Principal p){UUID o=owner(p);lock(o);one(o,id);jdbc.update("delete from habit_log where owner_id=? and habit_id=? and completed_date=?",o,id,date);changed(o);}
 @GetMapping("/{id}/logs") List<Log> logs(@PathVariable(required=false) UUID workspaceId,@PathVariable UUID id,@RequestParam LocalDate from,@RequestParam LocalDate to,Principal p){UUID o=owner(p);one(o,id);if(to.isBefore(from)||to.isAfter(from.plusYears(1)))throw new IllegalArgumentException("invalid log range");return jdbc.query("select habit_id,completed_date,created_at from habit_log where owner_id=? and habit_id=? and completed_date between ? and ? order by completed_date",(r,n)->new Log(r.getObject(1,UUID.class),r.getDate(2).toLocalDate(),r.getTimestamp(3).toInstant()),o,id,from,to);}
 record DailyProgress(UUID habitId, long trackedSeconds) {}
 @GetMapping("/daily-progress")
 List<DailyProgress> dailyProgress(@RequestParam LocalDate date, Principal principal) {
  UUID owner = owner(principal);
  ZoneId zone = ZoneId.of(jdbc.queryForObject("select timezone from app_user where id=?", String.class, owner));
  return jdbc.query("""
      select habit_id, sum(floor(extract(epoch from least(ended_at, bounds.end_at)-started_at))
        - floor(extract(epoch from greatest(started_at, bounds.start_at)-started_at))) seconds
      from habit_timer cross join (select cast(? as timestamptz) start_at, cast(? as timestamptz) end_at) bounds
      where owner_id=? and started_at<bounds.end_at and ended_at>bounds.start_at
        and ended_at-started_at > interval '3 minutes'
      group by habit_id
      """, (row,index) -> new DailyProgress(row.getObject(1,UUID.class),row.getLong(2)),
      date.atStartOfDay(zone).toOffsetDateTime(),date.plusDays(1).atStartOfDay(zone).toOffsetDateTime(),owner);
 }
 @GetMapping("/{id}/streak") Streak streak(@PathVariable(required=false) UUID workspaceId,@PathVariable UUID id,@RequestParam(required=false) LocalDate date,Principal p){UUID o=owner(p);Habit h=one(o,id);LocalDate end=date==null?LocalDate.now():date;Set<LocalDate> done=new HashSet<>(jdbc.query("select completed_date from habit_log where owner_id=? and habit_id=? and completed_date<=?",(r,n)->r.getDate(1).toLocalDate(),o,id,end));return new Streak(HabitStreak.current(end,done,schedule(h)));}
}
