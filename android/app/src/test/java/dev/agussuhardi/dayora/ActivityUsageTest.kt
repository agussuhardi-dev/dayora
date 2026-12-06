package dev.agussuhardi.dayora

import android.app.usage.UsageEvents.Event
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class ActivityUsageTest {
    @Test fun automaticRestoreIncludesOnlyPreviouslyUploadedOrSyncEligibleActivity() {
        assertTrue(shouldRestoreActivityRecord(pending=false, uploaded=true, startedAt=10, syncSince=100))
        assertTrue(shouldRestoreActivityRecord(pending=false, uploaded=false, startedAt=100, syncSince=100))
        assertFalse(shouldRestoreActivityRecord(pending=true, uploaded=false, startedAt=200, syncSince=100))
        assertFalse(shouldRestoreActivityRecord(pending=false, uploaded=false, startedAt=99, syncSince=100))
        assertFalse(shouldRestoreActivityRecord(pending=false, uploaded=false, startedAt=100, syncSince=Long.MAX_VALUE))
    }

    @Test fun aMissingServerDeviceRestoresHistoryOnlyWhenAccountSyncIsEnabled() {
        assertTrue(shouldAutoRestoreActivity(deviceWasMissing=true, syncing=true))
        assertFalse(shouldAutoRestoreActivity(deviceWasMissing=true, syncing=false))
        assertFalse(shouldAutoRestoreActivity(deviceWasMissing=false, syncing=true))
    }

    @Test fun browserDomainKeepsOnlyTheHost() {
        assertEquals("www.example.com", browserDomain("https://WWW.Example.com/watch?account=private#chapter"))
        assertEquals("example.com", browserDomain("example.com"))
        assertEquals(null, browserDomain("search words"))
        assertEquals(null, browserDomain("file:///sdcard/document.pdf"))
        assertEquals(null, browserDomain("https://user@example.com"))
    }

    @Test fun recognizesFirefoxAddressSemantics() {
        assertEquals("example.com", firefoxAddressDomain(" example.com. Search or enter address"))
        assertEquals("example.com", firefoxAddressDomain(" https://example.com/watch. Cari atau masukkan alamat"))
        assertEquals(null, firefoxAddressDomain("Search or enter address"))
    }

    @Test fun resolvesInstalledAppsAndPublicSiteFaviconsSeparately() {
        val youtubeShorts = "com.google.android.youtube/shorts"
        val app = activityAppTarget("FEATURE", youtubeShorts)
        assertEquals("com.google.android.youtube", app)
        assertEquals(null, activityFaviconHost("FEATURE", youtubeShorts, app))
        assertEquals(null, activityAppTarget("FEATURE", "youtube.com/shorts", "com.android.chrome"))
        assertEquals("youtube.com", activityFaviconHost("FEATURE", "youtube.com/shorts", null))
        assertEquals(null, activityFaviconHost("DOMAIN", "router.local", null))
        assertEquals(null, activityFaviconHost("DOMAIN", "192.168.0.1", null))
    }

    @Test fun initialSetupRequiresBothPermissionsAndStartedRecording() {
        assertFalse(deviceSetupComplete(false,true,true))
        assertFalse(deviceSetupComplete(true,false,true))
        assertFalse(deviceSetupComplete(true,true,false))
        assertTrue(deviceSetupComplete(true,true,true))
    }

    @Test fun setupRemainsOpenUntilUserContinuesAfterRestoringBlocking() {
        assertTrue(shouldShowDeviceSetup(confirmed = false, blocking = true, open = false))
        assertTrue(shouldShowDeviceSetup(confirmed = true, blocking = false, open = false))
        assertTrue(shouldShowDeviceSetup(confirmed = true, blocking = true, open = true))
        assertFalse(shouldShowDeviceSetup(confirmed = true, blocking = true, open = false))

        assertFalse(canContinueDeviceSetup(confirmed = true, blocking = false, usageAccess = true, recording = true))
        assertFalse(canContinueDeviceSetup(confirmed = false, blocking = true, usageAccess = false, recording = false))
        assertTrue(canContinueDeviceSetup(confirmed = true, blocking = true, usageAccess = false, recording = false))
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
            UsageSignal(135,Event.ACTIVITY_PAUSED,"browser","Home"),
            UsageSignal(135,Event.ACTIVITY_RESUMED,"reader","Library"),
            UsageSignal(140,Event.ACTIVITY_STOPPED,"browser","Home"),
            UsageSignal(160,Event.KEYGUARD_SHOWN),
            UsageSignal(170,Event.SCREEN_NON_INTERACTIVE),
            UsageSignal(215,Event.SCREEN_INTERACTIVE),
            UsageSignal(230,Event.KEYGUARD_HIDDEN),
            UsageSignal(232,Event.ACTIVITY_PAUSED,"reader","Library"),
            UsageSignal(232,Event.ACTIVITY_RESUMED,"notes","Editor")
        )
        val actual=usageSpans(signals,100,250)
        assertEquals(UsageSpan(100,135,"browser"),actual.first())
        assertEquals(25L,actual.filter { it.target=="reader"&&it.start<160 }.sumOf { it.end-it.start })
        assertEquals(70L,actual.filter { it.state }.sumOf { it.end-it.start })
        assertEquals(UsageSpan(232,250,"notes"),actual.last())
    }

    @Test fun tracksOngoingYouTubeAlongsideAnotherResumedAppWithoutDuplicatingItsActivities() {
        val signals = listOf(
            UsageSignal(100, Event.ACTIVITY_RESUMED, "com.google.android.youtube", "Watch"),
            UsageSignal(110, Event.ACTIVITY_RESUMED, "com.google.android.youtube", "Player"),
            UsageSignal(120, Event.ACTIVITY_PAUSED, "com.google.android.youtube", "Watch"),
            UsageSignal(130, Event.ACTIVITY_RESUMED, "com.example.notes", "Editor"),
        )
        assertEquals(
            listOf(UsageSpan(115, 160, "com.google.android.youtube"), UsageSpan(130, 160, "com.example.notes")),
            usageSpans(signals, 115, 160)
        )
    }

    @Test fun confirmedForegroundOnlyFillsGapsWithoutCoveringLockedTimeOrOtherApps() {
        val observed = listOf(
            UsageSpan(10,20,"reader"), UsageSpan(30,40,"locked",true), UsageSpan(45,52,"notes"),
        )
        val confirmed = listOf(UsageSpan(5,28,"reader"), UsageSpan(29,55,"reader"))
        assertEquals(listOf(
            UsageSpan(10,20,"reader"), UsageSpan(20,28,"reader"), UsageSpan(29,30,"reader"),
            UsageSpan(30,40,"locked",true), UsageSpan(40,45,"reader"), UsageSpan(45,52,"notes"),
            UsageSpan(52,55,"reader"),
        ), fillConfirmedForegroundGaps(observed,confirmed,10,60))
    }

    @Test fun splitsAtSyncOptInAndAtTheServerMaximumWithoutLosingTime() {
        val day = 86_400_000L
        val span = UsageSpan(100, day + 300, "com.google.android.youtube")
        assertEquals(
            listOf(span.copy(end = 200), span.copy(start = 200, end = day + 200), span.copy(start = day + 200)),
            splitUsageSpan(span, 200).toList()
        )
    }

    @Test fun overnightBlockAppliesUntilMorningOnTheNextLocalDay() {
        val start=LocalTime.of(22,0)
        val end=LocalTime.of(7,0)
        assertTrue(activityScheduleActive(start,end,setOf(5),ZonedDateTime.parse("2026-12-04T23:55:00+08:00[Asia/Makassar]")))
        assertTrue(activityScheduleActive(start,end,setOf(5),ZonedDateTime.parse("2026-12-05T06:55:00+08:00[Asia/Makassar]")))
        assertFalse(activityScheduleActive(start,end,setOf(5),ZonedDateTime.parse("2026-12-05T07:00:00+08:00[Asia/Makassar]")))
    }

    @Test fun countsOnlyAppUseSinceLocalMidnightAcrossMultipleVisits() {
        val midnight=Instant.parse("2026-12-03T16:00:00Z")
        val now=midnight.plusSeconds(75)
        val from=dailyUsageStart(now,ZoneId.of("Asia/Makassar"))
        assertEquals(midnight.toEpochMilli(),from)
        val signals=listOf(
            UsageSignal(from-100_000,Event.ACTIVITY_RESUMED,"reader","Home"),
            UsageSignal(from+20_000,Event.ACTIVITY_PAUSED,"reader","Home"),
            UsageSignal(from+20_000,Event.ACTIVITY_RESUMED,"notes","Editor"),
            UsageSignal(from+35_000,Event.ACTIVITY_PAUSED,"notes","Editor"),
            UsageSignal(from+35_000,Event.ACTIVITY_RESUMED,"reader","Home"),
            UsageSignal(from+60_000,Event.SCREEN_NON_INTERACTIVE),
            UsageSignal(from+70_000,Event.SCREEN_INTERACTIVE),
        )
        assertEquals(50_000L,usageSpans(signals,from,now.toEpochMilli())
            .filter { !it.state && it.target=="reader" }.sumOf { it.end-it.start })
    }
}
