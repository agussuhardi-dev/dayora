package app.dayora.android

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId

object UsageRules {
    private const val POLICY_TTL = 24 * 60 * 60 * 1000L
    private fun store(context: Context) = context.getSharedPreferences("dayora-activity-rules", Context.MODE_PRIVATE)

    fun install(context: Context, account: String, policy: Map<String, Any?>) {
        if (account.isBlank()) return
        store(context).edit().putString("account", account)
            .putLong("received", System.currentTimeMillis()).putString("policy", JSONObject(policy).toString()).apply()
    }

    fun clear(context: Context) { store(context).edit().clear().apply() }

    fun hasRule(context: Context, app: String): Boolean = rules(context, app).isNotEmpty()

    fun shouldBlock(context: Context, app: String, focused: Boolean, sessionMillis: Long): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val now = Instant.now()
        return rules(context, app).any { rule ->
            runCatching {
                when (rule.optString("mode")) {
                    "BLOCK_NOW" -> rule.isNull("until") || now.isBefore(Instant.parse(rule.getString("until")))
                    "FOCUS" -> focused
                    "SCHEDULE" -> scheduled(rule.getJSONObject("schedule"), now)
                    "SESSION_LIMIT" -> sessionMillis >= rule.getLong("limitSeconds") * 1000
                    "DAILY_LIMIT" -> {
                        val zone = ZoneId.of(rule.optString("limitTimezone", "UTC"))
                        val midnight = now.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
                        val duration = recordedAppMillis(context, app, midnight, now.toEpochMilli())
                        duration != null && duration >= rule.getLong("limitSeconds") * 1000
                    }
                    else -> false
                }
            }.getOrDefault(false)
        }
    }

    private fun rules(context: Context, app: String): List<JSONObject> = runCatching {
        val prefs = store(context)
        if (System.currentTimeMillis() - prefs.getLong("received", 0) !in 0 until POLICY_TTL) return emptyList()
        val policy = JSONObject(prefs.getString("policy", "{}").orEmpty())
        val entries = policy.optJSONArray("rules") ?: return emptyList()
        (0 until entries.length()).mapNotNull { entries.optJSONObject(it)?.optJSONObject("rule") }
            .filter { it.optBoolean("enabled") && it.optString("targetType") == "APP" && it.optString("target") == app }
    }.getOrDefault(emptyList())

    private fun scheduled(schedule: JSONObject, now: Instant): Boolean {
        val local = now.atZone(ZoneId.of(schedule.getString("timezone")))
        val start = LocalTime.parse(schedule.getString("startsAt"))
        val end = LocalTime.parse(schedule.getString("endsAt"))
        val clock = local.toLocalTime()
        val day = local.dayOfWeek.value
        val raw = schedule.getJSONArray("weekdays")
        val days = (0 until raw.length()).map { raw.getInt(it) }.toSet()
        return if (start < end) day in days && clock >= start && clock < end
        else (day in days && clock >= start) || (((day + 5) % 7 + 1) in days && clock < end)
    }
}
