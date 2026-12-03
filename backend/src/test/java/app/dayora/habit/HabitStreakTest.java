package app.dayora.habit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class HabitStreakTest {
 @Test void skips_unscheduled_days() {
  LocalDate end=LocalDate.of(2026,1,5); // Monday
  assertEquals(2,HabitStreak.current(end,Set.of(end,end.minusDays(5)),Set.of(DayOfWeek.MONDAY,DayOfWeek.WEDNESDAY)));
 }
 @Test void stops_at_missing_scheduled_day() {
  LocalDate end=LocalDate.of(2026,1,5);
  assertEquals(0,HabitStreak.current(end,Set.of(end.minusDays(5)),Set.of(DayOfWeek.MONDAY,DayOfWeek.WEDNESDAY)));
 }
}
