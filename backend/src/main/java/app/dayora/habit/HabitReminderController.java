package app.dayora.habit;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.security.Principal;
import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping({"/api/habits/{habitId}/reminder", "/api/workspaces/{workspaceId}/habits/{habitId}/reminder"})
class HabitReminderController {
  private final HabitReminders reminders;
  HabitReminderController(HabitReminders reminders) { this.reminders = reminders; }

  record Input(@NotNull LocalTime localTime) {}

  @GetMapping
  HabitReminders.Reminder get(@PathVariable(required=false) UUID workspaceId, @PathVariable UUID habitId, Principal principal) {
    return reminders.get(owner(principal),workspaceId,habitId);
  }

  @PutMapping
  HabitReminders.Reminder put(@PathVariable(required=false) UUID workspaceId, @PathVariable UUID habitId,
                              @Valid @RequestBody Input input, Principal principal) {
    return reminders.put(owner(principal),workspaceId,habitId,input.localTime(),Instant.now());
  }

  @DeleteMapping
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void delete(@PathVariable(required=false) UUID workspaceId, @PathVariable UUID habitId, Principal principal) {
    reminders.delete(owner(principal),workspaceId,habitId);
  }

  private static UUID owner(Principal principal) { return UUID.fromString(principal.getName()); }
}
