package app.dayora.push;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class PushTokenServiceTest {
  @Test void registerHashesTokenAndUsesUpsertForTransfer() throws Exception {
    var jdbc=mock(JdbcTemplate.class);
    var locks=mock(AccountEvents.class);
    var service=new PushTokenService(jdbc,locks);
    var owner=UUID.randomUUID(); var token="fresh-device-token"; var session=UUID.randomUUID().toString();
    String hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    when(jdbc.update(contains("on conflict (token_key) do update"),eq(hash),eq(token),eq(owner),eq("WEB"),eq(session),eq(owner.toString()))).thenReturn(1);
    service.register(owner,session,token,PushTokenService.Platform.WEB);
    var order=inOrder(locks,jdbc);
    order.verify(locks).lock(owner);
    order.verify(jdbc).update(contains("on conflict (token_key) do update"),eq(hash),eq(token),eq(owner),eq("WEB"),eq(session),eq(owner.toString()));
    assertFalse(hash.contains(token));
  }
  @Test void unregisterScopesDeleteToAuthenticatedOwner() {
    var jdbc=mock(JdbcTemplate.class); var service=new PushTokenService(jdbc,mock(AccountEvents.class));
    var owner=UUID.randomUUID(); var session=UUID.randomUUID().toString();
    service.unregister(owner,session,"token");
    verify(jdbc).update(contains("token_key=? and owner_id=? and (login_session_id=?"),anyString(),eq(owner),eq(session));
  }
}
