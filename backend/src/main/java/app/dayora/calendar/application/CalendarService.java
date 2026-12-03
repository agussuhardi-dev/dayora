package app.dayora.calendar.application;

import app.dayora.calendar.domain.CalendarEvent;
import app.dayora.calendar.domain.CalendarEvent.Kind;
import app.dayora.calendar.domain.CalendarEvent.Planning;
import app.dayora.task.application.TaskService;
import java.time.*;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service @Transactional
public class CalendarService {
  private final CalendarRepository repository;
  private final TaskService tasks;
  private final app.dayora.push.AccountEvents events;
  public CalendarService(CalendarRepository repository, TaskService tasks, app.dayora.push.AccountEvents events) {
    this.repository = repository; this.tasks = tasks; this.events = events;
  }
  public CalendarEvent create(UUID owner, UUID task, String title, Instant starts, Instant ends, String timezone, String category, String color) {
    return create(owner, UUID.randomUUID(), task, title, starts, ends, timezone, category, color);
  }
  public CalendarEvent create(UUID owner, UUID id, UUID task, String title, Instant starts, Instant ends, String timezone, String category, String color) {
    return create(owner,id,task,title,starts,ends,timezone,category,color,null);
  }
  public CalendarEvent create(UUID owner, UUID id, UUID task, String title, Instant starts, Instant ends, String timezone, String category, String color, UUID workspace) {
    return create(owner,id,task,title,starts,ends,timezone,category,color,workspace,new Planning(Kind.EVENT,null));
  }
  public CalendarEvent create(UUID owner, UUID id, UUID task, String title, Instant starts, Instant ends, String timezone,
                              String category, String color, UUID workspace, Planning planning) {
    tasks.lock(owner);
    UUID scope=tasks.workspaces().resolve(owner,workspace);
    validateTask(owner,task,scope);
    validateProject(owner,scope,planning.projectId());
    Instant now=Instant.now();
    Kind kind=planning.kind()==null ? Kind.EVENT : planning.kind();
    return save(new CalendarEvent(id,owner,task,title,starts,ends,timezone,category,color,1,now,now,null,scope,kind,planning.projectId()),0);
  }
  @Transactional(readOnly=true)
  public CalendarEvent get(UUID owner, UUID id) {
    return repository.find(owner,id).orElseThrow(NotFound::new);
  }
  public List<CalendarEvent> list(UUID owner, Instant from, Instant to) {
    return list(owner,from,to,null);
  }
  @Transactional(readOnly=true)
  public List<CalendarEvent> list(UUID owner, Instant from, Instant to, UUID workspace) {
    if (from == null || to == null || !to.isAfter(from) || Duration.between(from,to).compareTo(Duration.ofDays(7)) > 0)
      throw new IllegalArgumentException("range must be positive and at most seven days");
    if(workspace!=null)tasks.workspaces().require(owner,workspace);
    return repository.findBetween(owner,from,to,workspace);
  }
  public CalendarEvent update(UUID owner, UUID id, long revision, UUID task, String title, Instant starts, Instant ends, String timezone, String category, String color) {
    return update(owner,id,revision,task,title,starts,ends,timezone,category,color,null);
  }
  public CalendarEvent update(UUID owner, UUID id, long revision, UUID task, String title, Instant starts, Instant ends,
                              String timezone, String category, String color, UUID workspace) {
    return update(owner,id,revision,task,title,starts,ends,timezone,category,color,workspace,new Planning(null,null));
  }
  public CalendarEvent update(UUID owner, UUID id, long revision, UUID task, String title, Instant starts, Instant ends, String timezone,
                              String category, String color, UUID workspace, Planning planning) {
    tasks.lock(owner);
    var old=get(owner,id);
    check(revision,old);
    if(workspace!=null&&!workspace.equals(old.workspaceId()))throw new IllegalArgumentException("cannot move event between workspaces");
    validateTask(owner,task,old.workspaceId());
    Kind kind=planning.kind()==null ? old.kind() : planning.kind();
    UUID project=planning.kind()==null && planning.projectId()==null ? old.projectId() : planning.projectId();
    if(!Objects.equals(project,old.projectId()))validateProject(owner,old.workspaceId(),project);
    return save(new CalendarEvent(id,owner,task,title,starts,ends,timezone,category,color,old.revision(),old.createdAt(),
        Instant.now(),null,old.workspaceId(),kind,project),revision);
  }
  public void delete(UUID owner, UUID id, long revision) {
    tasks.lock(owner);
    var old=get(owner,id);
    check(revision,old);
    var now=Instant.now();
    save(new CalendarEvent(id,owner,old.taskId(),old.title(),old.startsAt(),old.endsAt(),old.timezone(),old.category(),
        old.color(),old.revision(),old.createdAt(),now,now,old.workspaceId(),old.kind(),old.projectId()),revision);
  }
  private void validateTask(UUID owner, UUID task, UUID workspace) {
    if(task!=null && tasks.find(owner,task).filter(t->workspace.equals(t.workspaceId())).isEmpty())
      throw new IllegalArgumentException("task unavailable in workspace");
  }
  private void validateProject(UUID owner, UUID workspace, UUID project) {
    if(project!=null && !repository.hasProject(owner,workspace,project))
      throw new IllegalArgumentException("project unavailable in workspace");
  }
  private static void check(long revision,CalendarEvent event) { if (revision != event.revision()) throw new Stale(); }
  private CalendarEvent save(CalendarEvent event,long expected) {
    var saved = repository.save(event,expected);
    events.invalidate(event.ownerId());
    return saved;
  }
  public static class NotFound extends RuntimeException {}
  public static class Stale extends RuntimeException {}
}
