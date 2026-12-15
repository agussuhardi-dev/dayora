package dev.agussuhardi.dayora

import org.json.JSONObject
import java.time.Instant

internal const val MODE_NORMAL = "NORMAL"
internal const val MODE_POMODORO = "POMODORO"
internal const val DEFAULT_FOCUS_MINUTES = 25
internal const val DEFAULT_SHORT_BREAK_MINUTES = 5
internal const val DEFAULT_LONG_BREAK_MINUTES = 15
internal const val NORMAL_MAX_DURATION_SECONDS = 86_400L

internal fun normalizeMode(value: String?): String =
    if (value == MODE_NORMAL) MODE_NORMAL else MODE_POMODORO

internal fun resolveEffectiveMode(
    activeMode: String?,
    selectedMode: String?,
    settingsMode: String?,
): String {
    if (activeMode == MODE_NORMAL || activeMode == MODE_POMODORO) return activeMode
    if (selectedMode == MODE_NORMAL || selectedMode == MODE_POMODORO) return selectedMode
    return normalizeMode(settingsMode?.ifEmpty { MODE_POMODORO })
}

internal fun resolveEffectiveDurationSeconds(
    mode: String,
    activeDurationSeconds: Long?,
    focusMinutes: Int,
): Long {
    if (activeDurationSeconds != null && activeDurationSeconds > 0L) return activeDurationSeconds
    return if (mode == MODE_POMODORO) {
        focusMinutes.coerceIn(1, 240) * 60L
    } else {
        NORMAL_MAX_DURATION_SECONDS
    }
}

internal fun effectiveMode(state: JSONObject, active: JSONObject? = null): String =
    resolveEffectiveMode(
        activeMode = active?.optString("mode"),
        selectedMode = state.optString("selectedMode"),
        settingsMode = state.optString("mode"),
    )

internal fun effectiveDurationSeconds(state: JSONObject, mode: String, active: JSONObject? = null): Long =
    resolveEffectiveDurationSeconds(
        mode = mode,
        activeDurationSeconds = active?.optLong("durationSeconds", 0L),
        focusMinutes = state.optInt("focusMinutes", DEFAULT_FOCUS_MINUTES),
    )

internal fun progress(elapsed: Long, duration: Long): Float =
    if (duration <= 0L) 0f else (elapsed.toFloat() / duration).coerceIn(0f, 1f)

internal fun timerDisplay(mode: String, elapsed: Long, duration: Long): Long =
    if (mode == MODE_NORMAL) elapsed.coerceAtLeast(0L) else (duration - elapsed).coerceAtLeast(0L)

internal fun formatWatchTimer(seconds: Long, countUp: Boolean): String {
    val safe = seconds.coerceAtLeast(0L)
    return if (countUp && safe >= 3600L) {
        val hours = safe / 3600L
        val minutes = (safe % 3600L) / 60L
        val secs = safe % 60L
        "$hours:${minutes.toString().padStart(2, '0')}:${secs.toString().padStart(2, '0')}"
    } else {
        val minutes = safe / 60L
        val secs = safe % 60L
        "$minutes:${secs.toString().padStart(2, '0')}"
    }
}

internal fun sessionElapsedSeconds(
    session: JSONObject,
    nowMillis: Long,
    serverOffsetMillis: Long = 0L,
): Long {
    val base = session.optLong("activeDurationSeconds").coerceAtLeast(0L)
    if (session.optString("state") != "RUNNING") return base
    val since = runCatching { Instant.parse(session.getString("runningSince")).toEpochMilli() }
        .getOrDefault(nowMillis)
    val delta = ((nowMillis + serverOffsetMillis - since).coerceAtLeast(0L)) / 1_000L
    val cap = session.optLong("durationSeconds", DEFAULT_FOCUS_MINUTES * 60L).coerceAtLeast(1L)
    return (base + delta).coerceIn(0L, cap)
}

internal fun formatPhaseLabel(phase: String, sessionState: String?): String = when {
    sessionState == "PAUSED" -> "Paused"
    phase == "SHORT_BREAK" -> "Short break"
    phase == "LONG_BREAK" -> "Long break"
    phase == "FOCUS" -> "Focus"
    else -> phase.replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
}
