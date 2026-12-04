package app.dayora.habit;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HabitTemplateController {
  record Template(String code, String category, String name, String nameId, String emoji,
                  Integer dailyTargetMinutes, String frequency, String weekdays) {}

  private final JdbcTemplate jdbc;

  HabitTemplateController(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @GetMapping("/api/habits/templates")
  List<Template> list() {
    return jdbc.query("""
        select code, category, name, name_id, emoji, daily_target_minutes, weekdays
        from habit_template order by category, name, code
        """, (row, index) -> {
      var weekdays = row.getString("weekdays");
      return new Template(row.getString("code"), row.getString("category"), row.getString("name"),
          row.getString("name_id"), row.getString("emoji"), row.getObject("daily_target_minutes", Integer.class),
          weekdays == null ? "DAILY" : "WEEKLY", weekdays);
    });
  }
}
