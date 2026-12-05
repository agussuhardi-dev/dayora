package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private val entryFormat = DateTimeFormatter.ofPattern("d MMM · HH:mm")

private fun minutesLabel(seconds: Long): String {
    val minutes = seconds.coerceAtLeast(0) / 60
    return when {
        seconds in 1..59 -> "<1 min"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

@Composable
internal fun TimeEntriesScreen(r: Repository, workspaceId: String) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val route = "/api/time-entries"
    var range by rememberSaveable { mutableIntStateOf(7) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    val result = workspaceResult(r, range) {
        val from = today.minusDays(range - 1L).atStartOfDay(zone).toInstant()
        val to = today.plusDays(1).atStartOfDay(zone).toInstant()
        r.getRecords("$route?workspaceId=$workspaceId&from=$from&to=$to").asReversed()
    }
    val changes by r.changed.collectAsState()
    var tasks by remember { mutableStateOf(emptyList<JSONObject>()) }
    LaunchedEffect(changes) { tasks = r.list("tasks").filter { it.field("workspaceId") == workspaceId } }
    val taskNames = tasks.associate { it.field("id") to it.field("title") }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.session_hourglass_poster, "Time entries", "Review Focus activity and log time manually.") {
                FilledTonalIconButton({ editing = JSONObject() }) { Icon(Icons.Filled.Add, "Log time") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(7, 30, 90).forEach { days -> FilterChip(range == days, { range = days }, { Text("$days days") }) }
                IconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh time entries") }
            }
        }
        item { WorkspaceStatus(result) }
        if (result.data?.isEmpty() == true) item {
            GlassCard(Modifier.fillMaxWidth()) { Text("No time entries for this period.") }
        }
        items(result.data.orEmpty(), key = { it.getString("id") }) { entry ->
            val manual = entry.field("source") == "MANUAL"
            val name = taskNames[entry.field("taskId")] ?: if (manual) "Manual entry" else "Focus session"
            val date = Instant.parse(entry.getString("startedAt")).atZone(zone).format(entryFormat)
            if (manual) FeatureRow(Icons.Filled.EditCalendar, name, "$date · ${minutesLabel(entry.optLong("durationSeconds"))}") { editing = entry }
            else ListItem(
                headlineContent = { Text(name) },
                supportingContent = { Text("$date · ${minutesLabel(entry.optLong("durationSeconds"))} · Focus") },
                leadingContent = { Icon(Icons.Filled.Timer, null, tint = MaterialTheme.colorScheme.primary) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            )
        }
    }
    editing?.let { entry -> TimeEntryEditor(r, workspaceId, route, entry, tasks) { editing = null } }
}

@Composable
private fun TimeEntryEditor(r: Repository, workspaceId: String, collection: String, entry: JSONObject, tasks: List<JSONObject>, close: () -> Unit) {
    val existing = entry.has("id")
    val action = rememberPageAction()
    val zone = ZoneId.systemDefault()
    val now = remember { LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES) }
    var start by rememberSaveable { mutableStateOf(entry.field("startedAt").takeIf(String::isNotBlank)?.let { Instant.parse(it).atZone(zone).toLocalDateTime().toString().take(16) } ?: now.minusMinutes(30).toString()) }
    var end by rememberSaveable { mutableStateOf(entry.field("endedAt").takeIf(String::isNotBlank)?.let { Instant.parse(it).atZone(zone).toLocalDateTime().toString().take(16) } ?: now.toString()) }
    var taskId by rememberSaveable { mutableStateOf(entry.field("taskId")) }
    var confirmDelete by remember { mutableStateOf(false) }
    FeatureSheet(if (existing) "Edit time entry" else "Log time", action, close) {
        LocalTimestampFields("Start", start, { start = it })
        LocalTimestampFields("End", end, { end = it })
        Text(zone.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        RecordPicker("Task (optional)", tasks, taskId, { taskId = it }, "title")
        Button({
            action.run {
                val from = parseLocalTimestamp(start, zone)
                val to = parseLocalTimestamp(end, zone)
                require(to > from) { "End time must be after start time." }
                val payload = JSONObject().put("workspaceId", workspaceId).put("taskId", taskId.ifBlank { null } ?: JSONObject.NULL)
                    .put("startedAt", from.toString()).put("endedAt", to.toString())
                r.workspaceMutation(if (existing) "PUT" else "POST", if (existing) entry.recordPath(collection) else collection, payload)
                playDayoraSound(r.context, R.raw.dayora_confirm)
                close()
            }
        }, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) { Text("Save time entry") }
        if (existing) TextButton({ confirmDelete = true }, enabled = !action.busy) { Text("Delete entry", color = MaterialTheme.colorScheme.error) }
    }
    if (confirmDelete) DeleteConfirmation("this time entry", action.busy, { confirmDelete = false }) {
        action.run { r.workspaceMutation("DELETE", entry.recordPath(collection)); close() }
    }
}
