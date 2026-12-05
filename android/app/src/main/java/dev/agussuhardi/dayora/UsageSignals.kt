package dev.agussuhardi.dayora

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import java.time.Duration
import java.time.Instant
import java.time.ZoneId

internal data class UsageSignal(val at: Long, val type: Int, val app: String = "", val screen: String = "")
internal data class UsageSpan(val start: Long, val end: Long, val target: String, val state: Boolean = false)

internal fun usageSpans(signals: List<UsageSignal>, from: Long, to: Long): List<UsageSpan> = buildList {
    val resumed = mutableSetOf<Pair<String, String>>()
    val open = mutableMapOf<String, Long>()
    var screenOff = false
    var keyguard = false
    fun update(at: Long, targets: Set<String>) {
        for (target in open.keys.toList()) {
            if (target in targets) continue
            val start = open.remove(target) ?: continue
            if (at > start) add(UsageSpan(start, at, target, target == "locked"))
        }
        for (target in targets) open.putIfAbsent(target, maxOf(at, from))
    }
    for (signal in signals) {
        if (signal.at >= to) break
        when (signal.type) {
            UsageEvents.Event.ACTIVITY_RESUMED -> if (signal.app.isNotBlank()) resumed.add(signal.app to signal.screen)
            UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                if (signal.screen.isBlank()) resumed.removeAll { (app, _) -> app == signal.app }
                else resumed.remove(signal.app to signal.screen)
            }
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> screenOff = true
            UsageEvents.Event.SCREEN_INTERACTIVE -> screenOff = false
            UsageEvents.Event.KEYGUARD_SHOWN -> keyguard = true
            UsageEvents.Event.KEYGUARD_HIDDEN -> keyguard = false
            UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> {
                resumed.clear(); screenOff = false; keyguard = false
            }
            else -> continue
        }
        val targets = if (screenOff || keyguard) setOf("locked") else resumed.mapTo(mutableSetOf()) { it.first }
        update(signal.at, targets)
    }
    update(to, emptySet())
}.sortedBy { it.start }

internal fun fillConfirmedForegroundGaps(
    observed: List<UsageSpan>, confirmed: List<UsageSpan>, from: Long, to: Long
): List<UsageSpan> {
    if (confirmed.isEmpty()) return observed
    val occupied = mutableListOf<LongRange>()
    for (span in observed.sortedBy { it.start }) {
        val range = span.start until span.end
        if (range.isEmpty()) continue
        val last = occupied.lastOrNull()
        if (last != null && range.first <= last.last + 1) {
            occupied[occupied.lastIndex] = last.first..maxOf(last.last, range.last)
        } else {
            occupied.add(range)
        }
    }
    val extra = mutableListOf<UsageSpan>()
    fun addConfirmed(span: UsageSpan) {
        val previous = extra.lastOrNull()
        if (previous != null && previous.target == span.target && previous.end == span.start) {
            extra[extra.lastIndex] = previous.copy(end=span.end)
        } else {
            extra.add(span)
        }
    }
    var index = 0
    var confirmedThrough = from
    for (span in confirmed.sortedBy { it.start }) {
        var cursor = maxOf(confirmedThrough, span.start)
        val end = minOf(to, span.end)
        if (cursor >= end) continue
        while (index < occupied.size && occupied[index].last < cursor) index++
        while (index < occupied.size && occupied[index].first < end) {
            val taken = occupied[index]
            if (cursor < taken.first) addConfirmed(span.copy(start=cursor,end=taken.first))
            cursor = maxOf(cursor, taken.last + 1)
            if (cursor >= end) break
            index++
        }
        if (cursor < end) addConfirmed(span.copy(start=cursor,end=end))
        confirmedThrough = end
    }
    return (observed + extra).sortedBy { it.start }
}

internal fun splitUsageSpan(span: UsageSpan, syncSince: Long): Sequence<UsageSpan> = sequence {
    val day = Duration.ofDays(1).toMillis()
    var start = span.start
    while (start < span.end) {
        val end = minOf(span.end, start + day, if (syncSince > start) syncSince else span.end)
        yield(span.copy(start = start, end = end))
        start = end
    }
}

internal data class SleepEstimate(val start: Instant, val end: Instant)

internal fun estimateSleep(signals: List<UsageSignal>, zone: ZoneId): List<SleepEstimate> {
    val estimates = mutableListOf<SleepEstimate>()
    var screenOffAt: Instant? = null
    for (signal in signals) {
        val at = Instant.ofEpochMilli(signal.at)
        when (signal.type) {
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> if (screenOffAt == null) screenOffAt = at
            UsageEvents.Event.DEVICE_STARTUP, UsageEvents.Event.DEVICE_SHUTDOWN -> screenOffAt = null
            UsageEvents.Event.SCREEN_INTERACTIVE -> {
                val start = screenOffAt ?: continue
                screenOffAt = null
                val duration = Duration.between(start, at)
                if (duration < Duration.ofHours(3) || duration > Duration.ofHours(12)) continue
                val wakeDate = at.atZone(zone).toLocalDate()
                val midnight = wakeDate.atStartOfDay(zone).toInstant()
                val morning = wakeDate.atTime(6, 0).atZone(zone).toInstant()
                val nighttime = Duration.between(maxOf(start, midnight), minOf(at, morning))
                if (nighttime >= Duration.ofHours(2)) estimates.add(SleepEstimate(start, at))
            }
        }
    }
    return estimates.groupBy { it.end.atZone(zone).toLocalDate() }.values
        .map { night -> night.maxBy { Duration.between(it.start, it.end) } }
        .sortedBy { it.end }
}

internal fun readUsageSignals(context: Context, from: Long, to: Long): List<UsageSignal>? {
    val manager = context.getSystemService(UsageStatsManager::class.java)
    val stream = manager.queryEvents(from, to) ?: return null
    return buildList {
        val event = UsageEvents.Event()
        while (stream.getNextEvent(event)) {
            add(UsageSignal(event.timeStamp, event.eventType, event.packageName.orEmpty(), event.className.orEmpty()))
        }
    }
}
