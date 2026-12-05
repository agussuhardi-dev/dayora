package dev.agussuhardi.dayora

import org.junit.Assert.assertEquals
import org.junit.Test

class FocusSyncTest {
    @Test fun remoteClockOffsetAlignsTheCounterAndLocalBlockDeadline() {
        val offset = focusClockOffset(1_005_000, 1_000_000, 1_000_100)
        val deadline = localFocusDeadline(1_000_000, 30, 5, offset)
        assertEquals(1_020_050, deadline)
        assertEquals(1, focusTimer(30, 5, 1_000_000, deadline - 1 + offset).remaining)
        assertEquals(0, focusTimer(30, 5, 1_000_000, deadline + offset).remaining)
        assertEquals(25, focusTimer(30, 5, null, deadline + offset).remaining)
    }

    @Test fun countUpAndPomodoroUseTheSameFormatsAsWeb() {
        assertEquals("01:01:01", formatFocusCounter(3661, true))
        assertEquals("61:01", formatFocusCounter(3661, false))
    }
}
