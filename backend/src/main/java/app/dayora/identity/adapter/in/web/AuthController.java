package app.dayora.identity.adapter.in.web;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {
    private final AccountService accounts;
    private final CookieSerializer sessionCookie;

    record RegisterRequest(@NotBlank @Size(max = 120) String username,
                           @NotBlank String password,
                           @Size(max = 64) String timezone) {}
    record RegisterResponse(UUID id, String username, String timezone) {}

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    RegisterResponse register(@Valid @RequestBody RegisterRequest request) {
        var account = accounts.create(request.username(), request.password(),
                request.timezone() == null ? "UTC" : request.timezone(), Account.Role.USER);
        return new RegisterResponse(account.id(), account.username(), account.timezone());
    }

    @GetMapping("/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("headerName", token.getHeaderName(), "token", token.getToken());
    }

    @GetMapping("/me")
    org.springframework.http.ResponseEntity<Map<String, String>> me(Authentication authentication, HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return org.springframework.http.ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(Map.of("id", authentication.getName(), "sessionKey", SignedInDevices.publicId(session.getId())));
    }

    @PostMapping("/activity")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void activity(HttpServletRequest request, HttpServletResponse response) {
        var session = request.getSession(false);
        if (session == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        LoginSessionConfiguration.active(session);
        sessionCookie.writeCookieValue(new CookieSerializer.CookieValue(request, response, session.getId()));
    }
}
