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
    var active: UsageSignal? = null
    var screenOff = false
    var keyguard = false
    var changedAt = from
    fun close(at: Long) {
        val start = maxOf(from, changedAt)
        if (at <= start) return
        if (screenOff || keyguard) add(UsageSpan(start,at,"locked",true))
        else active?.let { add(UsageSpan(start,at,it.app)) }
    }
    for (signal in signals) {
        if (signal.at >= to) break
        when (signal.type) {
            UsageEvents.Event.ACTIVITY_RESUMED -> {
                if (signal.app.isBlank()) continue
                if (active?.app == signal.app && active.screen == signal.screen) continue
                close(signal.at); active = signal
            }
            UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                if (signal.app != active?.app || signal.screen != active.screen) continue
                close(signal.at); active = null
            }
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                if (screenOff) continue
                close(signal.at); screenOff = true
            }
            UsageEvents.Event.SCREEN_INTERACTIVE -> {
                if (!screenOff) continue
                close(signal.at); screenOff = false
            }
            UsageEvents.Event.KEYGUARD_SHOWN -> {
                if (keyguard) continue
                close(signal.at); keyguard = true
            }
            UsageEvents.Event.KEYGUARD_HIDDEN -> {
                if (!keyguard) continue
                close(signal.at); keyguard = false
            }
            UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> {
                close(signal.at); active = null; screenOff = false; keyguard = false
            }
            else -> continue
        }
        changedAt = signal.at
    }
    close(to)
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
