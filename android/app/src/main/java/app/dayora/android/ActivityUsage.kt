package app.dayora.android

import android.Manifest
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.os.Process
import android.util.Base64
import androidx.core.graphics.drawable.toBitmap
import androidx.room.withTransaction
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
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
import java.util.UUID
import java.util.concurrent.TimeUnit

internal data class UsageSignal(val at: Long, val type: Int, val app: String = "", val screen: String = "")
internal data class UsageSpan(val start: Long, val end: Long, val target: String, val state: Boolean = false)

internal fun usageSpans(signals: List<UsageSignal>, from: Long, to: Long): List<UsageSpan> = buildList {
    var active: UsageSignal? = null
    var screenOff = false
    var keyguard = false
    var changedAt = from
    fun close(at: Long) {
        val start = maxOf(from, changedAt)
        if (at <= start) return
        if (screenOff || keyguard) add(UsageSpan(start,at,"locked",true))
        else active?.let { add(UsageSpan(start,at,it.app)) }
    }
    for (signal in signals) {
        if (signal.at >= to) break
        when (signal.type) {
            UsageEvents.Event.ACTIVITY_RESUMED -> {
                if (signal.app.isBlank()) continue
                if (active?.app == signal.app && active.screen == signal.screen) continue
                close(signal.at); active = signal
            }
            UsageEvents.Event.ACTIVITY_PAUSED, UsageEvents.Event.ACTIVITY_STOPPED -> {
                if (signal.app != active?.app || signal.screen != active.screen) continue
                close(signal.at); active = null
            }
            UsageEvents.Event.SCREEN_NON_INTERACTIVE -> {
                if (screenOff) continue
                close(signal.at); screenOff = true
            }
            UsageEvents.Event.SCREEN_INTERACTIVE -> {
                if (!screenOff) continue
                close(signal.at); screenOff = false
            }
            UsageEvents.Event.KEYGUARD_SHOWN -> {
                if (keyguard) continue
                close(signal.at); keyguard = true
            }
            UsageEvents.Event.KEYGUARD_HIDDEN -> {
                if (!keyguard) continue
                close(signal.at); keyguard = false
            }
            UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> {
                close(signal.at); active = null; screenOff = false; keyguard = false
            }
            else -> continue
        }
        changedAt = signal.at
    }
    close(to)
}

internal class ActivityUsage(private val repository: Repository) {
    companion object {
        private const val DAY = 86_400_000L
        private const val RECORDS = "activity-usage"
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
    fun deviceId(owner: String = repository.owner): String = synchronized(prefs) {
        val key = "${key(owner)}.device"
        prefs.getString(key,null) ?: UUID.randomUUID().toString().also { prefs.edit().putString(key,it).commit() }
    }
    fun tracking(owner: String = repository.owner) = owner.isNotBlank() && prefs.getBoolean("${key(owner)}.tracking",false)
    fun syncing(owner: String = repository.owner) = owner.isNotBlank() && prefs.getBoolean("${key(owner)}.sync",false)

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
            val pausedAt = prefs.getLong("$prefix.pausedAt",0)
            if (pausedAt in 1 until now) saveSpans(owner,listOf(UsageSpan(maxOf(pausedAt,now-DAY),now,"paused",true)),now)
            setCursor(owner,now)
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
        if (tracking(owner) && hasPermission()) capture(owner,System.currentTimeMillis())
        val key=key(owner)
        prefs.edit().putBoolean("$key.sync",enabled)
            .putLong("$key.syncSince",if(enabled)System.currentTimeMillis() else Long.MAX_VALUE).apply()
        if(!enabled)repository.db.withTransaction {
            repository.db.store().pending(owner,RECORDS).forEach { repository.db.store().put(it.copy(pending=false)) }
        }
        changes.update { it+1 }
        schedule()
        register(owner)
        fetchPolicy(owner)
    }

    private fun schedule() {
        val request = PeriodicWorkRequestBuilder<ActivityUsageWorker>(15,TimeUnit.MINUTES).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("dayora-activity",ExistingPeriodicWorkPolicy.KEEP,request)
    }

