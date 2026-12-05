package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.time.Duration
import java.time.Instant

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HabitCounterScreen(
    r: Repository, counter: WorkspaceResult<JSONObject>, manageHabits: () -> Unit, modifier: Modifier = Modifier
) {
    val habits = workspaceResult(r) { r.getRecords("/api/habits").filter { !it.optBoolean("archived") } }
    val action = rememberPageAction()
    var selected by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<Triple<String, String, JSONObject>?>(null) }
    suspend fun startHabit(id: String) {
        r.workspaceMutation("POST", "/api/habit-counter", JSONObject().put("habitId", id))
        r.refreshFocus()
    }
    val current = counter.data?.optJSONObject("current")
    val latest = counter.data?.optJSONObject("latest")
    var previousId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(current?.field("id"), latest?.field("id")) {
        val id = current?.field("id")
        if (id != null || previousId != null) {
            pending = null
            selected = ""
        }
        previousId = id
    }
    val startedAt = current?.let { Instant.parse(it.getString("startedAt")) }
    val goalAlarmAt = current?.field("goalAlarmAt")?.takeIf(String::isNotBlank)?.let(Instant::parse)
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(counter.data) {
        val serverMillis = counter.data?.optLong("epochMillis") ?: return@LaunchedEffect
        val offset = serverMillis - System.currentTimeMillis()
        now = Instant.ofEpochMilli(System.currentTimeMillis() + offset)
        var checkedAlarm = false
        while (current != null) {
            if (!checkedAlarm && goalAlarmAt != null && now >= goalAlarmAt) {
                checkedAlarm = true
                if (Duration.between(goalAlarmAt, now) <= Duration.ofMinutes(5) && r.authenticated.value) {
                    HabitReminderNotifications.postGoalReached(r.context, current.field("id"), current.field("name"))
                }
            }
            delay(1000)
            now = Instant.ofEpochMilli(System.currentTimeMillis() + offset)
        }
    }

    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassCard(Modifier.fillMaxWidth(), hero = true) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Habit", style = MaterialTheme.typography.titleLarge)
                TextButton(manageHabits) { Text("Manage habits") }
            }
            Text(current?.optString("name") ?: "Choose a habit to start timing.")
            Text(formatFocusCounter(startedAt?.let { Duration.between(it, now).seconds.coerceAtLeast(0) } ?: 0L, true),
                style = MaterialTheme.typography.displaySmall)
            if (current == null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    habits.data.orEmpty().forEach { habit ->
                        val id = habit.getString("id")
                        FilterChip(selected == id, { selected = id }, { Text(listOf(habit.field("emoji"), habit.getString("name")).filter(String::isNotBlank).joinToString(" ")) })
                    }
                }
                if (habits.data?.isEmpty() == true) Text("Add a habit to use the counter.")
                Button({
                    action.run {
                        val habit = habits.data.orEmpty().firstOrNull { it.field("id") == selected } ?: return@run
                        val focus = r.getRecord("/api/focus/status").optJSONObject("current")
                        if (focus?.field("state") == "RUNNING") {
                            pending = Triple(habit.field("id"), habit.field("name"), focus)
                        } else startHabit(habit.field("id"))
                    }
                }, enabled = !action.busy && !counter.loading && habits.data.orEmpty().any { it.getString("id") == selected }) {
                    Icon(Icons.Filled.PlayArrow, null)
                    Text("Play")
                }
            } else {
                if (goalAlarmAt != null) {
                    val remaining = Duration.between(now, goalAlarmAt)
                    Text(if (now >= goalAlarmAt) "Time target reached"
                        else "${formatFocusCounter(remaining.toSeconds() + 1, true)} until the time target",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                }
                Button({
                    action.run {
                        r.workspaceMutation("POST", "/api/habit-counter/${current.getString("id")}/finish", JSONObject())
                        r.refreshFocus()
                    }
                }, enabled = !action.busy) {
                    Icon(Icons.Filled.Stop, null)
                    Text("Finish")
                }
                val qualifies = startedAt != null && now.isAfter(startedAt.plusSeconds(180))
                Text(if (qualifies) "This session will count when you finish." else "Sessions longer than 3 minutes count automatically.",
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (current == null && latest != null) {
            val duration = Duration.between(Instant.parse(latest.getString("startedAt")), Instant.parse(latest.getString("endedAt"))).seconds
            GlassCard(Modifier.fillMaxWidth()) {
                Text(latest.getString("name"), style = MaterialTheme.typography.titleMedium)
                Text("${formatFocusCounter(duration, true)} · ${latest.getString("date")}")
                Text(when {
                    latest.field("source") == "ANDROID_SLEEP_ESTIMATE" -> "Estimated from Android screen inactivity"
                    latest.optBoolean("counted") -> "Recorded automatically"
                    else -> "Too short to record"
                })
            }
        }
        WorkspaceStatus(counter, action)
        if (habits.error.isNotBlank()) WorkspaceStatus(habits)
    }
    pending?.let { (habitId, name, focus) ->
        SessionConfirmationDialog(
            "Switch to Habit?", "Your Focus timer will pause when this habit starts.",
            "Start habit", "Keep focusing", onDismiss = { pending = null },
            onConfirm = {
                pending = null
                action.run {
                    val latestFocus = r.getRecord("/api/focus/status").optJSONObject("current")
                    check(latestFocus?.field("state") != "RUNNING" || latestFocus.field("id") == focus.field("id")) {
                        "The active Focus session changed. Press Play to review the switch again."
                    }
                    startHabit(habitId)
                }
            },
            transition = (if (focus.field("mode") == "POMODORO") "Pomodoro" else "Count Up") to name,
        )
    }
}
