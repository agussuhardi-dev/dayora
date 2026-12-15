package dev.agussuhardi.dayora

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.health.services.client.data.UserActivityInfo
import androidx.health.services.client.data.UserActivityState
import androidx.health.services.client.setPassiveListenerService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Instant

private const val MIN_SLEEP_MS = 3 * 60 * 60 * 1000L
private const val MAX_SLEEP_MS = 12 * 60 * 60 * 1000L

/** Registers the low-power, system-managed asleep/awake signal. */
object SleepHealth {
    suspend fun register(context: Context) {
        if (context.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) return
        HealthServices.getClient(context).passiveMonitoringClient.setPassiveListenerService(
            SleepPassiveService::class.java,
            PassiveListenerConfig.builder().setShouldUserActivityInfoBeRequested(true).build()
        )
    }
}

class SleepPassiveService : PassiveListenerService() {
    override fun onUserActivityInfoReceived(info: UserActivityInfo) {
        val prefs = getSharedPreferences("sleep-health", Context.MODE_PRIVATE)
        val at = info.stateChangeTime.toEpochMilli()
        if (info.userActivityState == UserActivityState.USER_ACTIVITY_ASLEEP) {
            prefs.edit().putLong("startedAt", at).apply()
            return
        }
        if (info.userActivityState != UserActivityState.USER_ACTIVITY_PASSIVE &&
            info.userActivityState != UserActivityState.USER_ACTIVITY_EXERCISE
        ) return

        val started = prefs.getLong("startedAt", 0L)
        if (started <= 0L) return
        prefs.edit().remove("startedAt").apply()
        val duration = at - started
        if (duration !in MIN_SLEEP_MS..MAX_SLEEP_MS) return

        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                val store = WatchStore(applicationContext)
                store.enqueueSleep(
                    Instant.ofEpochMilli(started).toString(),
                    Instant.ofEpochMilli(at).toString()
                )
                if (store.read().optBoolean("paired")) {
                    store.flush(applicationContext, onlyPending = true)
                }
            }.onFailure { Log.w("DayoraWear", "Sleep enqueue/flush failed", it) }
        }
    }
}
