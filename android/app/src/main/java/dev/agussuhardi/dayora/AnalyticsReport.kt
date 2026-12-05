package dev.agussuhardi.dayora

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

internal data class AnalyticsTotals(
    val focus: Long = 0,
    val manual: Long = 0,
    val sessions: Long = 0,
    val tasks: Long = 0,
    val habitTime: Long = 0,
    val checkIns: Long = 0,
) {
    operator fun plus(other: AnalyticsTotals) = AnalyticsTotals(
        focus + other.focus, manual + other.manual, sessions + other.sessions,
        tasks + other.tasks, habitTime + other.habitTime, checkIns + other.checkIns,
    )
}

internal data class AnalyticsDay(val date: LocalDate, val totals: AnalyticsTotals)
internal data class AnalyticsBucket(val from: LocalDate, val to: LocalDate, val totals: AnalyticsTotals)

internal data class AnalyticsDateRange(val start: LocalDate, val end: LocalDate)

internal enum class AnalyticsPiePeriod(val label: String) {
    DAY("Day"), WEEK("Week"), MONTH("Month");

    fun range(anchor: LocalDate, today: LocalDate): AnalyticsDateRange {
        val date = minOf(anchor, today)
        val start = when (this) {
            DAY -> date
            WEEK -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            MONTH -> date.withDayOfMonth(1)
        }
        return AnalyticsDateRange(start, minOf(shift(start, 1).minusDays(1), today))
    }

    fun shift(start: LocalDate, step: Long): LocalDate = when (this) {
        DAY -> start.plusDays(step)
        WEEK -> start.plusWeeks(step)
        MONTH -> start.plusMonths(step)
    }
}

internal fun analyticsBuckets(days: List<AnalyticsDay>): List<AnalyticsBucket> {
    val size = ((days.size + 13) / 14).coerceAtLeast(1)
    return days.chunked(size).map { group ->
        AnalyticsBucket(group.first().date, group.last().date, group.fold(AnalyticsTotals()) { total, day -> total + day.totals })
    }
}

internal fun analyticsCsv(days: List<AnalyticsDay>, zone: String): String = buildString {
    append("date,timezone,focus_seconds,manual_seconds,completed_sessions,completed_tasks,habit_seconds,habit_check_ins\r\n")
    for (day in days.asReversed()) {
        val totals = day.totals
        append(listOf(day.date, zone, totals.focus, totals.manual, totals.sessions, totals.tasks,
            totals.habitTime, totals.checkIns).joinToString(","))
        append("\r\n")
    }
}

internal fun analyticsDuration(value: Long): String {
    val seconds = value.coerceAtLeast(0)
    val parts = buildList {
        if (seconds >= 3600) add("${seconds / 3600}h")
        if (seconds / 60 % 60 > 0) add("${seconds / 60 % 60}m")
        if (seconds % 60 > 0 || isEmpty()) add("${seconds % 60}s")
    }
    return parts.joinToString(" ")
}
