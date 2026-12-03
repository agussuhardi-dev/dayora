package app.dayora.note;

import java.util.*;

interface NoteRepository {
  Note save(Note note, long expectedRevision);
  Optional<Note> find(UUID owner, UUID id);
  List<Note> findAll(UUID owner, UUID workspace);
  List<Note> search(UUID owner, UUID workspace, String query);
}
