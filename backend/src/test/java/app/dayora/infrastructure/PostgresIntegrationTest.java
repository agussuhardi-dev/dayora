package app.dayora.infrastructure;

import app.dayora.identity.application.AccountService;
import app.dayora.identity.domain.Account;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/** Requires the local Compose database. Test writes are rolled back. */
@SpringBootTest
@Transactional
@EnabledIfEnvironmentVariable(named = "DAYORA_POSTGRES_TEST", matches = "true")
class PostgresIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired AccountService accounts;

    @Test void migrationsAndAccountPersistenceWork() {
        assertTrue(jdbc.queryForObject("select count(*) from databasechangelog", Integer.class) >= 4);
        var user = accounts.create("test-" + UUID.randomUUID(), "integration-password", "Asia/Jakarta", Account.Role.USER);
        assertEquals(user.id(), accounts.byUsername(user.username()).id());
        assertNotEquals("integration-password", user.passwordHash());
    }

    @Test void activeDomainAndInfrastructureTablesArePresent() {
        for (String table : new String[]{"device", "sync_operation_receipt", "change_log", "sync_cursor_counter"})
            assertNull(jdbc.queryForObject("select to_regclass(?)", String.class, table));
        for (String table : new String[]{"app_user", "external_identity", "account_settings", "account_event_counter",
            "workspace", "project", "task", "task_status", "label", "task_label", "calendar_event", "note",
            "focus_session", "time_entry", "habit", "habit_log", "habit_goal", "habit_reminder", "sync_device", "sync_receipt", "sync_entity",
            "sync_change", "spring_session", "spring_session_attributes", "push_device_token",
            "wear_device", "wear_pairing_token", "wear_command"})
            assertNotNull(jdbc.queryForObject("select to_regclass(?)", String.class, table), table);
    }
}
