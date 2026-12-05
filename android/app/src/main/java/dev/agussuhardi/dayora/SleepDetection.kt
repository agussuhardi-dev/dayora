package dev.agussuhardi.dayora

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.time.Duration
import java.time.ZoneId
import java.util.concurrent.TimeUnit

internal class SleepDetection(private val repository: Repository) {
    private val context = repository.context
    private val prefs = context.getSharedPreferences("sleep-detection", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private val connected = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun enabled(owner: String = repository.owner) = owner.isNotBlank() && prefs.getLong(owner, 0) > 0

    fun setEnabled(enabled: Boolean) {
        val owner = repository.owner
        if (owner.isBlank() || !repository.authenticated.value || this.enabled(owner) == enabled) return
        if (enabled) {
            prefs.edit().putLong(owner, System.currentTimeMillis()).remove("$owner.lastSent").apply()
            schedule()
        } else {
            prefs.edit().remove(owner).remove("$owner.lastSent").apply()
            WorkManager.getInstance(context).cancelUniqueWork("dayora-sleep-periodic")
            WorkManager.getInstance(context).cancelUniqueWork("dayora-sleep-on-open")
        }
    }

    fun resumeAfterSignIn() {
        val owner = repository.owner
        if (!enabled(owner)) return
        prefs.edit().putLong(owner, System.currentTimeMillis()).remove("$owner.lastSent").apply()
        schedule()
    }

    fun schedule() {
        if (!enabled()) return
        val work = WorkManager.getInstance(context)
        work.enqueueUniquePeriodicWork(
            "dayora-sleep-periodic", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SleepDetectionWorker>(15, TimeUnit.MINUTES).setConstraints(connected).build(),
        )
        work.enqueueUniqueWork(
            "dayora-sleep-on-open", ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<SleepDetectionWorker>().setConstraints(connected).build(),
        )
    }

    suspend fun capture() = mutex.withLock {
        val owner = repository.owner
        if (!enabled(owner) || !repository.authenticated.value || !repository.activityUsage.hasPermission()) return@withLock
        val enabledAt = prefs.getLong(owner, 0)
        val now = System.currentTimeMillis()
        val from = maxOf(enabledAt, now - Duration.ofDays(2).toMillis())
        if (from >= now) return@withLock
        val signals = usageEvents(context, from, now) ?: return@withLock
        val lastSent = prefs.getLong("$owner.lastSent", 0)
        val estimates = estimateSleep(signals, ZoneId.systemDefault()).filter { it.end.toEpochMilli() > lastSent }
        if (estimates.isEmpty()) return@withLock
        repository.csrf()
        for (estimate in estimates) {
            if (repository.owner != owner || !repository.authenticated.value || prefs.getLong(owner, 0) != enabledAt) return@withLock
            val payload = JSONObject().put("startedAt", estimate.start.toString()).put("endedAt", estimate.end.toString())
            repository.request("POST", "/api/habit-counter/detected-sleep", payload.toString(), focused = true)
            if (prefs.getLong(owner, 0) == enabledAt) prefs.edit().putLong("$owner.lastSent", estimate.end.toEpochMilli()).apply()
            if (repository.owner == owner) repository.invalidateWorkspace()
        }
    }
}

class SleepDetectionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        Repository.get(applicationContext).sleepDetection.capture()
        Result.success()
    } catch (e: CancellationException) {
        throw e
    } catch (e: HttpFailure) {
        if (e.status in 400..499 && e.status != 429) Result.success() else Result.retry()
    } catch (_: java.io.IOException) {
        Result.retry()
    }
}
