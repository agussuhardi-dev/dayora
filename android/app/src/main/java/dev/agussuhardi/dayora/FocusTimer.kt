package dev.agussuhardi.dayora

fun focusClockOffset(serverMs: Long, sentMs: Long, receivedMs: Long): Long {
    require(serverMs > 0 && receivedMs >= sentMs)
    return serverMs - (sentMs + (receivedMs - sentMs) / 2)
}

data class FocusTimer(val elapsed: Long, val remaining: Long, val progress: Float)

fun focusTimer(duration: Long, savedElapsed: Long, runningSinceMs: Long?, nowMs: Long): FocusTimer {
    val total = duration.coerceAtLeast(1)
    val elapsed = (savedElapsed.coerceAtLeast(0) + (runningSinceMs?.let { ((nowMs - it).coerceAtLeast(0) / 1000) } ?: 0)).coerceAtMost(total)
    return FocusTimer(elapsed, total - elapsed, elapsed.toFloat() / total)
}

fun formatFocusCounter(seconds: Long, countUp: Boolean): String {
    val minutes = if (countUp) seconds / 60 % 60 else seconds / 60
    val tail = "${minutes.toString().padStart(2,'0')}:${(seconds % 60).toString().padStart(2,'0')}"
    return if (countUp) "${(seconds / 3600).toString().padStart(2,'0')}:$tail" else tail
}

fun localFocusDeadline(runningSinceMs: Long, duration: Long, elapsed: Long, clockOffsetMs: Long): Long =
    runningSinceMs + (duration - elapsed).coerceAtLeast(0) * 1000 - clockOffsetMs
