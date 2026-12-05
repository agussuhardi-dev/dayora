package dev.agussuhardi.dayora

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Test

class FeatureUsageQuotaTest {
    private val shorts = BlockableFeature.YOUTUBE_SHORTS
    private val wall = Instant.parse("2026-12-04T10:00:00Z").toEpochMilli()
    private val utc = ZoneId.of("UTC")

    @Test
    fun sessionQuotaCountsOnlyDetectedViewerAndResetsWhenLeavingApp() {
        val usage = FeatureUsageQuota({ null }, {})
        val quotas = listOf(FeatureQuota(10_000, null))
        usage.foreground("account", shorts.app, 0, wall)
        assertEquals(10_000L, usage.observe(shorts, quotas, 0, wall))
        usage.observe(null, emptyList(), 4_000, wall + 4_000)
        assertEquals(6_000L, usage.observe(shorts, quotas, 20_000, wall + 20_000))
        assertEquals(1_000L, usage.observe(shorts, quotas, 25_000, wall + 25_000))
        assertEquals(0L, usage.observe(shorts, quotas, 26_000, wall + 26_000))
        usage.foreground("account", "other.app", 26_001, wall + 26_001)
        usage.foreground("account", shorts.app, 30_000, wall + 30_000)
        assertEquals(10_000L, usage.observe(shorts, quotas, 30_000, wall + 30_000))
    }

    @Test
    fun dailyQuotaSurvivesRestartAndResetsInTheRuleTimezone() {
        val storage = mutableMapOf<String, String>()
        val quotas = listOf(FeatureQuota(10_000, utc))
        val midnight = Instant.parse("2026-12-05T00:00:00Z").toEpochMilli()
        val usage = FeatureUsageQuota(storage::get, storage::putAll)
        usage.foreground("account", shorts.app, 0, midnight - 2_000)
        usage.observe(shorts, quotas, 0, midnight - 2_000)
        assertEquals(7_000L, usage.observe(shorts, quotas, 5_000, midnight + 3_000))
        usage.foreground("", "", 5_000, midnight + 3_000)

        val restarted = FeatureUsageQuota(storage::get, storage::putAll)
        restarted.foreground("account", shorts.app, 0, midnight + 4_000)
        assertEquals(7_000L, restarted.observe(shorts, quotas, 0, midnight + 4_000))
        restarted.foreground("other account", shorts.app, 0, midnight + 4_000)
        assertEquals(10_000L, restarted.observe(shorts, quotas, 0, midnight + 4_000))
    }
}
