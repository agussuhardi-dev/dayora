package app.dayora.identity.adapter.in.web;

import jakarta.servlet.http.HttpSession;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;
import org.springframework.session.web.http.DefaultCookieSerializer;

@Configuration
@EnableJdbcHttpSession(maxInactiveIntervalInSeconds = LoginSessionConfiguration.IDLE_SECONDS)
class LoginSessionConfiguration {
    static final int IDLE_SECONDS = 24 * 60 * 60;
    static final String LAST_ACTIVITY = "dayora.lastUserActivity";

    @Bean
    DefaultCookieSerializer sessionCookie(@Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        var cookie = new DefaultCookieSerializer();
        cookie.setCookieMaxAge(IDLE_SECONDS);
        cookie.setUseHttpOnlyCookie(true);
        cookie.setSameSite("Lax");
        if (secure) cookie.setUseSecureCookie(true);
        return cookie;
    }

    static void active(HttpSession session) {
        session.setAttribute(LAST_ACTIVITY, Instant.now());
    }

    static boolean expired(HttpSession session, Instant now) {
        if (session == null) return true;
        Instant lastActivity = session.getAttribute(LAST_ACTIVITY) instanceof Instant last
            ? last : Instant.ofEpochMilli(session.getCreationTime());
        return !now.isBefore(lastActivity.plusSeconds(IDLE_SECONDS));
    }
}
