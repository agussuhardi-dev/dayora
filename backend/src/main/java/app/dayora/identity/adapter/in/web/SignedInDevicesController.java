package app.dayora.identity.adapter.in.web;

import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.List;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth/sessions")
class SignedInDevicesController {
  private final SignedInDevices devices;

  SignedInDevicesController(SignedInDevices devices) { this.devices = devices; }

  @GetMapping
  ResponseEntity<List<SignedInDevices.Device>> list(Principal principal, HttpServletRequest request) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore())
        .body(devices.list(owner(principal), current(request)));
  }

  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void revoke(@PathVariable String id, Principal principal, HttpServletRequest request) {
    devices.revoke(owner(principal), current(request), id);
  }

  @DeleteMapping("/others")
  SignedInDevices.Removed revokeOthers(Principal principal, HttpServletRequest request) {
    return devices.revokeOthers(owner(principal), current(request));
  }

  private UUID owner(Principal principal) { return UUID.fromString(principal.getName()); }

  private String current(HttpServletRequest request) {
    var session = request.getSession(false);
    if (session == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    return session.getId();
  }
}
