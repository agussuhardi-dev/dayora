package dev.agussuhardi.dayora

import android.content.SharedPreferences
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal data class FeatureQuota(val limitMillis: Long, val zone: ZoneId?) {
    companion object {
        fun fromRule(rule: JSONObject): FeatureQuota? {
            val limit = rule.optLong("limitSeconds").takeIf { it in 1..86_400 } ?: return null
            return when (rule.field("mode")) {
                "SESSION_LIMIT" -> FeatureQuota(limit * 1000, null)
                "DAILY_LIMIT" -> runCatching {
                    FeatureQuota(limit * 1000, ZoneId.of(rule.field("limitTimezone").ifBlank { "UTC" }))
                }.getOrNull()
                else -> null
            }
        }
    }
}

internal fun featureMillisToday(elapsed: Long, nowMillis: Long, zone: ZoneId): Long =
    minOf(elapsed, (nowMillis - dailyUsageStart(Instant.ofEpochMilli(nowMillis), zone)).coerceAtLeast(0))

/** One Android device records each detected viewer independently from its app's Usage Access totals. */
internal class FeatureUsageQuota(
    private val read: (String) -> String?,
    private val write: (Map<String, String>) -> Unit,
) {
    constructor(prefs: SharedPreferences) : this(
        { key -> prefs.getString(key, null) },
        { values ->
            val edit = prefs.edit()
            values.forEach(edit::putString)
            edit.apply()
        },
    )

    private data class Sample(val feature: BlockableFeature, val since: Long, val zones: Set<ZoneId>)
    private var owner = ""
    private var app = ""
    private var sample: Sample? = null
    private val session = mutableMapOf<BlockableFeature, Long>()
    private val pending = mutableMapOf<String, String>()
    private var lastWrite = 0L

    fun foreground(account: String, packageName: String, elapsed: Long, wall: Long) {
        if (account == owner && packageName == app) return
        record(elapsed, wall)
        flush(elapsed)
        owner = account
        app = packageName
        session.clear()
    }

    fun observe(feature: BlockableFeature?, quotas: List<FeatureQuota>, elapsed: Long, wall: Long): Long? {
        record(elapsed, wall)
        if (feature == null || quotas.isEmpty() || owner.isBlank()) {
            flush(elapsed)
            return null
        }
        val zones = quotas.mapNotNull { it.zone }.toSet()
        val remaining = quotas.minOf { quota ->
            val used = quota.zone?.let { daily(feature, it, wall) } ?: session.getOrDefault(feature, 0L)
            quota.limitMillis - used
        }
        if (remaining > 0) sample = Sample(feature, elapsed, zones) else flush(elapsed)
        return remaining
    }

    private fun record(elapsed: Long, wall: Long) {
        val previous = sample ?: return
        sample = null
        // A suspended process or missed screen-off event must not charge time without a fresh sample.
        val millis = (elapsed - previous.since).coerceIn(0, 5_500)
        if (millis == 0L || owner.isBlank()) return
        session[previous.feature] = session.getOrDefault(previous.feature, 0L) + millis
        if (previous.zones.isEmpty()) return
        for (zone in previous.zones) {
            val key = key(previous.feature, zone)
            val today = day(wall, zone)
            pending[key] = "$today:${daily(previous.feature, zone, wall) + featureMillisToday(millis, wall, zone)}"
        }
        if (elapsed - lastWrite >= 5_000) flush(elapsed)
    }

    private fun flush(elapsed: Long) {
        if (pending.isEmpty()) return
        write(pending)
        pending.clear()
        lastWrite = elapsed
    }

    private fun daily(feature: BlockableFeature, zone: ZoneId, wall: Long): Long {
        val key = key(feature, zone)
        val stored = (pending[key] ?: read(key)).orEmpty()
        return stored.substringAfter(':', "").toLongOrNull()?.takeIf { stored.substringBefore(':') == day(wall, zone) } ?: 0L
    }

    private fun day(wall: Long, zone: ZoneId) = Instant.ofEpochMilli(wall).atZone(zone).toLocalDate().toString()
    private fun key(feature: BlockableFeature, zone: ZoneId) =
        "${UUID.nameUUIDFromBytes(owner.toByteArray())}:${feature.target}:${zone.id}"
}
