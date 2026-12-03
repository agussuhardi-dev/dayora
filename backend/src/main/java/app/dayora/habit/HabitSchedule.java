package app.dayora.habit;

import java.util.HashSet;
import java.util.Set;

public final class HabitSchedule {
  private HabitSchedule() {}

  public static void validate(String name, String color, String frequency, String weekdays) {
    if (name == null || name.isBlank() || name.length() > 200 || frequency == null
        || !Set.of("DAILY", "WEEKLY").contains(frequency)
        || (color != null && !color.matches("#[0-9A-Fa-f]{6}"))) {
      throw new IllegalArgumentException("invalid habit");
    }
    if ("DAILY".equals(frequency) ? weekdays != null : days(weekdays).isEmpty()) {
      throw new IllegalArgumentException("invalid weekdays");
    }
  }

  static Set<Integer> days(String weekdays) {
    if (weekdays == null) return Set.of();
    if (weekdays.length() > 32) throw new IllegalArgumentException("invalid weekdays");
    Set<Integer> days = new HashSet<>();
    for (String value : weekdays.split(",", -1)) {
      int day;
      try {
        day = Integer.parseInt(value);
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("invalid weekdays", e);
      }
      if (day < 1 || day > 7 || !days.add(day)) throw new IllegalArgumentException("invalid weekdays");
    }
    return days;
  }
}
