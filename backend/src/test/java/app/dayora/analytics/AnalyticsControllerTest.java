package app.dayora.analytics;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import org.springframework.jdbc.core.RowMapper;
import java.security.Principal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class AnalyticsControllerTest {
  final UUID owner = UUID.randomUUID(), workspace = UUID.randomUUID();
  final Principal principal = () -> owner.toString();
  final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  final AnalyticsController controller = new AnalyticsController(jdbc);

  @Test void rejectsRangeAndTimezoneBeforeDatabase() {
    assertThrows(IllegalArgumentException.class, () -> controller.summary(LocalDate.of(2026,1,2), LocalDate.of(2026,1,1), "UTC", null, principal));
    assertThrows(IllegalArgumentException.class, () -> controller.summary(LocalDate.of(2026,1,1), LocalDate.of(2026,1,1), "No/Such_Zone", null, principal));
    verifyNoInteractions(jdbc);
  }

  @Test void rejectsForeignWorkspace() {
    when(jdbc.queryForObject(anyString(), eq(Boolean.class), eq(owner), eq(workspace))).thenReturn(false);
    assertThrows(IllegalArgumentException.class, () -> controller.summary(LocalDate.of(2026,1,1), LocalDate.of(2026,1,1), "UTC", workspace, principal));
  }

  @Test void bindsTimestampAndScopeOrder() {
    when(jdbc.queryForObject(contains("exists"), eq(Boolean.class), eq(owner), eq(workspace))).thenReturn(true);
    when(jdbc.queryForObject(contains("time_entry"), any(RowMapper.class), any(Object[].class))).thenReturn(new long[] {60, 1});
    when(jdbc.queryForObject(contains("task"), eq(Long.class), any(Object[].class))).thenReturn(2L);
    when(jdbc.queryForObject(contains("habit_log"), eq(Long.class), eq(owner), any(LocalDate.class), any(LocalDate.class))).thenReturn(3L);
    when(jdbc.queryForObject(contains("habit_timer"), any(RowMapper.class), any(Timestamp.class), any(Timestamp.class), eq(owner))).thenReturn(new long[] {45, 70});
    when(jdbc.queryForObject(contains("source='MANUAL'"), eq(Long.class), any(Object[].class))).thenReturn(120L);
    when(jdbc.queryForObject(contains("focus_session"), any(RowMapper.class), any(Object[].class))).thenReturn(new long[] {90, 30});
    var result = controller.summary(LocalDate.of(2026,1,1), LocalDate.of(2026,1,1), "UTC", workspace, principal);
    assertEquals(new AnalyticsController.Summary(60, 1, 2, 3, 120, 45, 70, 90, 30), result);
    verify(jdbc).queryForObject(contains("time_entry"), any(RowMapper.class), eq(new Object[] {owner, workspace, Timestamp.from(java.time.Instant.parse("2026-01-01T00:00:00Z")), Timestamp.from(java.time.Instant.parse("2026-01-02T00:00:00Z"))}));
  }
}
