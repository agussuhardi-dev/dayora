package app.dayora.note;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.security.Principal;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/notes") class NoteController {
  private final NoteService service;
  NoteController(NoteService service) { this.service=service; }
  record Input(@NotBlank @Size(max=240) String title, @NotNull String body, UUID workspaceId, Note.BodyFormat bodyFormat) {}
  private UUID owner(Principal p) { return UUID.fromString(p.getName()); }
  @PostMapping ResponseEntity<Note> create(@Valid @RequestBody Input i,Principal p){return ResponseEntity.status(201).body(service.create(owner(p),i.title(),i.body(),i.workspaceId(),i.bodyFormat()));}
  @GetMapping List<Note> list(@RequestParam(required=false) UUID workspaceId,@RequestParam(required=false) String q,Principal p){return service.search(owner(p),workspaceId,q);}
  @GetMapping("/{id}") Note get(@PathVariable UUID id,Principal p){return service.get(owner(p),id);}
  @PutMapping("/{id}") Note update(@PathVariable UUID id,@RequestParam long baseRevision,@Valid @RequestBody Input i,Principal p){return service.update(owner(p),id,baseRevision,i.title(),i.body(),i.bodyFormat());}
  @DeleteMapping("/{id}") @ResponseStatus(HttpStatus.NO_CONTENT) void delete(@PathVariable UUID id,@RequestParam long baseRevision,Principal p){service.delete(owner(p),id,baseRevision);}
  @ExceptionHandler(NoteService.NotFound.class) @ResponseStatus(HttpStatus.NOT_FOUND) void notFound() {}
  @ExceptionHandler(NoteService.Stale.class) @ResponseStatus(HttpStatus.CONFLICT) void conflict() {}
}
