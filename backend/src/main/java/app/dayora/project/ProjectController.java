package app.dayora.project;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/workspaces/{workspaceId}/projects") @Transactional
public class ProjectController {
  private final JdbcTemplate db; private final app.dayora.push.AccountEvents events;
  ProjectController(JdbcTemplate db,app.dayora.push.AccountEvents events){this.db=db;this.events=events;}
  public record Project(UUID id,UUID workspaceId,String name,String color,boolean archived,long revision,Instant createdAt,Instant updatedAt,long totalTasks,long completedTasks) {}
  record Input(@NotBlank @Size(max=160) String name,@Pattern(regexp="#[0-9a-fA-F]{6}") String color,Boolean archived) {}
  private UUID owner(Principal p){return UUID.fromString(p.getName());}
  private List<Project> rows(UUID owner,UUID workspace){return db.query("select p.id,p.workspace_id,p.name,p.color,p.archived,p.revision,p.created_at,p.updated_at,count(t.id),count(t.id) filter (where t.status='DONE') from project p left join task t on t.project_id=p.id and t.deleted_at is null where p.owner_id=? and p.workspace_id=? and p.deleted_at is null group by p.id order by p.created_at,p.id",(r,n)->new Project(r.getObject(1,UUID.class),r.getObject(2,UUID.class),r.getString(3),r.getString(4),r.getBoolean(5),r.getLong(6),r.getTimestamp(7).toInstant(),r.getTimestamp(8).toInstant(),r.getLong(9),r.getLong(10)),owner,workspace);}
  @GetMapping public List<Project> list(@PathVariable UUID workspaceId,Principal p){return rows(owner(p),workspaceId);}
  @PostMapping public ResponseEntity<Project> create(@PathVariable UUID workspaceId,@Valid @RequestBody Input i,Principal p){UUID o=owner(p),id=UUID.randomUUID();events.lock(o);db.update("insert into project(id,owner_id,workspace_id,name,color,archived) values(?,?,?,?,?,?)",id,o,workspaceId,i.name().strip(),i.color(),Boolean.TRUE.equals(i.archived()));events.invalidate(o);return ResponseEntity.status(201).body(get(workspaceId,id,p));}
  @GetMapping("/{id}") public Project get(@PathVariable UUID workspaceId,@PathVariable UUID id,Principal p){return rows(owner(p),workspaceId).stream().filter(v->v.id().equals(id)).findFirst().orElseThrow(NoSuchElementException::new);}
  @PutMapping("/{id}") public Project update(@PathVariable UUID workspaceId,@PathVariable UUID id,@RequestParam long baseRevision,@Valid @RequestBody Input i,Principal p){UUID o=owner(p);events.lock(o);int changed=db.update("update project set name=?,color=?,archived=coalesce(?,archived),revision=revision+1,updated_at=now() where owner_id=? and workspace_id=? and id=? and deleted_at is null and revision=?",i.name().strip(),i.color(),i.archived(),o,workspaceId,id,baseRevision);if(changed==0)throw new app.dayora.task.application.TaskService.Stale();events.invalidate(o);return get(workspaceId,id,p);}
  @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) public void delete(@PathVariable UUID workspaceId,@PathVariable UUID id,@RequestParam long baseRevision,Principal p){UUID o=owner(p);events.lock(o);int changed=db.update("update project set deleted_at=now(),revision=revision+1,updated_at=now() where owner_id=? and workspace_id=? and id=? and deleted_at is null and revision=?",o,workspaceId,id,baseRevision);if(changed==0)throw new app.dayora.task.application.TaskService.Stale();db.update("update task set project_id=null,revision=revision+1,updated_at=now() where owner_id=? and project_id=? and deleted_at is null",o,id);events.invalidate(o);}
}
