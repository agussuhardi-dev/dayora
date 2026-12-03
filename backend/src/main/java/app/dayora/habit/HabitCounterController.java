package app.dayora.habit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/habit-counter")
public class HabitCounterController {
  private final HabitCounter counter;

  public HabitCounterController(HabitCounter counter) { this.counter = counter; }

  record Start(@NotNull UUID habitId) {}

  @GetMapping
  ResponseEntity<HabitCounter.Status> status(Principal principal) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(counter.status(owner(principal)));
  }

  @PostMapping
  HabitCounter.Entry start(@Valid @RequestBody Start input, Principal principal) {
    return counter.start(owner(principal), input.habitId());
  }

  @PostMapping("/{id}/finish")
  HabitCounter.Entry finish(@PathVariable UUID id, Principal principal) {
    return counter.finish(owner(principal), id);
  }

  @PostMapping("/{id}/check-in")
  HabitCounter.Entry checkIn(@PathVariable UUID id, Principal principal) {
    return counter.checkIn(owner(principal), id);
  }

  private UUID owner(Principal principal) { return UUID.fromString(principal.getName()); }
}
