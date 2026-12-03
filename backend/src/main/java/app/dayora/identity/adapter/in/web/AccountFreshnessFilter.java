package app.dayora.identity.adapter.in.web;

import app.dayora.identity.application.AccountService;
import jakarta.servlet.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;

@RequiredArgsConstructor
public class AccountFreshnessFilter extends OncePerRequestFilter {
    private final AccountService accounts;
    @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof AccountPrincipal principal) {
            var session = req.getSession(false);
            if (LoginSessionConfiguration.expired(session, Instant.now())) {
                clearSession(session);
                if ("GET".equals(req.getMethod()) && "/api/auth/csrf".equals(req.getServletPath())) chain.doFilter(req, res);
                else res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            try {
                var current = accounts.byId(UUID.fromString(principal.getUsername()));
                if (!current.enabled() || !AccountPrincipal.version(current.passwordHash()).equals(principal.credentialVersion())) {
                    reject(session, res);
                    return;
                }
            } catch (NoSuchElementException e) {
                reject(session, res);
                return;
            }
        }
        chain.doFilter(req,res);
    }

    private void reject(HttpSession session, HttpServletResponse response) throws IOException {
        clearSession(session);
        response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
    }

    private void clearSession(HttpSession session) {
        SecurityContextHolder.clearContext();
        if (session != null) session.invalidate();
    }
}
