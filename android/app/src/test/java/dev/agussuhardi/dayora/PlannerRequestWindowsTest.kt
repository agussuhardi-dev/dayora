package dev.agussuhardi.dayora

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerRequestWindowsTest {
    @Test
    fun monthlyGridUsesSixAdjacentSevenDayRequests() {
        val start = Instant.parse("2026-11-29T16:00:00Z")
        val end = start.plus(Duration.ofDays(42))
        val expected = (0L until 6L).map { week ->
            start.plus(Duration.ofDays(7 * week)) to start.plus(Duration.ofDays(7 * (week + 1)))
        }

        assertEquals(expected, calendarRequestWindows(start, end))
    }

    @Test
    fun weekThatEndsDaylightSavingKeepsTheExtraHour() {
        val zone = ZoneId.of("America/New_York")
        val monday = LocalDate.of(2026, 10, 26)
        val start = monday.atStartOfDay(zone).toInstant()
        val end = monday.plusWeeks(1).atStartOfDay(zone).toInstant()
        val boundary = start.plus(Duration.ofDays(7))

        assertEquals(listOf(start to boundary, boundary to end), calendarRequestWindows(start, end))
        assertEquals(Duration.ofHours(1), Duration.between(boundary, end))
    }

    @Test
    fun dailyAgendaUsesOneRequest() {
        val start = Instant.parse("2026-12-03T16:00:00Z")
        val end = start.plus(Duration.ofDays(1))

        assertEquals(listOf(start to end), calendarRequestWindows(start, end))
    }

    @Test
    fun dailyAgendaIncludesOvernightEventsAndExcludesItemsTouchingOnlyTheBoundary() {
        val start = Instant.parse("2026-12-03T16:00:00Z")
        val end = start.plus(Duration.ofDays(1))
        assertTrue(plannerIntervalsOverlap(start.minusSeconds(600), start.plusSeconds(600), start, end))
        assertTrue(plannerIntervalsOverlap(end.minusSeconds(600), end.plusSeconds(600), start, end))
        assertFalse(plannerIntervalsOverlap(start.minusSeconds(600), start, start, end))
        assertFalse(plannerIntervalsOverlap(end, end.plusSeconds(600), start, end))
    }
}
