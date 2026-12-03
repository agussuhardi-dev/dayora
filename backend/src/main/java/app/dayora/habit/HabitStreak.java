package app.dayora.habit;

import java.time.*;
import java.util.Set;

public final class HabitStreak {
 private HabitStreak() {}
 public static int current(LocalDate end, Set<LocalDate> logs, Set<DayOfWeek> scheduled) {
  int count=0; LocalDate date=end;
  while (true) {
   if (scheduled.contains(date.getDayOfWeek())) { if (!logs.contains(date)) return count; count++; }
   if (date.equals(LocalDate.MIN)) return count;
   date=date.minusDays(1);
  }
 }
}
