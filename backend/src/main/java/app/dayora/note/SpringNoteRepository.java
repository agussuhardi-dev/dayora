package app.dayora.note;

import jakarta.persistence.EntityManager;
import java.util.*;
import org.springframework.stereotype.Repository;

@Repository class SpringNoteRepository implements NoteRepository {
  private final EntityManager em;
  SpringNoteRepository(EntityManager em) { this.em=em; }
  public Optional<Note> find(UUID owner, UUID id) { return entity(owner,id).map(NoteJpaEntity::domain); }
  private Optional<NoteJpaEntity> entity(UUID owner, UUID id) { return em.createQuery("from NoteJpaEntity where ownerId=:owner and id=:id and deletedAt is null",NoteJpaEntity.class).setParameter("owner",owner).setParameter("id",id).getResultStream().findFirst(); }
  public List<Note> findAll(UUID owner, UUID workspace) { var q=em.createQuery("from NoteJpaEntity where ownerId=:owner and deletedAt is null and (:workspace is null or workspaceId=:workspace) order by updatedAt desc,id",NoteJpaEntity.class).setParameter("owner",owner).setParameter("workspace",workspace); return q.getResultList().stream().map(NoteJpaEntity::domain).toList(); }
  public List<Note> search(UUID owner, UUID workspace, String query) {
    String scope = workspace == null ? "" : " and workspace_id=:workspace";
    var search = em.createNativeQuery("""
        select * from note where owner_id=:owner and deleted_at is null
          and (to_tsvector('simple', title) || to_tsvector('simple', body)) @@ plainto_tsquery('simple', :query)
        """ + scope + " order by updated_at desc, id", NoteJpaEntity.class)
        .setParameter("owner", owner).setParameter("query", query).setMaxResults(100);
    if (workspace != null) search.setParameter("workspace", workspace);
    List<?> rows = search.getResultList();
    return rows.stream().map(NoteJpaEntity.class::cast).map(NoteJpaEntity::domain).toList();
  }
  public Note save(Note note,long expected) { NoteJpaEntity e; if(expected==0){e=new NoteJpaEntity(note);em.persist(e);} else {e=entity(note.ownerId(),note.id()).orElseThrow(NoteService.NotFound::new);if(e.revision!=expected)throw new NoteService.Stale();e.apply(note);} em.flush();return e.domain(); }
}
