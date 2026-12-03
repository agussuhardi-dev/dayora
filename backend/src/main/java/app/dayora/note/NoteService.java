package app.dayora.note;

import app.dayora.note.Note.BodyFormat;
import app.dayora.workspace.WorkspaceService;
import java.time.Instant;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service @Transactional
public class NoteService {
  private final NoteRepository repository;
  private final WorkspaceService workspaces;
  private final app.dayora.push.AccountEvents events;
  public NoteService(NoteRepository repository, WorkspaceService workspaces, app.dayora.push.AccountEvents events) { this.repository=repository; this.workspaces=workspaces; this.events=events; }

  public Note create(UUID owner, String title, String body, UUID workspace) {
    return create(owner,title,body,workspace,null);
  }
  public Note create(UUID owner, String title, String body, UUID workspace, BodyFormat format) {
    events.lock(owner);
    UUID scope=workspaces.resolve(owner,workspace); Instant now=Instant.now();
    Note saved=repository.save(new Note(UUID.randomUUID(),owner,scope,title,body,1,now,now,null,
        format == null ? BodyFormat.PLAIN_TEXT : format),0); events.invalidate(owner); return saved;
  }
  @Transactional(readOnly=true) public Note get(UUID owner, UUID id) { return repository.find(owner,id).orElseThrow(NotFound::new); }
  @Transactional(readOnly=true) public List<Note> list(UUID owner, UUID workspace) {
    if (workspace != null) workspaces.require(owner,workspace);
    return repository.findAll(owner,workspace);
  }
  @Transactional(readOnly=true)
  public List<Note> search(UUID owner, UUID workspace, String query) {
    if (query == null || query.isBlank()) return list(owner,workspace);
    if (query.length() > 240) throw new IllegalArgumentException("search query too long");
    if (workspace != null) workspaces.require(owner,workspace);
    return repository.search(owner,workspace,query.strip());
  }
  public Note update(UUID owner, UUID id, long revision, String title, String body) {
    return update(owner,id,revision,title,body,null);
  }
  public Note update(UUID owner, UUID id, long revision, String title, String body, BodyFormat format) {
    events.lock(owner); Note old=get(owner,id); check(revision,old);
    Note saved=repository.save(new Note(id,owner,old.workspaceId(),title,body,old.revision(),old.createdAt(),Instant.now(),null,format == null ? old.bodyFormat() : format),revision); events.invalidate(owner); return saved;
  }
  public void delete(UUID owner, UUID id, long revision) {
    events.lock(owner); Note old=get(owner,id); check(revision,old); Instant now=Instant.now();
    repository.save(new Note(id,owner,old.workspaceId(),old.title(),old.body(),old.revision(),old.createdAt(),now,now,old.bodyFormat()),revision); events.invalidate(owner);
  }
  private static void check(long revision, Note note) { if (revision != note.revision()) throw new Stale(); }
  public static class NotFound extends RuntimeException {}
  public static class Stale extends RuntimeException {}
}
