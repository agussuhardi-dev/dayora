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

/** Registers the low-power, system-managed passive activity signal (sleep & exercise). */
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
        val prevKind = prefs.getString("activeKind", null)
            ?: if (prefs.getLong("startedAt", 0L) > 0L) "ASLEEP" else ""
        val prevStarted = prefs.getLong("startedAt", 0L)
        val prevExercise = prefs.getString("exerciseType", null)

        val nextKind = when (info.userActivityState) {
            UserActivityState.USER_ACTIVITY_ASLEEP -> "ASLEEP"
            UserActivityState.USER_ACTIVITY_EXERCISE -> "EXERCISE"
            UserActivityState.USER_ACTIVITY_PASSIVE -> "PASSIVE"
            else -> return
        }
        val nextExercise = info.exerciseInfo?.exerciseType?.name

        // Avoid restarting an ongoing interval of the same activity.
        if (nextKind == prevKind &&
            (nextKind != "EXERCISE" || mapExerciseActivity(nextExercise).target == mapExerciseActivity(prevExercise).target)
        ) {
            return
        }

        val completed = resolveCompletedWatchActivity(prevKind, prevExercise, prevStarted, at)

        prefs.edit().apply {
            if (nextKind == "ASLEEP" || nextKind == "EXERCISE") {
                putString("activeKind", nextKind)
                putLong("startedAt", at)
                if (nextExercise != null) putString("exerciseType", nextExercise) else remove("exerciseType")
            } else {
                remove("activeKind")
                remove("startedAt")
                remove("exerciseType")
            }
        }.apply()

        if (completed != null) {
            CoroutineScope(Dispatchers.IO).launch {
                runCatching {
                    val store = WatchStore(applicationContext)
                    store.enqueueActivity(
                        target = completed.target,
                        label = completed.label,
                        category = completed.category,
                        startedAt = Instant.ofEpochMilli(prevStarted).toString(),
                        endedAt = Instant.ofEpochMilli(at).toString(),
                    )
                    if (store.read().optBoolean("paired")) {
                        store.flush(applicationContext, onlyPending = true)
                    }
                }.onFailure { Log.w("DayoraWear", "Activity enqueue/flush failed", it) }
            }
        }
    }
}
