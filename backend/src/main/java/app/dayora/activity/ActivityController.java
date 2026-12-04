package app.dayora.activity;

import static app.dayora.activity.ActivityTypes.*;

import jakarta.validation.Valid;
import java.security.Principal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/activity")
class ActivityController {
  private final ActivityRecords records;
  private final ActivityReports reports;
  private final ActivityRules rules;
  private final ActivityAppIcons icons;

  ActivityController(ActivityRecords records, ActivityReports reports, ActivityRules rules, ActivityAppIcons icons) {
    this.records = records;
    this.reports = reports;
    this.rules = rules;
    this.icons = icons;
  }

  @GetMapping("/devices")
  List<ActivityRecords.Device> devices(Principal principal) { return records.devices(owner(principal)); }

  @PutMapping("/devices/{id}")
  ActivityRecords.Device saveDevice(@PathVariable UUID id, @RequestBody @Valid ActivityRecords.DeviceInput input,
                                    Principal principal) {
    return records.saveDevice(owner(principal), id, input);
  }

  @PostMapping("/devices/{id}/events")
  ActivityRecords.Result ingest(@PathVariable UUID id, @RequestBody @Valid ActivityRecords.Batch batch, Principal principal) {
    return records.ingest(owner(principal), id, batch);
  }

  @GetMapping("/icons")
  ResponseEntity<List<ActivityAppIcons.Icon>> appIcons(@RequestParam List<String> targets, Principal principal) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(icons.list(owner(principal), targets));
  }

  @GetMapping("/devices/{id}/icons/missing")
  List<String> missingIcons(@PathVariable UUID id, @RequestParam(required=false) String after, Principal principal) {
    return icons.missing(owner(principal), id, after);
  }

  @PutMapping("/devices/{id}/icons")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void saveIcons(@PathVariable UUID id, @RequestBody @Valid ActivityAppIcons.Batch batch, Principal principal) {
    icons.save(owner(principal), id, batch);
  }

  @GetMapping("/timeline")
  ActivityReports.Timeline timeline(@RequestParam Instant from, @RequestParam Instant to,
      @RequestParam(required=false) UUID deviceId, @RequestParam(required=false) Category category,
      @RequestParam(required=false) String after, @RequestParam(defaultValue="50") int size, Principal principal) {
    return reports.timeline(owner(principal),deviceId,category,Range.report(from,to),after,size);
  }

  @GetMapping("/contexts")
  List<ActivityReports.TimerContext> contexts(@RequestParam Instant from, @RequestParam Instant to, Principal principal) {
    return reports.contexts(owner(principal),Range.report(from,to));
  }

  @GetMapping("/report")
  ActivityReports.Report report(@RequestParam LocalDate from, @RequestParam LocalDate to,
      @RequestParam(required=false) String timezone, @RequestParam(required=false) UUID deviceId,
      @RequestParam(required=false) Category category, Principal principal) {
    return reports.report(owner(principal),deviceId,category,from,to,timezone);
  }

  @DeleteMapping("/history")
  ActivityRecords.PurgeResult purge(@RequestParam(required=false) UUID deviceId,
      @RequestParam(required=false) Instant from, @RequestParam(required=false) Instant to, Principal principal) {
    if ((from == null) != (to == null)) throw new IllegalArgumentException("provide both dates or neither");
    Range range = from == null ? Range.of(Instant.parse("2000-01-01T00:00:00Z"),Instant.now()) : Range.of(from,to);
    return records.purge(owner(principal),deviceId,range);
  }

  @GetMapping("/exclusions")
  List<ActivityRecords.TargetInput> exclusions(Principal principal) { return records.exclusions(owner(principal)); }

  @PostMapping("/exclusions")
  ActivityRecords.TargetInput exclude(@RequestBody @Valid ActivityRecords.TargetInput input, Principal principal) {
    return records.exclude(owner(principal),input);
  }

  @DeleteMapping("/exclusions")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void include(@RequestParam TargetType targetType, @RequestParam String target, Principal principal) {
    records.include(owner(principal),new ActivityRecords.TargetInput(targetType,target));
  }

  @GetMapping("/rules")
  List<ActivityRules.Rule> rules(Principal principal) { return rules.list(owner(principal)); }

  @PostMapping("/rules")
  @ResponseStatus(HttpStatus.CREATED)
  ActivityRules.Rule createRule(@RequestBody @Valid ActivityRules.Input input, Principal principal) {
    return rules.create(owner(principal),input);
  }

  @PutMapping("/rules/{id}")
  ActivityRules.Rule updateRule(@PathVariable UUID id, @RequestParam long baseRevision,
      @RequestBody @Valid ActivityRules.Input input, Principal principal) {
    return rules.update(owner(principal),id,baseRevision,input);
  }

  @DeleteMapping("/rules/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void deleteRule(@PathVariable UUID id, @RequestParam long baseRevision, Principal principal) {
    rules.delete(owner(principal),id,baseRevision);
  }

  @GetMapping("/devices/{id}/policy")
  ResponseEntity<ActivityRules.Policy> policy(@PathVariable UUID id, Principal principal) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(rules.policy(owner(principal),id));
  }

  @PutMapping("/devices/{id}/daily-limits/{app}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void setDailyLimit(@PathVariable UUID id, @PathVariable String app, @RequestBody @Valid ActivityRules.DailyLimit limit,
                     Principal principal) {
    rules.setDailyLimit(owner(principal),id,app,limit);
  }

  @DeleteMapping("/devices/{id}/daily-limits/{app}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void removeDailyLimit(@PathVariable UUID id, @PathVariable String app, Principal principal) {
    rules.setDailyLimit(owner(principal),id,app,null);
  }

  private UUID owner(Principal principal) { return UUID.fromString(principal.getName()); }
}
