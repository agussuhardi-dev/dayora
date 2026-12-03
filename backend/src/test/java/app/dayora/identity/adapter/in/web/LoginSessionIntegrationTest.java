package app.dayora.identity.adapter.in.web;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.boot.test.context.SpringBootTest.WebEnvironment.RANDOM_PORT;

@SpringBootTest(webEnvironment = RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "DAYORA_POSTGRES_TEST", matches = "true")
class LoginSessionIntegrationTest {
    @Autowired AccountService accounts;
    @Autowired SessionRepository<? extends Session> sessions;
    @Autowired ObjectMapper json;
    @LocalServerPort int port;

    @Test void persistsLoginAndExpiresAnInactiveClientEvenWithPolling() throws Exception {
        var username = "session-" + UUID.randomUUID();
        accounts.create(username, "integration-password", "UTC", Account.Role.USER);
        var browser = new Client();
        var phone = new Client();
        assertPersistentCookie(browser.login(username));
        assertPersistentCookie(phone.login(username));
        assertNotEquals(browser.sessionId(), phone.sessionId());

        var original = sessions.findById(browser.sessionId());
        assertNotNull(original);
        assertEquals(Duration.ofHours(24), original.getMaxInactiveInterval());
        var earlier = Instant.now().minus(Duration.ofHours(23));
        setLastActivity(sessions, browser.sessionId(), earlier);

        assertEquals(200, browser.get("/api/focus/status").statusCode());
        assertEquals(earlier, lastActivity(browser.sessionId()));
        assertEquals(401, new Client().get("/api/auth/me").statusCode());
        assertEquals(403, browser.send("/api/auth/activity", "{}", "application/json", null).statusCode());
        var activity = browser.post("/api/auth/activity");
        assertPersistentCookie(activity);
        assertTrue(lastActivity(browser.sessionId()).isAfter(earlier));

        String csrf = browser.csrf();
        setLastActivity(sessions, browser.sessionId(), Instant.now().minus(Duration.ofHours(24)).minusSeconds(1));
        String expiredId = browser.sessionId();
        assertEquals(401, browser.send("/api/auth/activity", "{}", "application/json", csrf).statusCode());
        assertNull(sessions.findById(expiredId));
        assertEquals(200, phone.get("/api/auth/me").statusCode());

        String phoneId = phone.sessionId();
        assertEquals(204, phone.post("/api/auth/logout").statusCode());
        assertNull(sessions.findById(phoneId));
        assertEquals(401, phone.get("/api/auth/me").statusCode());
    }

    @Test void revokesIndividualAndOtherSessionsWithServerEnforcement() throws Exception {
        var username = "devices-" + UUID.randomUUID();
        var foreign = "devices-" + UUID.randomUUID();
        accounts.create(username, "integration-password", "UTC", Account.Role.USER);
        accounts.create(foreign, "integration-password", "UTC", Account.Role.USER);

        var browser = new Client();
        var android = new Client();
        var otherAccount = new Client();
        assertPersistentCookie(browser.login(username));
        assertPersistentCookie(android.login(username, "Pixel 9"));
        assertPersistentCookie(otherAccount.login(foreign));
        String androidSession = android.sessionId();
        assertEquals(204, browser.registerPush());
        assertEquals(204, android.registerPush());
        var listing = browser.get("/api/auth/sessions");
        var devices = json.readTree(listing.body());
        assertEquals(200, listing.statusCode());
        assertEquals("no-store", listing.headers().firstValue("Cache-Control").orElseThrow());
        assertEquals(2, devices.size());
        assertTrue(devices.get(0).get("current").asBoolean());
        assertEquals("Chrome · macOS", devices.get(0).get("name").asString());
        assertFalse(devices.get(1).get("current").asBoolean());
        assertEquals("Pixel 9 · Android", devices.get(1).get("name").asString());
        assertFalse(listing.body().contains(androidSession));
        assertFalse(listing.body().contains(browser.sessionId()));
        assertNotNull(Instant.parse(devices.get(1).get("signedInAt").asString()));
        assertNotNull(Instant.parse(devices.get(1).get("lastActivityAt").asString()));

        var current = devices.get(0).get("id").asString();
        var target = devices.get(1).get("id").asString();
        assertEquals(target, json.readTree(android.get("/api/auth/me").body()).get("sessionKey").asString());
        assertEquals(400, browser.delete("/api/auth/sessions/" + current).statusCode());
        assertEquals(404, otherAccount.delete("/api/auth/sessions/" + target).statusCode());
        assertEquals(204, browser.delete("/api/auth/sessions/" + target).statusCode());
        assertNull(sessions.findById(androidSession));
        assertEquals(401, android.get("/api/auth/me").statusCode());
        assertEquals(200, browser.get("/api/auth/me").statusCode());
        assertEquals(1, json.readTree(browser.get("/api/push/status").body()).get("tokenCount").asInt());

        assertPersistentCookie(android.login(username, "Pixel 9"));
        var tablet = new Client();
        assertPersistentCookie(tablet.login(username));
        var removed = browser.delete("/api/auth/sessions/others");
        assertEquals(200, removed.statusCode());
        assertEquals(2, json.readTree(removed.body()).get("count").asInt());
        assertEquals(401, android.get("/api/auth/me").statusCode());
        assertEquals(401, tablet.get("/api/auth/me").statusCode());
        assertEquals(200, browser.get("/api/auth/me").statusCode());
        assertEquals(200, otherAccount.get("/api/auth/me").statusCode());
    }

