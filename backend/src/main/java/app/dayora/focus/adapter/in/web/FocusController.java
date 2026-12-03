package app.dayora.focus.adapter.in.web;

import app.dayora.focus.application.FocusService;
import app.dayora.focus.application.FocusHabitCheckIn;
import app.dayora.focus.domain.FocusSession;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/focus")
public class FocusController {
  private final FocusService service;
  private final FocusHabitCheckIn habits;
  public FocusController(FocusService service, FocusHabitCheckIn habits) {
    this.service = service;
    this.habits = habits;
  }
  record Input(@Positive Long durationSeconds, UUID workspaceId, UUID taskId, UUID habitId, FocusSession.Mode mode, Integer focusDurationMinutes, Integer shortBreakDurationMinutes, Integer longBreakDurationMinutes, Integer cyclesBeforeLongBreak) {}
  private UUID owner(Principal principal) { return UUID.fromString(principal.getName()); }

  @PostMapping @ResponseStatus(HttpStatus.CREATED)
  FocusSession start(@Valid @RequestBody Input input, Principal principal) {
    return service.start(owner(principal),input.workspaceId(),input.taskId(),input.habitId(),input.mode(),input.durationSeconds(),input.focusDurationMinutes(),input.shortBreakDurationMinutes(),input.longBreakDurationMinutes(),input.cyclesBeforeLongBreak());
  }
  @GetMapping("/current") ResponseEntity<FocusSession> current(Principal principal) {
    var session = service.current(owner(principal));
    return session.isPresent() ? ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(session.get())
        : ResponseEntity.noContent().cacheControl(org.springframework.http.CacheControl.noStore()).build();
  }
  @GetMapping("/status") ResponseEntity<FocusService.Status> status(Principal principal) {
    return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(service.status(owner(principal)));
  }
  @GetMapping("/time") ResponseEntity<java.util.Map<String, Long>> time() { return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(java.util.Map.of("epochMillis", System.currentTimeMillis())); }
  @GetMapping("/history") List<FocusSession> history(@RequestParam(required=false) UUID workspaceId, @RequestParam(required=false) java.time.Instant since, Principal principal) {
    if (since != null && (since.isBefore(java.time.Instant.now().minusSeconds(172800)) || since.isAfter(java.time.Instant.now()))) throw new IllegalArgumentException("Invalid history start");
    return since == null ? service.history(owner(principal),workspaceId) : service.historySince(owner(principal),workspaceId,since);
  }
  record HabitCheckInStatus(FocusHabitCheckIn.Candidate checkIn) {}

  @GetMapping("/habit-check-in")
  ResponseEntity<HabitCheckInStatus> habitCheckIn(@RequestParam UUID workspaceId, Principal principal) {
    var result = new HabitCheckInStatus(habits.latest(owner(principal), workspaceId));
    return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore()).body(result);
  }

  @PostMapping("/{id}/habit-check-in")
  FocusHabitCheckIn.Candidate checkInHabit(@PathVariable UUID id, Principal principal) {
    return habits.complete(owner(principal), id);
  }

  @GetMapping("/{id}") FocusSession get(@PathVariable UUID id, Principal principal) { return service.get(owner(principal),id); }
  @PostMapping("/{id}/next") @ResponseStatus(HttpStatus.CREATED)
  FocusSession next(@PathVariable UUID id, Principal p) { return service.next(owner(p),id); }
  @PostMapping("/{id}/pause") FocusSession pause(@PathVariable UUID id, Principal p) { return service.transition(owner(p),id,FocusSession.Action.PAUSE); }
  @PostMapping("/{id}/resume") FocusSession resume(@PathVariable UUID id, Principal p) { return service.transition(owner(p),id,FocusSession.Action.RESUME); }
  @PostMapping("/{id}/complete") FocusSession complete(@PathVariable UUID id, Principal p) { return service.transition(owner(p),id,FocusSession.Action.COMPLETE); }
  @PostMapping("/{id}/cancel") FocusSession cancel(@PathVariable UUID id, Principal p) { return service.transition(owner(p),id,FocusSession.Action.CANCEL); }
}
