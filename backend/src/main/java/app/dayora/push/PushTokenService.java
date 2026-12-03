package app.dayora.push;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PushTokenService {
  public enum Platform { ANDROID, WEB }
  record SessionTarget(String token, Platform platform) {}
  public record SessionRevoked(String publicSessionId, List<SessionTarget> targets) {
    public boolean hasTargets() { return !targets.isEmpty(); }
  }

  private final JdbcTemplate jdbc;
  private final AccountEvents locks;

  public PushTokenService(JdbcTemplate jdbc, AccountEvents locks) {
    this.jdbc = jdbc;
    this.locks = locks;
  }

  private String key(String token) {
    try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8))); }
    catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
  }

  @Transactional
  public void register(UUID owner, String sessionId, String token, Platform platform) {
    locks.lock(owner);
    int updated = jdbc.update("""
        insert into push_device_token(token_key,token,owner_id,platform,login_session_id)
        select ?,?,?,?,s.session_id from spring_session s where s.session_id=? and s.principal_name=?
        on conflict (token_key) do update set token=excluded.token,owner_id=excluded.owner_id,
          platform=excluded.platform,login_session_id=excluded.login_session_id
        """, key(token), token, owner, platform.name(), sessionId, owner.toString());
    if (updated != 1) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
  }

  public long count(UUID owner) {
    return jdbc.queryForObject("select count(*) from push_device_token where owner_id=?", Long.class, owner);
  }

  @Transactional
  public void unregister(UUID owner, String sessionId, String token) {
    jdbc.update("delete from push_device_token where token_key=? and owner_id=? and (login_session_id=? or login_session_id is null)",
        key(token), owner, sessionId);
  }

  public SessionRevoked revocation(UUID owner, String sessionId, String publicSessionId) {
    return new SessionRevoked(publicSessionId, jdbc.query(
        "select token,platform from push_device_token where owner_id=? and login_session_id=?",
        (row, index) -> new SessionTarget(row.getString(1), Platform.valueOf(row.getString(2))), owner, sessionId));
  }

}
