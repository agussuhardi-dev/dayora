package app.dayora.android

import android.app.usage.UsageEvents.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZonedDateTime

class ActivityUsageTest {
    @Test fun mainPagesRequireBothPermissionsAndStartedRecording() {
        assertFalse(deviceSetupComplete(false,true,true))
        assertFalse(deviceSetupComplete(true,false,true))
        assertFalse(deviceSetupComplete(true,true,false))
        assertTrue(deviceSetupComplete(true,true,true))
    }
    @Test fun ranksUsageByLongestDurationAndOmitsZeroUsage() {
        val usage = listOf("reader" to 2000L, "browser" to 8000L, "blocked" to 0L, "email" to 2000L)
        assertEquals(listOf("browser", "email", "reader"), rankActivityUsage(usage).map { it.first })
    }
    @Test fun activitySyncDistinguishesUnsupportedServersFromConnectivity() {
        assertTrue(activitySyncMessage(HttpFailure(404,"unavailable"),true).contains("server is updated"))
        assertTrue(activitySyncMessage(HttpFailure(405,"unsupported"),false).contains("Local recording is available"))
        assertTrue(activitySyncMessage(java.io.IOException("offline"),true).contains("Check your connection"))
    }
    @Test fun trackerCarriesForegroundAcrossBatchesAndSeparatesLockedScreen() {
        val signals=listOf(
            UsageSignal(50,Event.ACTIVITY_RESUMED,"browser","Home"),
            UsageSignal(135,Event.ACTIVITY_RESUMED,"reader","Library"),
            UsageSignal(140,Event.ACTIVITY_STOPPED,"browser","Home"),
            UsageSignal(160,Event.KEYGUARD_SHOWN),
            UsageSignal(170,Event.SCREEN_NON_INTERACTIVE),
            UsageSignal(215,Event.SCREEN_INTERACTIVE),
            UsageSignal(230,Event.KEYGUARD_HIDDEN),
            UsageSignal(232,Event.ACTIVITY_RESUMED,"notes","Editor")
        )
        val actual=usageSpans(signals,100,250)
        assertEquals(UsageSpan(100,135,"browser"),actual.first())
        assertEquals(25L,actual.filter { it.target=="reader"&&it.start<160 }.sumOf { it.end-it.start })
        assertEquals(70L,actual.filter { it.state }.sumOf { it.end-it.start })
        assertEquals(UsageSpan(232,250,"notes"),actual.last())
    }

    @Test fun overnightBlockAppliesUntilMorningOnTheNextLocalDay() {
        val start=LocalTime.of(22,0)
        val end=LocalTime.of(7,0)
        assertTrue(activityScheduleActive(start,end,setOf(5),ZonedDateTime.parse("2026-12-04T23:55:00+08:00[Asia/Makassar]")))
        assertTrue(activityScheduleActive(start,end,setOf(5),ZonedDateTime.parse("2026-12-05T06:55:00+08:00[Asia/Makassar]")))
        assertFalse(activityScheduleActive(start,end,setOf(5),ZonedDateTime.parse("2026-12-05T07:00:00+08:00[Asia/Makassar]")))
    }
}
