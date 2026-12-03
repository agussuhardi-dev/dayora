package app.dayora.android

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
import java.time.*
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

@Composable
fun PlannerScreen(r: Repository, workspaceId: String) {
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    var selected by rememberSaveable { mutableStateOf(today.toString()) }
    val day = LocalDate.parse(selected)
    val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val weekEnd = monday.plusWeeks(1)
    var weekView by rememberSaveable { mutableStateOf(false) }
    var editing by remember { mutableStateOf<JSONObject?>(null) }
    val result = workspaceResult(r, monday) {
        val from = monday.atStartOfDay(zone).toInstant()
        val to = weekEnd.atStartOfDay(zone).toInstant()
        r.getRecords("/api/calendar?from=$from&to=$to&workspaceId=$workspaceId")
    }
    val changes by r.changed.collectAsState()
    var cached by remember { mutableStateOf(emptyList<JSONObject>()) }
    var pendingDelete by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(changes) {
        cached = r.list("calendar").filter { it.field("workspaceId") == workspaceId }
        pendingDelete = r.db.store().pending(r.owner, "calendar").filter { it.deleted }.map { it.id }.toSet()
    }
    val rangeStart = (if (weekView) monday else day).atStartOfDay(zone).toInstant()
    val rangeEnd = (if (weekView) weekEnd else day.plusDays(1)).atStartOfDay(zone).toInstant()
    val pending = cached.filter { it.optBoolean("_pending") }.associateBy { it.getString("id") }
    val entries = ((result.data ?: cached).associateBy { it.getString("id") } + pending).values
        .filter { it.getString("id") !in pendingDelete && Instant.parse(it.getString("startsAt")) < rangeEnd && Instant.parse(it.getString("endsAt")) > rangeStart }
        .sortedBy { Instant.parse(it.getString("startsAt")) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_workspace, "Planner", "See scheduled events and protect time for tasks.") {
                FilledTonalIconButton({ editing = JSONObject() }) { Icon(Icons.Filled.Add, "New calendar item") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!weekView, { weekView = false }, { Text("Day") })
                FilterChip(weekView, { weekView = true }, { Text("Week") })
                TextButton({ selected = today.toString() }) { Text("Today") }
                IconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh planner") }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton({ selected = (if (weekView) day.minusWeeks(1) else day.minusDays(1)).toString() }) {
                    Icon(Icons.Filled.ChevronLeft, "Previous period")
                }
                if (weekView) Text("${monday.format(DateTimeFormatter.ofPattern("d MMM"))} – ${weekEnd.minusDays(1).format(DateTimeFormatter.ofPattern("d MMM"))}")
                else DateField("Selected date", selected, { selected = it }, Modifier.weight(1f))
                IconButton({ selected = (if (weekView) day.plusWeeks(1) else day.plusDays(1)).toString() }) {
                    Icon(Icons.Filled.ChevronRight, "Next period")
                }
            }
        }
        item { WorkspaceStatus(result) }
        if (entries.isEmpty() && !result.loading) item {
            GlassCard(Modifier.fillMaxWidth(), hero = true) {
                Text("No events scheduled", style = MaterialTheme.typography.titleMedium)
                TextButton({ editing = JSONObject() }) { Text("Schedule an event or time block") }
            }
        }
        items(entries, key = { it.getString("id") }) { event ->
            val timeBlock = event.field("kind") == "TIME_BLOCK"
            val start = Instant.parse(event.getString("startsAt")).atZone(zone).format(DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm"))
            val end = Instant.parse(event.getString("endsAt")).atZone(zone).format(DateTimeFormatter.ofPattern("HH:mm"))
            FeatureRow(
                if (timeBlock) Icons.Filled.EventBusy else Icons.Filled.Event,
                event.field("title"), "$start–$end · ${if (timeBlock) "Time block" else "Event"}"
            ) { editing = event }
        }
    }
    editing?.let { event -> PlannerEditor(r, workspaceId, day, event) { editing = null } }
}

@Composable
private fun PlannerEditor(r: Repository, workspaceId: String, day: LocalDate, event: JSONObject, close: () -> Unit) {
    val zone = ZoneId.systemDefault()
    val action = rememberPageAction()
    val existing = event.has("id")
    val now = remember { if (day == LocalDate.now(zone)) LocalDateTime.now(zone).truncatedTo(ChronoUnit.MINUTES) else day.atTime(9, 0) }
    var title by rememberSaveable { mutableStateOf(event.field("title")) }
    var from by rememberSaveable { mutableStateOf(event.field("startsAt").takeIf(String::isNotBlank)?.let { Instant.parse(it).atZone(zone).toLocalDateTime().toString().take(16) } ?: now.toString()) }
    var to by rememberSaveable { mutableStateOf(event.field("endsAt").takeIf(String::isNotBlank)?.let { Instant.parse(it).atZone(zone).toLocalDateTime().toString().take(16) } ?: now.plusHours(1).toString()) }
    var block by rememberSaveable { mutableStateOf(event.field("kind") == "TIME_BLOCK") }
    var taskId by rememberSaveable { mutableStateOf(event.field("taskId")) }
    var projectId by rememberSaveable { mutableStateOf(event.field("projectId")) }
    var delete by remember { mutableStateOf(false) }
    val projects = workspaceResult(r) { r.getRecords("/api/workspaces/$workspaceId/projects").filter { !it.optBoolean("archived") || it.field("id") == projectId } }
    var tasks by remember { mutableStateOf(emptyList<JSONObject>()) }
    LaunchedEffect(workspaceId) { tasks = r.list("tasks").filter { it.field("workspaceId") == workspaceId && !it.optBoolean("_pending") } }
    FeatureSheet(if (existing) "Edit calendar item" else "New calendar item", action, close) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!block, { block = false }, { Text("Event") })
            FilterChip(block, { block = true }, { Text("Time block") })
        }
        OutlinedTextField(title, { title = it.take(240) }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
        LocalTimestampFields("Start", from, { from = it })
        LocalTimestampFields("End", to, { to = it })
        RecordPicker("Task (optional)", tasks, taskId, { taskId = it }, "title")
        RecordPicker("Project (optional)", projects.data.orEmpty(), projectId, { projectId = it }, "name")
        Button({
            action.run {
                val start = parseLocalTimestamp(from, zone)
                val end = parseLocalTimestamp(to, zone)
                require(end > start) { "End time must be after start time." }
                val payload = JSONObject(event.toString()).put("title", title.trim()).put("kind", if (block) "TIME_BLOCK" else "EVENT")
                    .put("startsAt", start.toString()).put("endsAt", end.toString()).put("timezone", zone.id).put("workspaceId", workspaceId)
                    .put("taskId", taskId.ifBlank { null } ?: JSONObject.NULL).put("projectId", projectId.ifBlank { null } ?: JSONObject.NULL)
                r.edit("calendar", payload)
                playDayoraSound(r.context, R.raw.dayora_confirm)
                close()
            }
        }, enabled = title.isNotBlank() && !action.busy && !event.optBoolean("_pending"), modifier = Modifier.fillMaxWidth()) {
            Text(if (existing) "Save calendar item" else "Schedule")
        }
        if (existing) TextButton({ delete = true }, enabled = !action.busy && !event.optBoolean("_pending")) {
            Text("Delete calendar item", color = MaterialTheme.colorScheme.error)
        }
    }
    if (delete) DeleteConfirmation(title, action.busy, { delete = false }) {
        action.run { r.edit("calendar", event, delete = true); close() }
    }
}
