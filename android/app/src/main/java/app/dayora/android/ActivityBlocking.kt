package app.dayora.android

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

internal const val BLOCKED_DURING_FOCUS = "Blocked during Focus"
internal const val DAILY_USAGE_LIMIT_REACHED = "Daily usage limit reached"

private val protectedPackages = setOf("com.android.settings", "com.android.systemui",
    "com.android.permissioncontroller", "com.google.android.permissioncontroller", "android")

internal fun blockableApp(app: String, own: String, home: String?) =
    app.isNotBlank() && app != own && app != home && app !in protectedPackages

internal fun Context.homeAppPackage() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
    .resolveActivity(packageManager)?.packageName

internal fun dailyUsageStart(now: Instant, zone: ZoneId): Long =
    now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()

internal fun activityScheduleActive(start: LocalTime, end: LocalTime, weekdays: Set<Int>, now: ZonedDateTime): Boolean {
    val time = now.toLocalTime()
    val day = now.dayOfWeek.value
    if (start < end) return day in weekdays && time >= start && time < end
    if (start == end) return false
    return (time >= start && day in weekdays) ||
        (time < end && now.minusDays(1).dayOfWeek.value in weekdays)
}

internal class ActivityBlocking(private val context: Context, private val usage: ActivityUsage) {
    fun rulesFor(app: String): List<JSONObject> {
        if (!blockableApp(app, context.packageName, context.homeAppPackage())) return emptyList()
        return usage.rules().filter { rule ->
            rule.optBoolean("enabled") && rule.optString("targetType") == "APP" && rule.optString("target").equals(app,true)
        }
    }

    fun featureRulesFor(app: String): List<Pair<BlockableFeature, JSONObject>> {
        if (BlockableFeature.entries.none { it.app == app }) return emptyList()
        return usage.rules().mapNotNull { rule ->
            if (!rule.optBoolean("enabled") || rule.optString("targetType") != "FEATURE") return@mapNotNull null
            BlockableFeature.fromTarget(rule.field("target"))?.takeIf { it.app == app }?.let { it to rule }
        }
    }

    fun activeFeatureRules(app: String): List<BlockableFeature> {
        val now = Instant.now()
        return featureRulesFor(app).mapNotNull { (feature, rule) ->
            feature.takeIf { timeRuleReason(rule, now) != null }
        }.distinct()
    }

    private fun timeRuleReason(rule: JSONObject, now: Instant): String? = when (rule.field("mode")) {
        "FOCUS" -> BLOCKED_DURING_FOCUS.takeIf { activeFocus(context) }
        "BLOCK_NOW" -> "Screen Time block is active".takeIf {
            val until = rule.field("until")
            until.isBlank() || runCatching { now < Instant.parse(until) }.getOrDefault(false)
        }
        "SCHEDULE" -> "Blocked by your schedule".takeIf {
            val schedule = rule.optJSONObject("schedule") ?: return@takeIf false
            runCatching {
                val start = LocalTime.parse(schedule.getString("startsAt"))
                val end = LocalTime.parse(schedule.getString("endsAt"))
                val days = schedule.getJSONArray("weekdays")
                activityScheduleActive(start, end, (0 until days.length()).map(days::getInt).toSet(),
                    now.atZone(ZoneId.of(schedule.getString("timezone"))))
            }.getOrDefault(false)
        }
        else -> null
    }

    suspend fun reason(app: String, appStarted: Long): String? {
        val now = Instant.now()
        for (rule in rulesFor(app)) {
            timeRuleReason(rule, now)?.let { return it }
            when (rule.optString("mode")) {
                "DAILY_LIMIT","SESSION_LIMIT" -> {
                    val limit = rule.optLong("limitSeconds") * 1000
                    if (limit <= 0) continue
                    val daily = rule.optString("mode") == "DAILY_LIMIT"
                    val from = if(daily) {
                        val zone = runCatching { ZoneId.of(rule.field("limitTimezone").ifEmpty { "UTC" }) }.getOrDefault(ZoneId.of("UTC"))
                        dailyUsageStart(now, zone)
                    } else appStarted
                    if(now.toEpochMilli()-from < limit || usage.appMillis(app,from,now.toEpochMilli()) < limit)continue
                    return if(daily)DAILY_USAGE_LIMIT_REACHED else "Session usage limit reached"
                }
            }
        }
        return null
    }
}
