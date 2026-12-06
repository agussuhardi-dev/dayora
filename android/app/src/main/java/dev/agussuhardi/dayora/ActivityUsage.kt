package dev.agussuhardi.dayora

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Process
import android.util.Base64
import androidx.core.graphics.drawable.toBitmap
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

internal fun shouldRestoreActivityRecord(pending: Boolean, uploaded: Boolean, startedAt: Long, syncSince: Long): Boolean =
    uploaded || (!pending && syncSince < Long.MAX_VALUE && startedAt >= syncSince)
internal fun shouldAutoRestoreActivity(deviceWasMissing: Boolean, syncing: Boolean): Boolean = deviceWasMissing && syncing

internal class ActivityUsage(private val repository: Repository) {
    companion object {
        private const val DAY = 86_400_000L
        private const val EVENT_SETTLE_MILLIS = 7_000L
        private const val MIN_FOREGROUND_SYNC_INTERVAL_MILLIS = 15_000L
        private const val RECORDS = "activity-usage"
        private const val MAX_SAMPLE_GAP_MILLIS = 15_000L
        private const val FOREGROUND = "activity-foreground"
        private const val BROWSER = "activity-browser"
        private const val CURSOR = "activity-cursor"
        private const val ID = "cursor"
    }

    private val context = repository.context
    private val mutex = Mutex()
    private val prefs = context.getSharedPreferences("screen-time", Context.MODE_PRIVATE)
    private var policyAccount = ""
    private var policy = JSONObject()
    val policyChanges = MutableStateFlow(0)
    val changes = MutableStateFlow(0)

    private fun key(owner: String): String = UUID.nameUUIDFromBytes(owner.toByteArray()).toString()
    private fun restoreKey(owner: String) = "${key(owner)}.restoreActivity"
    private fun legacyRestoreKey(owner: String) = "${key(owner)}.legacyActivityMarkedUploaded"
    private fun restoreFingerprintKey(owner: String) = "${key(owner)}.activityRestoreFingerprint"
    fun deviceId(owner: String = repository.owner): String = synchronized(prefs) {
        val key = "${key(owner)}.device"
        prefs.getString(key,null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(key,it).commit() }
    }
    fun tracking(owner: String = repository.owner) = owner.isNotBlank() && prefs.getBoolean("${key(owner)}.tracking",false)
    fun syncing(owner: String = repository.owner) =
        owner.isNotBlank() && prefs.getBoolean("${key(owner)}.sync", tracking(owner))

    private fun enableDefaultSync(owner: String, since: Long) {
        val prefix = key(owner)
        if (!prefs.contains("$prefix.sync")) {
            prefs.edit().putBoolean("$prefix.sync", true).putLong("$prefix.syncSince", since).apply()
        }
    }

