package dev.agussuhardi.dayora

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

class WatchStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("wear", Context.MODE_PRIVATE)

    companion object {
        private val stateLock = Any()
        private val sendLock = Mutex()
        private val stateRevision = MutableStateFlow(0L)
        val changes: StateFlow<Long> = stateRevision.asStateFlow()

        private const val RETRY_MS = 4_000L
        private const val SERVER_OFFSET = "serverOffsetMs"
        private const val MAX_FOCUS_QUEUE = 100
        private const val MAX_SLEEP_QUEUE = 50
        private const val MAX_ACTIVITY_QUEUE = 200
    }

    fun read(): JSONObject = synchronized(stateLock) {
        JSONObject(prefs.getString("state", "{}") ?: "{}")
    }

    private fun save(state: JSONObject) {
        state.remove("history")
        val visibleError = state.optString("commandError").ifEmpty { state.optString("syncError") }
        if (visibleError.isEmpty()) state.remove("error") else state.put("error", visibleError)
        check(prefs.edit().putString("state", state.toString()).commit())
        stateRevision.value++
    }

    fun update(block: (JSONObject) -> Unit): JSONObject = synchronized(stateLock) {
        read().also { block(it); save(it) }
    }

    fun elapsed(session: JSONObject, nowMillis: Long = System.currentTimeMillis()): Long =
        sessionElapsedSeconds(session, nowMillis, prefs.getLong(SERVER_OFFSET, 0L))

    fun pendingActivityCount(state: JSONObject = read()): Int =
        (state.optJSONArray("activityQueue")?.length() ?: 0) +
            (state.optJSONArray("sleepQueue")?.length() ?: 0)

    fun hasPendingWork(state: JSONObject = read()): Boolean {
        if (!state.optBoolean("paired")) return state.has("token")
        val queue = state.optJSONArray("queue")
        val hasFocus = (queue?.length() ?: 0) > 0 && state.optString("commandError").isEmpty()
        return hasFocus || pendingActivityCount(state) > 0
    }

    fun action(action: String): JSONObject = update { state ->
        require(state.optBoolean("paired")) { "Pair using phone Settings first" }
        val account = state.optString("account")
        require(account.isNotEmpty()) { "Missing paired account; pair again" }
        require(state.optString("commandError").isEmpty()) { "Retry or discard the failed change first" }
        val queue = state.optJSONArray("queue") ?: JSONArray()
        require(queue.length() < MAX_FOCUS_QUEUE) { "Outbox full; reconnect phone" }

        val current = state.optJSONObject("session")
        val operationId = UUID.randomUUID().toString()
        val operation = JSONObject()
            .put("operationId", operationId)
            .put("account", account)
            .put("action", action)

        val nowServerMs = System.currentTimeMillis() + prefs.getLong(SERVER_OFFSET, 0L)
        val next = when (action) {
            "start" -> {
                require(current == null || current.optString("state") !in setOf("RUNNING", "PAUSED")) {
                    "Session already active"
                }
                val mode = effectiveMode(state)
                val focusMinutes = state.optInt("focusMinutes", DEFAULT_FOCUS_MINUTES).coerceIn(1, 240)
                val shortBreakMinutes = state.optInt("shortBreakMinutes", DEFAULT_SHORT_BREAK_MINUTES).coerceIn(1, 240)
                val longBreakMinutes = state.optInt("longBreakMinutes", DEFAULT_LONG_BREAK_MINUTES).coerceIn(1, 240)
                val localId = "local:$operationId"
                operation.put("localId", localId)
                    .put("mode", mode)
                    .put("focusMinutes", focusMinutes)
                    .put("shortBreakMinutes", shortBreakMinutes)
                    .put("longBreakMinutes", longBreakMinutes)
                val duration = effectiveDurationSeconds(state, mode)
                JSONObject()
                    .put("id", localId)
                    .put("state", "RUNNING")
                    .put("mode", mode)
                    .put("phase", "FOCUS")
                    .put("durationSeconds", duration)
                    .put("activeDurationSeconds", 0)
                    .put("runningSince", Instant.ofEpochMilli(nowServerMs).toString())
            }
            "pause" -> transition(current, setOf("RUNNING"), "PAUSED", operation, nowServerMs)
            "resume" -> transition(current, setOf("PAUSED"), "RUNNING", operation, nowServerMs)
            "complete" -> transition(current, setOf("RUNNING", "PAUSED"), "COMPLETED", operation, nowServerMs)
            "cancel" -> transition(current, setOf("RUNNING", "PAUSED"), "CANCELLED", operation, nowServerMs)
            else -> error("Invalid action: $action")
        }
        queue.put(operation)
        state.put("queue", queue).put("session", next).remove("commandError")
    }

    private fun transition(
        current: JSONObject?,
        expected: Set<String>,
        next: String,
        operation: JSONObject,
        nowServerMs: Long,
    ): JSONObject {
        require(current != null && current.optString("state") in expected) { "Invalid session transition" }
        operation.put("sessionId", current.getString("id"))
        val updatedElapsed = elapsed(current)
        return JSONObject(current.toString())
            .put("activeDurationSeconds", updatedElapsed)
            .put("state", next)
            .put("runningSince", if (next == "RUNNING") Instant.ofEpochMilli(nowServerMs).toString() else JSONObject.NULL)
    }

    suspend fun flush(context: Context, onlyPending: Boolean = false) = sendLock.withLock {
        val state = read()
        if (!state.optBoolean("paired") && !state.has("token")) {
            if (onlyPending || state.optBoolean("revoked")) return@withLock
        }

        var node = state.optString("node")
        if (node.isEmpty()) {
            node = runCatching { Wearable.getNodeClient(context).connectedNodes.await() }
                .getOrDefault(emptySet()).firstOrNull()?.id.orEmpty()
            if (node.isEmpty()) {
                Log.w("DayoraWear", "Sync skipped: no phone node")
                return@withLock
            }
        }

        val queue = state.optJSONArray("queue") ?: JSONArray()
        val now = System.currentTimeMillis()
        val head = queue.optJSONObject(0)
        val activityQueue = state.optJSONArray("activityQueue") ?: JSONArray()
        val activityHead = activityQueue.optJSONObject(0)
        val sleepQueue = state.optJSONArray("sleepQueue") ?: JSONArray()
        val sleepHead = sleepQueue.optJSONObject(0)
        val canSendHead = head != null && state.optString("commandError").isEmpty() &&
            (state.optString("sendingOperationId") != head.optString("operationId") ||
                now - state.optLong("sendingAt") >= RETRY_MS)

        val path = when {
            !state.optBoolean("paired") && state.has("token") -> "/dayora/pair/claim"
            !state.optBoolean("paired") -> "/dayora/hello"
            canSendHead -> "/dayora/focus"
            activityHead != null -> "/dayora/activity"
            sleepHead != null -> "/dayora/sleep"
            onlyPending -> return@withLock
            else -> "/dayora/sync"
        }

        val account = state.optString("account")
        val payload = when (path) {
            "/dayora/pair/claim" -> JSONObject()
                .put("account", account)
                .put("token", state.getString("token"))
            "/dayora/focus" -> JSONObject(head.toString()).apply { remove("localId") }
            "/dayora/activity" -> JSONObject()
                .put("account", account)
                .put("event", JSONObject(activityHead.toString()))
            "/dayora/sleep" -> JSONObject(sleepHead.toString()).apply {
                if (optString("account").isEmpty() && account.isNotEmpty()) put("account", account)
            }
            "/dayora/hello" -> JSONObject()
            else -> JSONObject().put("account", account)
        }

        if (path == "/dayora/focus") {
            update {
                it.put("sendingOperationId", head!!.getString("operationId"))
                    .put("sendingAt", now)
            }
        }

        repeat(2) { attempt ->
            update { it.put("node", node) }
            try {
                val result = Wearable.getMessageClient(context)
                    .sendMessage(node, path, payload.toString().toByteArray()).await()
                check(result != 0) { "No recipients for $node" }
                return@withLock
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                update {
                    it.remove("node")
                    it.remove("sendingOperationId")
                    it.remove("sendingAt")
                }
                if (attempt == 1) throw e
                node = Wearable.getNodeClient(context).connectedNodes.await().firstOrNull()?.id.orEmpty()
                if (node.isEmpty()) return@withLock
            }
        }
    }

    suspend fun requestPairing(context: Context) {
        update {
            it.remove("revoked")
            it.remove("syncError")
        }
        flush(context, onlyPending = false)
    }

    fun retryPending() = update {
        it.remove("commandError")
        it.remove("syncError")
        it.remove("sendingOperationId")
        it.remove("sendingAt")
    }

    fun enqueueActivity(
        target: String,
        label: String,
        category: String,
        startedAt: String,
        endedAt: String,
        eventId: String = UUID.randomUUID().toString(),
    ) = update { state ->
        val queue = state.optJSONArray("activityQueue") ?: JSONArray()
        val duplicate = (0 until queue.length()).any { queue.getJSONObject(it).optString("id") == eventId }
        if (!duplicate) {
            while (queue.length() >= MAX_ACTIVITY_QUEUE) queue.remove(0)
            queue.put(
                JSONObject()
                    .put("id", eventId)
                    .put("kind", "USAGE")
                    .put("targetType", "ACTIVITY")
                    .put("target", target)
                    .put("appName", label)
                    .put("category", category)
                    .put("startedAt", startedAt)
                    .put("endedAt", endedAt)
            )
        }
        state.put("activityQueue", queue)
    }

    fun enqueueSleep(startedAt: String, endedAt: String, recordId: String = UUID.randomUUID().toString()) = update { state ->
        val queue = state.optJSONArray("sleepQueue") ?: JSONArray()
        val duplicate = (0 until queue.length()).any { queue.getJSONObject(it).optString("recordId") == recordId }
        if (!duplicate) {
            while (queue.length() >= MAX_SLEEP_QUEUE) queue.remove(0)
            queue.put(
                JSONObject()
                    .put("account", state.optString("account"))
                    .put("recordId", recordId)
                    .put("startedAt", startedAt)
                    .put("endedAt", endedAt)
            )
        }
        state.put("sleepQueue", queue)
    }

    fun forget(): JSONObject = synchronized(stateLock) {
        check(prefs.edit().remove(SERVER_OFFSET).putString("state", JSONObject().put("revoked", true).toString()).commit())
        stateRevision.value++
        read()
    }

    suspend fun forgetAndNotify(context: Context) {
        val current = read()
        val account = current.optString("account")
        var node = current.optString("node")
        forget()
        if (account.isNotEmpty()) {
            runCatching {
                if (node.isEmpty()) {
                    node = Wearable.getNodeClient(context).connectedNodes.await().firstOrNull()?.id.orEmpty()
                }
                if (node.isNotEmpty()) {
                    Wearable.getMessageClient(context)
                        .sendMessage(node, "/dayora/forget", JSONObject().put("account", account).toString().toByteArray())
                        .await()
                }
            }.onFailure { Log.w("DayoraWear", "Could not notify phone of forget", it) }
        }
    }

    fun discardPending() = update { state ->
        state.put("queue", JSONArray()).remove("commandError")
        state.remove("sendingOperationId")
        state.remove("sendingAt")
        val confirmed = state.optJSONObject("serverSession")
        if (confirmed == null) state.remove("session") else state.put("session", JSONObject(confirmed.toString()))
    }

    fun receive(node: String, path: String, data: ByteArray) = update { state ->
        require(data.size <= 65_536)
        val value = if (data.isEmpty()) JSONObject() else JSONObject(String(data))
        if (path == "/dayora/pair") {
            state.put("node", node)
                .put("account", value.getString("account"))
                .put("token", value.getString("token"))
                .put("paired", false)
            state.put("queue", JSONArray())
            state.remove("revoked")
            state.remove("session")
            state.remove("serverSession")
            prefs.edit().remove(SERVER_OFFSET).commit()
            state.remove("commandError")
            state.remove("syncError")
            state.remove("sendingOperationId")
            state.remove("sendingAt")
            return@update
        }
        if (path == "/dayora/revoked" && state.optString("node").isEmpty()) {
            state.put("paired", false).put("revoked", true).remove("token")
            return@update
        }
        require(node == state.optString("node")) { "Unexpected source node" }
        if (path == "/dayora/revoked") {
            val hasPending = (state.optJSONArray("queue")?.length() ?: 0) > 0
            state.put("paired", false)
                .put("revoked", true)
                .put("syncError", if (hasPending) "Pairing revoked; pending edits retained" else "Unpaired from phone")
                .remove("token")
            state.remove("sendingOperationId")
            state.remove("sendingAt")
            return@update
        }
        require(value.optString("account") == state.optString("account")) { "Account mismatch" }
        when (path) {
            "/dayora/paired" -> {
                state.put("paired", true)
                state.remove("token")
                state.remove("revoked")
                state.remove("syncError")
            }
            "/dayora/error" -> {
                val operationId = value.optString("operationId")
                val headId = state.optJSONArray("queue")?.optJSONObject(0)?.optString("operationId")
                if (operationId.isNotEmpty() && operationId == headId) {
                    state.put("commandError", value.optString("message", "Command failed; edits retained"))
                } else if (operationId.isEmpty()) {
                    state.put("syncError", value.optString("message", "Sync failed"))
                }
            }
            "/dayora/state" -> {
                if (value.has("serverNow")) {
                    prefs.edit().putLong(SERVER_OFFSET, value.getLong("serverNow") - System.currentTimeMillis()).commit()
                }
                if (value.has("completedToday")) state.put("completedToday", value.getInt("completedToday"))
                value.optJSONObject("pomodoro")?.let { settings ->
                    for (key in listOf("mode", "focusMinutes", "shortBreakMinutes", "longBreakMinutes")) {
                        if (settings.has(key)) state.put(key, settings.get(key))
                    }
                }
                val server = value.optJSONObject("session")
                if (server == null) state.remove("serverSession") else state.put("serverSession", JSONObject(server.toString()))
                if ((state.optJSONArray("queue")?.length() ?: 0) == 0) {
                    if (server == null) state.remove("session") else state.put("session", JSONObject(server.toString()))
                }
                state.remove("syncError")
            }
            "/dayora/ack" -> acknowledge(state, value)
            "/dayora/activity/ack" -> {
                val queue = state.optJSONArray("activityQueue") ?: JSONArray()
                if (queue.length() > 0 && queue.getJSONObject(0).optString("id") == value.optString("eventId")) {
                    queue.remove(0)
                }
                state.put("activityQueue", queue)
                state.remove("syncError")
            }
            "/dayora/sleep/ack" -> {
                val queue = state.optJSONArray("sleepQueue") ?: JSONArray()
                if (queue.length() > 0 && queue.getJSONObject(0).optString("recordId") == value.optString("recordId")) {
                    queue.remove(0)
                }
                state.put("sleepQueue", queue)
                state.remove("syncError")
            }
        }
    }

    private fun acknowledge(state: JSONObject, value: JSONObject) {
        val queue = state.optJSONArray("queue") ?: JSONArray()
        if (queue.length() == 0) return
        val head = queue.getJSONObject(0)
        if (head.optString("operationId") != value.optString("operationId")) return
        val acknowledged = value.optJSONObject("session")
        val localId = head.optString("localId")
        val serverId = acknowledged?.optString("id").orEmpty()
        queue.remove(0)
        if (localId.isNotEmpty() && serverId.isNotEmpty()) {
            for (i in 0 until queue.length()) {
                if (queue.getJSONObject(i).optString("sessionId") == localId) {
                    queue.getJSONObject(i).put("sessionId", serverId)
                }
            }
            state.optJSONObject("session")?.takeIf { it.optString("id") == localId }?.put("id", serverId)
        }
        state.put("queue", queue).remove("commandError")
        state.remove("sendingOperationId")
        state.remove("sendingAt")
        if (acknowledged != null) state.put("serverSession", JSONObject(acknowledged.toString()))
        if (queue.length() == 0) {
            if (acknowledged == null) state.remove("session") else state.put("session", JSONObject(acknowledged.toString()))
        }
    }
}
