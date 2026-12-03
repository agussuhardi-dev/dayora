package app.dayora.android

import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private data class Report(val summary: JSONObject, val days: List<JSONObject>)
private val entryFormat = DateTimeFormatter.ofPattern("d MMM · HH:mm")

private fun minutesLabel(seconds: Long): String {
    val minutes = seconds.coerceAtLeast(0) / 60
    return when {
        seconds in 1..59 -> "<1 min"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h ${minutes % 60} min"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnalyticsScreen(r: Repository, workspaceId: String, openEntries: () -> Unit) {
    val today = LocalDate.now()
    var fromInput by rememberSaveable { mutableStateOf(today.minusDays(6).toString()) }
    var toInput by rememberSaveable { mutableStateOf(today.toString()) }
    var zoneInput by rememberSaveable { mutableStateOf(ZoneId.systemDefault().id) }
    var from by rememberSaveable { mutableStateOf(fromInput) }
    var to by rememberSaveable { mutableStateOf(toInput) }
    var zone by rememberSaveable { mutableStateOf(zoneInput) }
    var rangeError by remember { mutableStateOf("") }
    val result = workspaceResult(r, Triple(from, to, zone)) {
        val query = "from=$from&to=$to&timezone=${queryValue(zone)}&workspaceId=$workspaceId"
        coroutineScope {
            val summary = async { r.getRecord("/api/analytics/summary?$query") }
            val daily = async { r.getRecords("/api/analytics/daily?$query") }
            Report(summary.await(), daily.await())
        }
    }
    val report = result.data
    val maxSeconds = report?.days?.maxOfOrNull { it.optLong("focusSeconds") + it.optLong("manualSeconds") }?.coerceAtLeast(1) ?: 1
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_morning, "Analytics", "Focus, hours logged, tasks, and habits.") {
                FilledTonalIconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh analytics") }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(7, 30).forEach { length ->
                    val start = today.minusDays(length - 1L).toString()
                    FilterChip(from == start && to == today.toString(), {
                        fromInput = start; toInput = today.toString(); from = fromInput; to = toInput; rangeError = ""
                    }, { Text("$length days") })
                }
                TextButton(openEntries) { Text("Time entries") }
            }
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (maxWidth < 296.dp || LocalDensity.current.fontScale > 1.15f) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            DateField("From", fromInput, { fromInput = it }, Modifier.fillMaxWidth())
                            DateField("To", toInput, { toInput = it }, Modifier.fillMaxWidth())
                        }
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DateField("From", fromInput, { fromInput = it }, Modifier.weight(1f))
                            DateField("To", toInput, { toInput = it }, Modifier.weight(1f))
                        }
                    }
                }
                OutlinedTextField(zoneInput, { zoneInput = it }, Modifier.fillMaxWidth(), label = { Text("Report time zone") }, singleLine = true)
                if (rangeError.isNotBlank()) Text(rangeError, color = MaterialTheme.colorScheme.error)
                FilledTonalButton({
                    try {
                        val start = LocalDate.parse(fromInput)
                        val end = LocalDate.parse(toInput)
                        require(ChronoUnit.DAYS.between(start, end) in 0..365)
                        val timezone = ZoneId.of(zoneInput.trim()).id
                        from = start.toString(); to = end.toString(); zone = timezone; rangeError = ""
                    } catch (_: Exception) { rangeError = "Choose a date range up to one year and a valid time zone." }
                }) { Text("Apply range") }
            }
        }
        item { WorkspaceStatus(result) }
        if (report != null) {
            item {
                val summary = report.summary
                GlassCard(Modifier.fillMaxWidth(), hero = true) {
                    Text("Activity summary", style = MaterialTheme.typography.titleLarge)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Metric(minutesLabel(summary.optLong("focusSeconds")), "Focus time", Modifier.weight(1f))
                        Metric(minutesLabel(summary.optLong("manualSeconds")), "Manual time", Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Metric(summary.optInt("completedSessions").toString(), "Sessions", Modifier.weight(1f))
                        Metric(summary.optInt("completedTasks").toString(), "Tasks", Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Metric(minutesLabel(summary.optLong("habitSeconds")), "Habit time · account", Modifier.weight(1f))
                        Metric(summary.optInt("completedHabits").toString(), "Habit check-ins · account", Modifier.weight(1f))
                    }
                }
            }
            item { Text("Daily activity", style = MaterialTheme.typography.titleLarge) }
            items(report.days.asReversed(), key = { it.getString("date") }) { day ->
                val focus = day.optLong("focusSeconds")
                val manual = day.optLong("manualSeconds")
                val progress by animateFloatAsState(((focus + manual).toFloat() / maxSeconds).coerceIn(0f, 1f), label = "daily activity")
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(LocalDate.parse(day.getString("date")).format(DateTimeFormatter.ofPattern("EEE, d MMM")), style = MaterialTheme.typography.titleMedium)
                        LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                        Text("Focus ${minutesLabel(focus)} · Manual ${minutesLabel(manual)}", style = MaterialTheme.typography.bodyMedium)
                        Text("Habit ${minutesLabel(day.optLong("habitSeconds"))} · ${day.optInt("completedHabits")} check-ins", style = MaterialTheme.typography.bodySmall)
                        Text("${day.optInt("completedTasks")} tasks", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable private fun Metric(value: String, label: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, style = MaterialTheme.typography.titleLarge)
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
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
            PhotoHeader(R.drawable.dayora_workspace, "Time entries", "Review Focus activity and log time manually.") {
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
