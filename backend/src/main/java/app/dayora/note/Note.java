package app.dayora.note;

import java.time.Instant;
import java.util.UUID;

public record Note(UUID id, UUID ownerId, UUID workspaceId, String title, String body,
                   long revision, Instant createdAt, Instant updatedAt, Instant deletedAt, BodyFormat bodyFormat) {
  public enum BodyFormat { PLAIN_TEXT, MARKDOWN }

  public Note(UUID id, UUID ownerId, UUID workspaceId, String title, String body,
              long revision, Instant createdAt, Instant updatedAt, Instant deletedAt) {
    this(id,ownerId,workspaceId,title,body,revision,createdAt,updatedAt,deletedAt,BodyFormat.PLAIN_TEXT);
  }
  public Note {
    if (id == null || ownerId == null || workspaceId == null) throw new IllegalArgumentException("id, owner and workspace required");
    if (title == null || title.isBlank() || title.length() > 240) throw new IllegalArgumentException("title must be 1-240 characters");
    if (body == null || bodyFormat == null) throw new IllegalArgumentException("body required");
    if (revision < 1) throw new IllegalArgumentException("revision must be positive");
  }
}
