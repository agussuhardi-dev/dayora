package dev.agussuhardi.dayora

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnalyticsReportTest {
    @Test
    fun pieChartUsesCalendarPeriodsAndExcludesFutureDates() {
        val today = LocalDate.of(2026, 12, 4)
        assertEquals(AnalyticsDateRange(today, today), AnalyticsPiePeriod.DAY.range(today, today))
        assertEquals(AnalyticsDateRange(LocalDate.of(2026, 11, 30), today), AnalyticsPiePeriod.WEEK.range(today, today))
        assertEquals(AnalyticsDateRange(LocalDate.of(2026, 12, 1), today), AnalyticsPiePeriod.MONTH.range(today, today))

        val previous = AnalyticsPiePeriod.MONTH.shift(LocalDate.of(2024, 3, 1), -1)
        assertEquals(AnalyticsDateRange(LocalDate.of(2024, 2, 1), LocalDate.of(2024, 2, 29)),
            AnalyticsPiePeriod.MONTH.range(previous, today))
    }

    @Test
    fun chartGroupsLongRangesWithoutDroppingDailyTotals() {
        val start = LocalDate.of(2026, 9, 1)
        val days = (0L until 31).map { offset ->
            AnalyticsDay(start.plusDays(offset), AnalyticsTotals(focus = offset, manual = 15, tasks = 1, habitTime = 18))
        }
        val buckets = analyticsBuckets(days)
        assertTrue(buckets.size <= 14)
        assertEquals(start, buckets.first().from)
        assertEquals(start.plusDays(30), buckets.last().to)
        assertEquals(days.sumOf { it.totals.focus }, buckets.sumOf { it.totals.focus })
        assertEquals(465L, buckets.sumOf { it.totals.manual })
        assertEquals(31L, buckets.sumOf { it.totals.tasks })
        assertEquals(558L, buckets.sumOf { it.totals.habitTime })
    }

    @Test
    fun csvExportsExactSecondsAndNewestDayFirst() {
        val first = LocalDate.of(2026, 12, 3)
        val rows = listOf(
            AnalyticsDay(first, AnalyticsTotals(focus = 59)),
            AnalyticsDay(first.plusDays(1), AnalyticsTotals(3670, 90, 2, 3, 1800, 1)),
        )
        val lines = analyticsCsv(rows, "Asia/Makassar").lines()
        assertTrue(lines.first().contains("habit_seconds,habit_check_ins"))
        assertEquals("2026-12-04,Asia/Makassar,3670,90,2,3,1800,1", lines[1])
        assertEquals("2026-12-03,Asia/Makassar,59,0,0,0,0,0", lines[2])
        assertEquals("1h 1m 10s", analyticsDuration(3670))
        assertEquals("59s", analyticsDuration(59))
    }
}
