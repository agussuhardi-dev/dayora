package app.dayora.identity.adapter.in.web;

import app.dayora.push.AccountEvents;
import app.dayora.push.PushTokenService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class SignedInDevices {
  private static final String DEVICE = "dayora.deviceLabel";
  private static final String SIGNED_IN_AT = "dayora.signedInAt";
  private static final String UNKNOWN = "Unknown device";

  record Device(String id, String name, Instant signedInAt, Instant lastActivityAt, boolean current) {}
  record Removed(int count) {}

  private final FindByIndexNameSessionRepository<? extends Session> sessions;
  private final JdbcTemplate jdbc;
  private final AccountEvents locks;
  private final PushTokenService push;
  private final ApplicationEventPublisher publisher;

  SignedInDevices(JdbcIndexedSessionRepository sessions, JdbcTemplate jdbc, AccountEvents locks,
                  PushTokenService push, ApplicationEventPublisher publisher) {
    this.sessions = sessions;
    this.jdbc = jdbc;
    this.locks = locks;
    this.push = push;
    this.publisher = publisher;
  }

  static void remember(HttpServletRequest request) {
    HttpSession session = request.getSession();
    session.setAttribute(SIGNED_IN_AT, Instant.now());
    session.setAttribute(DEVICE, label(request.getHeader("User-Agent"), request.getHeader("X-Dayora-Android-Model")));
  }

  static String label(String agent, String androidModel) {
    String model = androidModel == null ? "" : androidModel.replaceAll("[\\p{C}]"," ").strip();
    if (!model.isBlank()) return model.substring(0, model.offsetByCodePoints(0,Math.min(model.codePointCount(0,model.length()),72))).strip() + " · Android";
    if (agent == null) return UNKNOWN;
    String os = agent.contains("Android") ? "Android"
        : agent.contains("iPhone") || agent.contains("iPad") ? "iOS"
        : agent.contains("Windows") ? "Windows"
        : agent.contains("Macintosh") ? "macOS"
        : agent.contains("Linux") ? "Linux" : null;
    String browser = agent.contains("Edg") ? "Edge"
        : agent.contains("OPR/") ? "Opera"
        : agent.contains("Firefox/") || agent.contains("FxiOS/") ? "Firefox"
        : agent.contains("Chrome/") || agent.contains("CriOS/") ? "Chrome"
        : agent.contains("Safari/") ? "Safari" : null;
    if (browser == null) return os == null ? UNKNOWN : os;
    return os == null ? browser : browser + " · " + os;
  }

  List<Device> list(UUID owner, String currentId) {
    return active(owner).stream().map(session -> info(session, currentId))
        .sorted(Comparator.comparing(Device::current).reversed()
            .thenComparing(Device::lastActivityAt, Comparator.reverseOrder()).thenComparing(Device::id))
        .toList();
  }

  @Transactional
  public void revoke(UUID owner, String currentId, String id) {
    if (publicId(currentId).equals(id)) throw new IllegalArgumentException("sign out from the current session");
    locks.lock(owner);
    Session session = active(owner).stream().filter(item -> publicId(item.getId()).equals(id))
        .findFirst().orElseThrow(NoSuchElementException::new);
    if (!remove(owner, session.getId())) throw new NoSuchElementException();
  }

  @Transactional
  public Removed revokeOthers(UUID owner, String currentId) {
    locks.lock(owner);
    int removed = 0;
    for (Session session : active(owner)) {
      if (!currentId.equals(session.getId()) && remove(owner, session.getId())) removed++;
    }
    return new Removed(removed);
  }

  private boolean remove(UUID owner, String sessionId) {
    var notice = push.revocation(owner, sessionId, publicId(sessionId));
    int removed = jdbc.update("delete from spring_session where session_id=? and principal_name=?",
        sessionId, owner.toString());
    if (removed == 1 && notice.hasTargets()) publisher.publishEvent(notice);
    return removed == 1;
  }

  private List<? extends Session> active(UUID owner) {
    Instant now = Instant.now();
    return sessions.findByPrincipalName(owner.toString()).values().stream()
        .filter(session -> !session.isExpired()
            && now.isBefore(lastActivity(session).plusSeconds(LoginSessionConfiguration.IDLE_SECONDS)))
        .toList();
  }

  private Device info(Session session, String currentId) {
    String label = session.getAttribute(DEVICE);
    Instant signedInAt = session.getAttribute(SIGNED_IN_AT);
    return new Device(publicId(session.getId()), label == null ? UNKNOWN : label,
        signedInAt == null ? session.getCreationTime() : signedInAt, lastActivity(session), currentId.equals(session.getId()));
  }

  private Instant lastActivity(Session session) {
    Instant last = session.getAttribute(LoginSessionConfiguration.LAST_ACTIVITY);
    return last == null ? session.getCreationTime() : last;
  }

  static String publicId(String sessionId) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256")
          .digest(("dayora/session-management/" + sessionId).getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
    } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }
}
