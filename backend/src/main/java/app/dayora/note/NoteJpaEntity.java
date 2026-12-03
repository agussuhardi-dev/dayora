package app.dayora.note;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity @Table(name="note") class NoteJpaEntity {
  @Id UUID id; @Column(nullable=false) UUID ownerId; @Column(nullable=false) UUID workspaceId;
  @Column(nullable=false,length=240) String title; @Column(nullable=false,columnDefinition="text") String body;
  @Enumerated(EnumType.STRING) @Column(name="body_format",nullable=false,length=16) Note.BodyFormat bodyFormat;
  @Version @Column(nullable=false) long revision; @Column(nullable=false) Instant createdAt; @Column(nullable=false) Instant updatedAt; Instant deletedAt;
  protected NoteJpaEntity() {}
  NoteJpaEntity(Note n) { id=n.id();ownerId=n.ownerId();workspaceId=n.workspaceId();revision=n.revision();createdAt=n.createdAt();apply(n); }
  void apply(Note n) { title=n.title();body=n.body();bodyFormat=n.bodyFormat();updatedAt=n.updatedAt();deletedAt=n.deletedAt(); }
  Note domain() { return new Note(id,ownerId,workspaceId,title,body,revision,createdAt,updatedAt,deletedAt,bodyFormat); }
}