    suspend fun refresh() = mutex.withLock {
        val owner = repository.owner
        if (!repository.authenticated.value || owner.isBlank()) return@withLock
        if (tracking(owner) && hasPermission()) capture(owner,System.currentTimeMillis())
        try {
            refreshPolicyLocked(owner)
            if (syncing(owner)) {
                upload(owner)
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
        }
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
            if(policyAccount==owner && policy.toString()==response.toString())return
            val changedRules=policyAccount!=owner||policy.optJSONArray("rules")?.toString()!=response.optJSONArray("rules")?.toString()
            policyAccount=owner
            policy=response
            prefs.edit().putString("${key(owner)}.policy",response.toString()).apply()
            if(changedRules)policyChanges.update { it+1 }
        }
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

    private fun excluded(owner: String, app: String) = cachedPolicy(owner).optJSONArray("exclusions")?.records()
        ?.any { it.optString("targetType")=="APP" && it.optString("target").equals(app,true) } == true

    suspend fun logBlocked(app: String, feature: BlockableFeature? = null) = mutex.withLock {
        val owner = repository.owner
        if(!repository.authenticated.value || !tracking(owner) || excluded(owner,app))return@withLock
        val event = JSONObject().put("id",UUID.randomUUID().toString()).put("kind","BLOCKED")
            .put("targetType",if(feature==null)"APP" else "FEATURE").put("target",feature?.target?:app)
            .put("startedAt",Instant.now().toString())
        if(feature!=null)event.put("application",app)
        repository.db.store().put(Record(owner,RECORDS,event.getString("id"),event.toString(),syncing(owner)))
        changes.update { it+1 }
    }

    suspend fun localHistory(): List<JSONObject> = repository.list(RECORDS).sortedByDescending { it.optString("startedAt") }

    suspend fun clearLocal() = mutex.withLock {
        val owner = repository.owner
        if(owner.isBlank())return@withLock
        repository.db.withTransaction {
            repository.db.store().deleteKind(owner,RECORDS)
            setCursor(owner,System.currentTimeMillis())
        }
        changes.update { it+1 }
    }

    private suspend fun setCursor(owner: String, time: Long) =
        repository.db.store().put(Record(owner,CURSOR,ID,JSONObject().put("at",time).toString()))

    private suspend fun capture(owner: String, to: Long) {
        val checkpoint = repository.db.store().get(owner,CURSOR,ID)?.let { JSONObject(it.json).optLong("at",to) } ?: to
        val from = maxOf(checkpoint,to-DAY)
        if(from>=to)return
        val signals = usageEvents(context,from-DAY,to) ?: return
        val spans = usageSpans(signals,from,to)
        if(owner!=repository.owner||!repository.authenticated.value)return
        saveSpans(owner,spans,to)
    }

    private suspend fun saveSpans(owner: String, spans: List<UsageSpan>, to: Long) = repository.db.withTransaction {
        for(span in spans){
            if(!span.state&&(span.target==context.packageName||excluded(owner,span.target)))continue
            val id = UUID.nameUUIDFromBytes("${span.start}|${span.end}|${span.target}|${span.state}".toByteArray()).toString()
            val event = JSONObject().put("id",id).put("kind",if(span.state)"STATE" else "USAGE")
                .put("targetType",if(span.state)"DEVICE" else "APP").put("target",span.target)
                .put("category",if(span.state)"OTHER" else category(span.target))
                .put("startedAt",Instant.ofEpochMilli(span.start).toString()).put("endedAt",Instant.ofEpochMilli(span.end).toString())
            repository.db.store().put(Record(owner,RECORDS,id,event.toString(),syncing(owner) && span.start>=prefs.getLong("${key(owner)}.syncSince",0)))
        }
        setCursor(owner,to)
    }

    private fun category(app: String): String = when(runCatching { context.packageManager.getApplicationInfo(app,0).category }.getOrNull()) {
        ApplicationInfo.CATEGORY_PRODUCTIVITY -> "WORK"
        ApplicationInfo.CATEGORY_SOCIAL -> "SOCIAL"
        ApplicationInfo.CATEGORY_GAME, ApplicationInfo.CATEGORY_VIDEO, ApplicationInfo.CATEGORY_AUDIO -> "ENTERTAINMENT"
        else -> "OTHER"
    }

    private suspend fun upload(owner: String) {
        val batch = repository.db.store().pending(owner,RECORDS).take(500)
        if(batch.isEmpty())return
        val server = cachedPolicy(owner)
        if(!server.optBoolean("syncEnabled"))register(owner)
        repository.csrf()
        check(owner==repository.owner && syncing(owner))
        val events = JSONArray(batch.map { JSONObject(it.json) })
        repository.request("POST","/api/activity/devices/${deviceId(owner)}/events",JSONObject().put("events",events).toString(),focused=true)
        repository.db.withTransaction { batch.forEach { repository.db.store().put(it.copy(pending=false)) } }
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

internal suspend fun usageEvents(context: Context, from: Long, to: Long): List<UsageSignal>? = withContext(Dispatchers.IO) {
    val manager=context.getSystemService(UsageStatsManager::class.java)
    val stream=manager.queryEvents(from,to) ?: return@withContext null
    buildList {
        val event = UsageEvents.Event()
        while(stream.getNextEvent(event)){
            add(UsageSignal(event.timeStamp,event.eventType,event.packageName.orEmpty(),event.className.orEmpty()))
        }
    }
}

class ActivityUsageWorker(context: Context, params: WorkerParameters): CoroutineWorker(context,params) {
    override suspend fun doWork(): Result {
        val repository=Repository.get(applicationContext)
        return try { repository.activityUsage.refresh();Result.success() }
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:HttpFailure){if(e.status==401)Result.success() else Result.retry()}
        catch(_:Exception){Result.retry()}
    }
}