    fun hasPermission(): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        return when (ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS,Process.myUid(),context.packageName)) {
            AppOpsManager.MODE_ALLOWED -> true
            AppOpsManager.MODE_DEFAULT -> context.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == android.content.pm.PackageManager.PERMISSION_GRANTED
            else -> false
        }
    }

    suspend fun setTracking(enabled: Boolean) = mutex.withLock {
        val owner = repository.owner
        if (owner.isBlank() || tracking(owner) == enabled) return@withLock
        val now = System.currentTimeMillis()
        val prefix = key(owner)
        if (enabled) {
            check(hasPermission()) { "Allow Usage Access before starting Activity." }
            foregroundSample = null
            val pausedAt = prefs.getLong("$prefix.pausedAt",0)
            if (pausedAt in 1 until now) saveSpans(owner,listOf(UsageSpan(maxOf(pausedAt,now-DAY),now,"paused",true)),now)
            setCursor(owner,now)
            enableDefaultSync(owner, now)
            prefs.edit().putBoolean("$prefix.tracking",true).remove("$prefix.pausedAt").apply()
            schedule()
        } else {
            if (hasPermission()) capture(owner,now)
            prefs.edit().putBoolean("$prefix.tracking",false).putLong("$prefix.pausedAt",now).apply()
        }
        changes.update { it+1 }
    }

    suspend fun setSync(enabled: Boolean) = mutex.withLock {
        val owner = repository.owner
        if (owner.isBlank() || syncing(owner) == enabled) return@withLock
        val now = System.currentTimeMillis()
        if (tracking(owner)) enableDefaultSync(owner, now)
        if (tracking(owner) && hasPermission()) capture(owner,now)
        val key=key(owner)
        prefs.edit().putBoolean("$key.sync",enabled)
            .putLong("$key.syncSince",if(enabled)now else Long.MAX_VALUE).apply()
        if(!enabled)repository.db.withTransaction {
            repository.db.store().pending(owner,RECORDS).forEach { repository.db.store().put(it.copy(pending=false)) }
        }
        changes.update { it+1 }
        schedule()
        refreshPolicyLocked(owner)
    }

    private fun schedule() {
        val request = PeriodicWorkRequestBuilder<ActivityUsageWorker>(15,TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("dayora-activity",ExistingPeriodicWorkPolicy.KEEP,request)
    }

    suspend fun refresh() = mutex.withLock {
        val owner = repository.owner
        if (!repository.authenticated.value || owner.isBlank()) return@withLock
        if (tracking(owner)) enableDefaultSync(owner, System.currentTimeMillis())
        try {
            try {
                refreshPolicyLocked(owner)
            } finally {
                if (owner == repository.owner && tracking(owner) && hasPermission()) {
                    capture(owner, System.currentTimeMillis() - EVENT_SETTLE_MILLIS)
                }
            }
            if (syncing(owner)) {
                val restoreLocalHistory = shouldAutoRestoreActivity(prefs.getBoolean(restoreKey(owner), false), syncing(owner))
                if (restoreLocalHistory) {
                    markLegacyUploadedActivity(owner)
                    repository.db.store().markUploadedPending(owner, RECORDS)
                }
                upload(owner)
                if (restoreLocalHistory) prefs.edit().remove(restoreKey(owner)).apply()
                try {
                    syncAppIcons(owner)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if ((e as? HttpFailure)?.status != 404) android.util.Log.d("DayoraActivity", "App icons will retry on the next sync")
                }
            }
        } finally { changes.update { it+1 } }
    }

    suspend fun refreshPolicy() = mutex.withLock {
        val owner = repository.owner
        if (owner.isNotBlank() && repository.authenticated.value) refreshPolicyLocked(owner)
    }

    suspend fun syncExisting() = mutex.withLock {
        val owner = repository.owner
        check(owner.isNotBlank() && repository.authenticated.value && syncing(owner))
        refreshPolicyLocked(owner)
        check(owner == repository.owner && syncing(owner))
        repository.db.store().markPending(owner, RECORDS)
        try {
            upload(owner)
            prefs.edit().remove(restoreKey(owner)).apply()
        } finally {
            changes.update { it + 1 }
        }
    }

    suspend fun setDailyAppLimit(app: String, minutes: Int?) = mutex.withLock {
        val owner = repository.owner
        check(owner.isNotBlank() && repository.authenticated.value) { "Sign in to change daily limits." }
        require(minutes == null || minutes in 1..1440)
        val device = deviceId(owner)
        refreshPolicyLocked(owner)
        repository.csrf()
        check(owner == repository.owner && repository.authenticated.value) { "The signed-in account changed." }
        val path = "/api/activity/devices/$device/daily-limits/${android.net.Uri.encode(app)}"
        if (minutes == null) repository.request("DELETE", path, focused = true)
        else repository.request("PUT", path, JSONObject().put("limitSeconds", minutes * 60)
            .put("timezone", ZoneId.systemDefault().id).toString(), focused = true)
        fetchPolicy(owner)
    }

    private suspend fun refreshPolicyLocked(owner: String) {
        try {
            fetchPolicy(owner)
            if(syncing(owner)!=cachedPolicy(owner).optBoolean("syncEnabled")) {
                register(owner)
                fetchPolicy(owner)
            }
        } catch (e: HttpFailure) {
            if (e.status!=404) throw e
            register(owner)
            fetchPolicy(owner)
            // A missing server-side device can mean the account was moved to a fresh database.
            // Keep this marker until previously acknowledged local events have been replayed.
            prefs.edit().putBoolean(restoreKey(owner), true).apply()
        }
    }

    private suspend fun markLegacyUploadedActivity(owner: String) {
        val marker = legacyRestoreKey(owner)
        if (prefs.getBoolean(marker, false)) return
        val syncSince = prefs.getLong("${key(owner)}.syncSince", Long.MAX_VALUE)
        if (syncing(owner) && syncSince < Long.MAX_VALUE) {
            val legacyUploaded = repository.db.store().list(owner, RECORDS).filter { record ->
                val startedAt = runCatching { Instant.parse(JSONObject(record.json).getString("startedAt")).toEpochMilli() }
                    .getOrDefault(Long.MIN_VALUE)
                shouldRestoreActivityRecord(record.pending,record.uploaded,startedAt,syncSince) && !record.uploaded
            }
            repository.db.withTransaction {
                legacyUploaded.forEach { repository.db.store().put(it.copy(uploaded=true)) }
            }
        }
        prefs.edit().putBoolean(marker, true).apply()
    }

    private suspend fun detectMissingServerHistory(owner: String, response: JSONObject) {
        if (!syncing(owner) || !response.has("firstRecordedAt") || !response.has("deviceCreatedAt")) return
        markLegacyUploadedActivity(owner)
        val eligible = repository.db.store().list(owner, RECORDS).asSequence()
            .filter { it.uploaded }
            .mapNotNull { record ->
                runCatching { Instant.parse(JSONObject(record.json).getString("startedAt")) }.getOrNull()
            }.toList()
        if (eligible.isEmpty()) return
        val localFirst = eligible.minOrNull() ?: return
        val serverFirst = response.optString("firstRecordedAt").takeIf(String::isNotBlank)
            ?.let { runCatching { Instant.parse(it) }.getOrNull() }
        if (serverFirst != null && !serverFirst.isAfter(localFirst)) return
        val fingerprint = response.optString("deviceCreatedAt") + "|" + (serverFirst?.toString() ?: "empty")
        if (prefs.getString(restoreFingerprintKey(owner), null) == fingerprint) return
        prefs.edit().putString(restoreFingerprintKey(owner), fingerprint)
            .putBoolean(restoreKey(owner), true).apply()
    }

    private suspend fun register(owner: String) {
        repository.csrf()
        check(owner==repository.owner)
        val name = "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}".trim().take(100).ifBlank { "Android" }
        repository.request("PUT","/api/activity/devices/${deviceId(owner)}",
            JSONObject().put("name",name).put("platform","ANDROID").put("syncEnabled",syncing(owner)).toString(),focused=true)
    }

    private suspend fun fetchPolicy(owner: String) {
        val response = JSONObject(repository.request("GET","/api/activity/devices/${deviceId(owner)}/policy",focused=true))
        if(owner!=repository.owner)return
        synchronized(this) {
            if(policyAccount!=owner || policy.toString()!=response.toString()) {
                val changedRules=policyAccount!=owner||policy.optJSONArray("rules")?.toString()!=response.optJSONArray("rules")?.toString()
                val changedExclusions=policyAccount!=owner||policy.optJSONArray("exclusions")?.toString()!=response.optJSONArray("exclusions")?.toString()
                policyAccount=owner
                policy=response
                prefs.edit().putString("${key(owner)}.policy",response.toString()).apply()
                if(changedRules || changedExclusions)policyChanges.update { it+1 }
            }
        }
        detectMissingServerHistory(owner,response)
    }

    @Synchronized private fun cachedPolicy(owner: String): JSONObject {
        if (policyAccount != owner) {
            policyAccount = owner
            policy = JSONObject(prefs.getString("${key(owner)}.policy","{}") ?: "{}")
        }
        return policy
    }

    fun rules(): List<JSONObject> {
        val owner = repository.owner
        if(owner.isBlank() || !repository.authenticated.value)return emptyList()
        return cachedPolicy(owner).optJSONArray("rules")?.records()?.mapNotNull { it.optJSONObject("rule") }.orEmpty()
    }

    private fun exclusions(owner: String): Set<Pair<String, String>> =
        cachedPolicy(owner).optJSONArray("exclusions")?.records()?.mapTo(mutableSetOf()) {
            it.optString("targetType") to it.optString("target")
        }.orEmpty()

    private data class BrowserSample(val owner: String, val at: Long, val app: String, val page: BrowserPage?, val excluded: Boolean)
    private data class ForegroundSample(val owner: String, val at: Long, val app: String)
    private var foregroundSample: ForegroundSample? = null
    private var browserSample: BrowserSample? = null
    private var lastForegroundSyncAt: Long? = null

    suspend fun observeForeground(app: String?, page: BrowserPage?, now: Long, applicationWindow: Boolean) = mutex.withLock {
        val owner = repository.owner
        val rules = exclusions(owner)
        val trackingApp = app?.takeIf {
            repository.authenticated.value && tracking(owner) && ("APP" to it.lowercase(Locale.ROOT)) !in rules
        }
        val foreground = trackingApp?.takeIf { applicationWindow && hasPermission() }
        val priorForeground = foregroundSample
        foregroundSample = foreground?.let { ForegroundSample(owner, now, it) }
        if (priorForeground != null && foreground == priorForeground.app && owner == priorForeground.owner &&
            now - priorForeground.at in 1..MAX_SAMPLE_GAP_MILLIS) {
            val record = JSONObject().put("start",priorForeground.at).put("end",now).put("app",foreground)
            repository.db.store().put(Record(owner,FOREGROUND,priorForeground.at.toString(),record.toString()))
        }
        val current = if (trackingApp != null && page != null && cachedPolicy(owner).has("exclusions")) {
            val hidden = ("DOMAIN" to page.domain) in rules
            BrowserSample(owner, now, trackingApp, page.takeUnless { hidden }, hidden)
        } else null
        val previous = browserSample
        browserSample = current
        if (previous != null && previous.owner == owner && repository.authenticated.value && tracking(owner) &&
            ("APP" to previous.app.lowercase(Locale.ROOT)) !in rules &&
            now - previous.at in 1..MAX_SAMPLE_GAP_MILLIS) {
            val hidden = previous.excluded || previous.page?.let { ("DOMAIN" to it.domain) in rules } == true
            val record = JSONObject().put("start", previous.at).put("end", now).put("app", previous.app)
                .put("excluded", hidden)
            if (!hidden && previous.page != null) {
                record.put("domain", previous.page.domain).put("title", previous.page.title)
            }
            repository.db.store().put(Record(owner,BROWSER,previous.at.toString(),record.toString()))
        }
        if (trackingApp != null && syncing(owner)) scheduleForegroundSync()
    }

    private fun scheduleForegroundSync() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastForegroundSyncAt?.let { now - it < MIN_FOREGROUND_SYNC_INTERVAL_MILLIS } == true) return
        val request = OneTimeWorkRequestBuilder<ActivityUsageWorker>()
            .setInitialDelay(EVENT_SETTLE_MILLIS + 3_000L, TimeUnit.MILLISECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("dayora-foreground-activity", ExistingWorkPolicy.KEEP, request)
        lastForegroundSyncAt = now
    }

    suspend fun logBlocked(app: String, feature: BlockableFeature? = null) = mutex.withLock {
        val owner = repository.owner
        if(!repository.authenticated.value || !tracking(owner))return@withLock
        val exclusions = exclusions(owner)
        if (("APP" to app.lowercase(Locale.ROOT)) in exclusions ||
            (feature != null && ("FEATURE" to feature.target.lowercase(Locale.ROOT)) in exclusions)) return@withLock
        val event = JSONObject().put("id",UUID.randomUUID().toString()).put("kind","BLOCKED")
            .put("targetType",if(feature==null)"APP" else "FEATURE").put("target",feature?.target?:app)
            .put("startedAt",Instant.now().toString())
        if(feature!=null)event.put("application",app)
        repository.db.store().put(Record(owner,RECORDS,event.getString("id"),event.toString(),syncing(owner)))
        changes.update { it+1 }
    }

    suspend fun localHistory(): List<JSONObject> {
        val rules = exclusions(repository.owner)
        return repository.list(RECORDS).filterNot {
            (it.optString("targetType") to it.optString("target").lowercase(Locale.ROOT)) in rules ||
                ("APP" to it.optString("application").lowercase(Locale.ROOT)) in rules
        }.sortedByDescending { it.optString("startedAt") }
    }

    suspend fun clearLocal() = mutex.withLock {
        val owner = repository.owner
        if(owner.isBlank())return@withLock
        repository.db.withTransaction {
            repository.db.store().deleteKind(owner,RECORDS)
            repository.db.store().deleteKind(owner,BROWSER)
            repository.db.store().deleteKind(owner,FOREGROUND)
            foregroundSample = null
            browserSample = null
            setCursor(owner,System.currentTimeMillis())
        }
        changes.update { it+1 }
    }

    private suspend fun setCursor(owner: String, time: Long) =
        repository.db.store().put(Record(owner,CURSOR,ID,JSONObject().put("at",time).toString()))

    private suspend fun capture(owner: String, to: Long) {
        val checkpoint = repository.db.store().get(owner,CURSOR,ID)?.let { JSONObject(it.json).optLong("at",to) } ?: to
        val from = checkpoint
        if(from>=to)return
        val signals = usageEvents(context,from-DAY,to) ?: return
        val spans = usageSpans(signals,from,to)
        if(owner!=repository.owner||!repository.authenticated.value)return
        saveSpans(owner,spans,to,from)
    }

    private suspend fun saveSpans(owner: String, spans: List<UsageSpan>, to: Long, from: Long = to) = repository.db.withTransaction {
        val exclusions = exclusions(owner)
        val sync = syncing(owner)
        val observations = repository.db.store().list(owner,BROWSER).map { record ->
            val item = JSONObject(record.json)
            BrowserSpan(item.getLong("start"), item.getLong("end"), item.getString("app"),
                item.optString("domain").takeIf { it.isNotBlank() }?.let { BrowserPage(it, item.optString("title").takeIf(String::isNotBlank)) },
                item.optBoolean("excluded"))
        }.groupBy { it.app }.mapValues { (_, items) -> items.sortedBy { it.start } }
        val syncSince = prefs.getLong("${key(owner)}.syncSince", 0)
        val confirmed = if (from < to) repository.db.store().list(owner,FOREGROUND).map { record ->
            val item = JSONObject(record.json)
            UsageSpan(item.getLong("start"),item.getLong("end"),item.getString("app"))
        } else emptyList()
        val captured = fillConfirmedForegroundGaps(spans,confirmed,from,to)
        for(span in captured.asSequence().flatMap { splitUsageSpan(it, syncSince) }){
            if (!span.state && ("APP" to span.target.lowercase(Locale.ROOT)) in exclusions) continue
            suspend fun save(start: Long, end: Long, page: BrowserPage?) {
                if (start >= end) return
                val target = page?.domain ?: span.target
                val id = UUID.nameUUIDFromBytes(("$start|$end|${span.target}|${span.state}" +
                    (page?.let { "|${it.domain}|${it.title.orEmpty()}" } ?: "")).toByteArray()).toString()
                val event = JSONObject().put("id",id).put("kind",if(span.state)"STATE" else "USAGE")
                    .put("targetType",if(span.state)"DEVICE" else if(page != null)"DOMAIN" else "APP").put("target",target)
                    .put("category",if(span.state)"OTHER" else category(span.target))
                    .put("startedAt",Instant.ofEpochMilli(start).toString()).put("endedAt",Instant.ofEpochMilli(end).toString())
                if (page != null) event.put("application",span.target).put("pageTitle",page.title)
                if (!span.state) appName(span.target)?.let { event.put("appName",it) }
                repository.db.store().put(Record(owner,RECORDS,id,event.toString(),sync && start>=syncSince))
            }
            var cursor = span.start
            for (site in observations[span.target].orEmpty()) {
                val start = maxOf(cursor,site.start)
                val end = minOf(span.end,site.end)
                if (start >= end) continue
                save(cursor,start,null)
                if (!site.excluded && site.page?.let { ("DOMAIN" to it.domain) in exclusions } != true) save(start,end,site.page)
                cursor = end
            }
            save(cursor,span.end,null)
        }
        repository.db.store().deleteActivitySamplesBefore(owner,to - MAX_SAMPLE_GAP_MILLIS)
        setCursor(owner,to)
    }

    private fun appName(app: String): String? = runCatching {
        val manager = context.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(app,0)).toString()
            .replace(Regex("[\\u0000\\r\\n]"), " ").trim().take(100).takeIf(String::isNotBlank)
    }.getOrNull()

    private fun category(app: String): String = when(runCatching { context.packageManager.getApplicationInfo(app,0).category }.getOrNull()) {
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "WORK"
        ApplicationInfo.CATEGORY_SOCIAL -> "SOCIAL"
        ApplicationInfo.CATEGORY_GAME, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_AUDIO -> "ENTERTAINMENT"
        else -> "OTHER"
    }

    private suspend fun upload(owner: String) {
        val pending = repository.db.store().pending(owner,RECORDS)
            .map { JSONObject(it.json).optString("startedAt") to it }
            .sortedBy { (at, _) -> runCatching { Instant.parse(at) }.getOrDefault(Instant.EPOCH) }
            .map { (_, record) -> record }
        if(pending.isEmpty())return
        val server = cachedPolicy(owner)
        if(!server.optBoolean("syncEnabled"))register(owner)
        repository.csrf()
        val path = "/api/activity/devices/${deviceId(owner)}/events"
        val labels = mutableMapOf<String, String>()
        suspend fun uploadBatch(batch: List<Record>): Int {
            check(owner == repository.owner && syncing(owner))
            val events = JSONArray(batch.map { record ->
                JSONObject(record.json).apply {
                    if (optString("targetType") == "APP" && !has("appName")) {
                        val app = optString("target")
                        val label = labels.getOrPut(app) {
                            runCatching {
                                val manager = context.packageManager
                                manager.getApplicationLabel(manager.getApplicationInfo(app, 0)).toString()
                                    .replace(Regex("[\\u0000\\r\\n]"), " ").trim().take(150)
                            }.getOrDefault("")
                        }
                        if (label.isNotBlank()) put("appName", label)
                    }
                }
            })
            val receipt = try {
                JSONObject(repository.request("POST",path,JSONObject().put("events",events).toString(),focused=true))
            } catch (error: HttpFailure) {
                if (error.status != 400 && error.status != 409) throw error
                if (batch.size == 1) return 1
                val middle = batch.size / 2
                return uploadBatch(batch.subList(0, middle)) + uploadBatch(batch.subList(middle, batch.size))
            }
            val counts = listOf("stored", "duplicates", "ignored").map { receipt.optInt(it, -1) }
            check(counts.all { it >= 0 } && counts.sum() == batch.size) { "Invalid Activity sync receipt." }
            repository.db.withTransaction { batch.forEach { repository.db.store().put(it.copy(pending=false,uploaded=true)) } }
            return 0
        }
        var rejected = 0
        for (batch in pending.chunked(500)) rejected += uploadBatch(batch)
        check(rejected == 0) { "$rejected Activity events rejected and kept for retry." }
    }

    private suspend fun syncAppIcons(owner: String) {
        check(owner == repository.owner && syncing(owner))
        val path = "/api/activity/devices/${deviceId(owner)}/icons"
        val cursorKey = "${key(owner)}.iconCursor"
        val after = prefs.getString(cursorKey, null)
        val page = JSONArray(repository.request("GET", "$path/missing" +
            (after?.let { "?after=${queryValue(it)}" } ?: ""), focused = true))
        val targets = (0 until page.length()).map(page::getString)
        val icons = withContext(Dispatchers.IO) {
            targets.mapNotNull { target ->
                runCatching {
                    val bitmap = context.packageManager.getApplicationIcon(target).toBitmap(48, 48)
                    val buffer = ByteArrayOutputStream()
                    if (bitmap.compress(Bitmap.CompressFormat.PNG, 100, buffer)) {
                        JSONObject().put("target", target).put("png", Base64.encodeToString(buffer.toByteArray(), Base64.NO_WRAP))
                    } else null
                }.getOrNull()
            }
        }
        if (icons.isNotEmpty()) repository.csrf()
        for (batch in icons.chunked(40)) {
            check(owner == repository.owner && syncing(owner))
            val body = JSONObject().put("icons", JSONArray(batch)).toString()
            repository.request("PUT", path, body, focused = true)
        }
        if (targets.size == 100) prefs.edit().putString(cursorKey, targets.last()).apply()
        else prefs.edit().remove(cursorKey).apply()
    }

    suspend fun appMillis(app: String, from: Long, to: Long): Long {
        if(!hasPermission())return 0
        val signals=usageEvents(context,from-DAY,to) ?: return 0
        return usageSpans(signals,from,to).filter { !it.state&&it.target==app }.sumOf { it.end-it.start }
    }
}

internal suspend fun usageEvents(context: Context, from: Long, to: Long): List<UsageSignal>? =
    withContext(Dispatchers.IO) { readUsageSignals(context, from, to) }

class ActivityUsageWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val repository=Repository.get(applicationContext)
        return try { repository.activityUsage.refresh();Result.success() }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:HttpFailure){if(e.status==401)Result.success() else Result.retry()}
        catch(_:Exception){Result.retry()}
    }
}