    private Instant lastActivity(String id) {
        return sessions.findById(id).getAttribute(LoginSessionConfiguration.LAST_ACTIVITY);
    }

    private static <S extends Session> void setLastActivity(SessionRepository<S> repository, String id, Instant lastActivity) {
        S session = repository.findById(id);
        session.setAttribute(LoginSessionConfiguration.LAST_ACTIVITY, lastActivity);
        repository.save(session);
    }

    private void assertPersistentCookie(HttpResponse<String> response) {
        assertEquals(204, response.statusCode());
        assertTrue(response.headers().allValues("Set-Cookie").stream()
            .anyMatch(cookie -> cookie.startsWith("SESSION=") && cookie.contains("Max-Age=86400")
                && cookie.contains("HttpOnly") && cookie.contains("SameSite=Lax")));
    }

    private class Client {
        private final CookieManager cookies = new CookieManager();
        private final HttpClient http = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> login(String username) throws Exception {
            return login(username, null);
        }

        HttpResponse<String> login(String username, String model) throws Exception {
            var request = request("/api/auth/login").header("Content-Type", "application/x-www-form-urlencoded")
                .header("X-XSRF-TOKEN", csrf());
            if (model != null) request.header("X-Dayora-Android-Model", model);
            return http.send(request.POST(HttpRequest.BodyPublishers.ofString("username=" + username + "&password=integration-password"))
                .build(), HttpResponse.BodyHandlers.ofString());
        }

        int registerPush() throws Exception {
            return http.send(request("/api/push/token").header("X-XSRF-TOKEN", csrf())
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString("{\"token\":\"" + UUID.randomUUID() + "\"}"))
                .build(), HttpResponse.BodyHandlers.ofString()).statusCode();
        }

        HttpResponse<String> delete(String path) throws Exception {
            return http.send(request(path).header("X-XSRF-TOKEN", csrf()).DELETE().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> post(String path) throws Exception {
            return send(path, "{}", "application/json", csrf());
        }

        HttpResponse<String> get(String path) throws Exception {
            return http.send(request(path).GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> send(String path, String body, String contentType, String csrf) throws Exception {
            var request = request(path).header("Content-Type", contentType).POST(HttpRequest.BodyPublishers.ofString(body));
            if (csrf != null) request.header("X-XSRF-TOKEN", csrf);
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        private HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10))
                .header("User-Agent", "Mozilla/5.0 (Macintosh) Chrome/131.0.0.0 Safari/537.36");
        }

        private String csrf() throws Exception {
            var body = get("/api/auth/csrf");
            assertEquals(200, body.statusCode());
            var token = Pattern.compile("\"token\"\\s*:\\s*\"([^\"]+)\"").matcher(body.body());
            assertTrue(token.find());
            return token.group(1);
        }

        String sessionId() {
            var value = cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("SESSION"))
                .map(HttpCookie::getValue).findFirst().orElseThrow();
            return new String(Base64.getDecoder().decode(value), StandardCharsets.UTF_8);
        }
    }
}
