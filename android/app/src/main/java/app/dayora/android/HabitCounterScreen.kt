package app.dayora.android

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
    val current = counter.data?.optJSONObject("current")
    val latest = counter.data?.optJSONObject("latest")
    val startedAt = current?.let { Instant.parse(it.getString("startedAt")) }
    var now by remember { mutableStateOf(Instant.now()) }
    LaunchedEffect(counter.data) {
        val serverMillis = counter.data?.optLong("epochMillis") ?: return@LaunchedEffect
        val offset = serverMillis - System.currentTimeMillis()
        now = Instant.ofEpochMilli(System.currentTimeMillis() + offset)
        while (startedAt != null) {
            delay(1000)
            now = Instant.ofEpochMilli(System.currentTimeMillis() + offset)
        }
    }

    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        GlassCard(Modifier.fillMaxWidth(), hero = true) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Habit Counter", style = MaterialTheme.typography.titleLarge)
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
                        r.workspaceMutation("POST", "/api/habit-counter", JSONObject().put("habitId", selected))
                        r.refreshFocus()
                    }
                }, enabled = !action.busy && !counter.loading && habits.data.orEmpty().any { it.getString("id") == selected }) {
                    Icon(Icons.Filled.PlayArrow, null)
                    Text("Play")
                }
            } else {
                Button({
                    action.run { r.workspaceMutation("POST", "/api/habit-counter/${current.getString("id")}/finish", JSONObject()) }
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
                Text(if (latest.optBoolean("counted")) "Recorded automatically" else "Too short to record")
            }
        }
        WorkspaceStatus(counter, action)
        if (habits.error.isNotBlank()) WorkspaceStatus(habits)
    }
}
