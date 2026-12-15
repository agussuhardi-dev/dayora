package dev.agussuhardi.dayora

import org.junit.Assert.assertEquals
import org.junit.Test

class TimerMathTest {
    @Test
    fun progressIsClampedBetweenZeroAndOne() {
        assertEquals(0f, progress(0L, 1_500L), 0.0001f)
        assertEquals(0.5f, progress(750L, 1_500L), 0.0001f)
        assertEquals(1f, progress(1_500L, 1_500L), 0.0001f)
        assertEquals(1f, progress(2_000L, 1_500L), 0.0001f)
        assertEquals(0f, progress(100L, 0L), 0.0001f)
        assertEquals(0f, progress(100L, -10L), 0.0001f)
    }

    @Test
    fun timerDisplayHandlesPomodoroAndCountUp() {
        assertEquals(180L, timerDisplay(MODE_POMODORO, 0L, 180L))
        assertEquals(40L, timerDisplay(MODE_POMODORO, 20L, 60L))
        assertEquals(0L, timerDisplay(MODE_POMODORO, 90L, 60L))
        assertEquals(0L, timerDisplay(MODE_NORMAL, 0L, 86_400L))
        assertEquals(125L, timerDisplay(MODE_NORMAL, 125L, 86_400L))
    }

    @Test
    fun formatWatchTimerFormatsMinutesAndHours() {
        assertEquals("25:00", formatWatchTimer(1_500L, countUp = false))
        assertEquals("0:05", formatWatchTimer(5L, countUp = false))
        assertEquals("61:01", formatWatchTimer(3_661L, countUp = false))
        assertEquals("1:01:01", formatWatchTimer(3_661L, countUp = true))
        assertEquals("0:00", formatWatchTimer(-5L, countUp = true))
    }

    @Test
    fun effectiveModeAndDurationPrioritizeActiveThenSelectedThenSettings() {
        assertEquals(MODE_NORMAL, resolveEffectiveMode(MODE_NORMAL, MODE_POMODORO, MODE_POMODORO))
        assertEquals(MODE_NORMAL, resolveEffectiveMode(null, MODE_NORMAL, MODE_POMODORO))
        assertEquals(MODE_NORMAL, resolveEffectiveMode(null, "", MODE_NORMAL))
        assertEquals(MODE_POMODORO, resolveEffectiveMode(null, "", ""))

        assertEquals(300L, resolveEffectiveDurationSeconds(MODE_POMODORO, 300L, 25))
        assertEquals(1_500L, resolveEffectiveDurationSeconds(MODE_POMODORO, null, 25))
        assertEquals(60L, resolveEffectiveDurationSeconds(MODE_POMODORO, 0L, 0))
        assertEquals(NORMAL_MAX_DURATION_SECONDS, resolveEffectiveDurationSeconds(MODE_NORMAL, null, 25))
    }

    @Test
    fun phaseLabelsAreHumanReadable() {
        assertEquals("Paused", formatPhaseLabel("FOCUS", "PAUSED"))
        assertEquals("Focus", formatPhaseLabel("FOCUS", "RUNNING"))
        assertEquals("Short break", formatPhaseLabel("SHORT_BREAK", "RUNNING"))
        assertEquals("Long break", formatPhaseLabel("LONG_BREAK", "RUNNING"))
    }
}
