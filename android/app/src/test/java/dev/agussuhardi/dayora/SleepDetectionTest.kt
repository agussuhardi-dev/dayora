package dev.agussuhardi.dayora

import android.app.usage.UsageEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class SleepDetectionTest {
    private val zone = ZoneId.of("Asia/Makassar")

    private fun signal(instant: String, type: Int) = UsageSignal(Instant.parse(instant).toEpochMilli(), type)

    @Test fun completedOvernightInactivityIsEstimated() {
        val off = signal("2026-12-03T14:30:00Z", UsageEvents.Event.SCREEN_NON_INTERACTIVE)
        val on = signal("2026-12-03T22:30:00Z", UsageEvents.Event.SCREEN_INTERACTIVE)
        val estimate = SleepEstimate(Instant.ofEpochMilli(off.at), Instant.ofEpochMilli(on.at))

        assertTrue(estimateSleep(listOf(off), zone).isEmpty())
        assertEquals(listOf(estimate), estimateSleep(listOf(off, on), zone))
    }

    @Test fun daytimeInactivityAndRebootsAreIgnored() {
        val daytime = listOf(
            signal("2026-12-03T02:00:00Z", UsageEvents.Event.SCREEN_NON_INTERACTIVE),
            signal("2026-12-03T06:00:00Z", UsageEvents.Event.SCREEN_INTERACTIVE),
        )
        val reboot = listOf(
            signal("2026-12-03T14:00:00Z", UsageEvents.Event.SCREEN_NON_INTERACTIVE),
            signal("2026-12-03T20:00:00Z", UsageEvents.Event.DEVICE_STARTUP),
            signal("2026-12-03T22:00:00Z", UsageEvents.Event.SCREEN_INTERACTIVE),
        )
        assertTrue(estimateSleep(daytime, zone).isEmpty())
        assertTrue(estimateSleep(reboot, zone).isEmpty())
    }
}
