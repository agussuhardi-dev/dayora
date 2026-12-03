package app.dayora.infrastructure;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class LiquibaseChangelogTest {
  @Test
  void masterIncludesBaselineInDependencyOrder() throws Exception {
    var files = List.of("01-identity-workspace", "02-work-management", "03-focus-tracking-habits",
        "04-sync-devices", "05-domain-triggers");
    try (var input = resource("db/changelog/db.changelog-master.yaml")) {
      String master = new String(input.readAllBytes(), StandardCharsets.UTF_8);
      int last = -1;
      for (String file : files) {
        String path = "db/changelog/changes/baseline-" + file + ".sql";
        int next = master.indexOf(path);
        assertTrue(next > last, path);
        last = next;
        try (var migration = resource(path)) {
          assertNotNull(migration);
        }
      }
    }
  }

  private InputStream resource(String name) {
    return getClass().getClassLoader().getResourceAsStream(name);
  }
}
