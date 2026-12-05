package dev.agussuhardi.dayora

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
    var view by rememberSaveable { mutableStateOf("Month") }
    val weekView = view == "Week"
    val monthView = view == "Month"
    val month = YearMonth.from(day)
    val calendarStart = month.atDay(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    val calendarEnd = calendarStart.plusWeeks(6)
    val (queryStart, queryEnd) = when (view) {
        "Month" -> calendarStart to calendarEnd
        "Week" -> monday to weekEnd
        else -> day to day.plusDays(1)
    }
    var editing by remember(workspaceId) { mutableStateOf<JSONObject?>(null) }
    var dayAgendaOpen by rememberSaveable(workspaceId) { mutableStateOf(false) }
    var openEvent by remember(workspaceId) { mutableStateOf<PlannerItem?>(null) }
    var openTask by remember(workspaceId) { mutableStateOf<PlannerTaskRef?>(null) }
    var linkedEvent by remember(workspaceId) { mutableStateOf<JSONObject?>(null) }
    val from = queryStart.atStartOfDay(zone).toInstant()
    val to = queryEnd.atStartOfDay(zone).toInstant()
    val result = workspaceResult(r, Triple(workspaceId, from, to)) {
        coroutineScope {
            calendarRequestWindows(from, to).map { (start, end) ->
                async { r.getRecords("/api/calendar?from=$start&to=$end&workspaceId=$workspaceId") }
            }.awaitAll().flatten().distinctBy { it.getString("id") }
        }
    }
    val taskResult = workspaceResult(r, workspaceId) { r.taskPages(workspaceId) }
    val changes by r.changed.collectAsState()
    var cached by remember(workspaceId) { mutableStateOf(emptyList<JSONObject>()) }
    var pendingEventDeletes by remember(workspaceId) { mutableStateOf(emptySet<String>()) }
    var pendingTaskDeletes by remember(workspaceId) { mutableStateOf(emptySet<String>()) }
    var cachedTasks by remember(workspaceId) { mutableStateOf(emptyList<JSONObject>()) }
    LaunchedEffect(workspaceId, changes) {
        cached = r.list("calendar").filter { it.field("workspaceId") == workspaceId }
        cachedTasks = r.list("tasks").filter { it.field("workspaceId") == workspaceId }
        pendingEventDeletes = r.db.store().pending(r.owner, "calendar").filter { it.deleted }.map { it.id }.toSet()
        pendingTaskDeletes = r.db.store().pending(r.owner, "tasks").filter { it.deleted }.map { it.id }.toSet()
    }
    val rangeStart = (if (weekView) monday else day).atStartOfDay(zone).toInstant()
    val rangeEnd = (if (weekView) weekEnd else day.plusDays(1)).atStartOfDay(zone).toInstant()
    val visibleEvents = plannerRecords(result.data, cached, pendingEventDeletes)
        .map { PlannerItem(it, Instant.parse(it.getString("startsAt")), Instant.parse(it.getString("endsAt"))) }
        .sortedBy { it.start }
    val entries = visibleEvents.filter { it.overlaps(rangeStart, rangeEnd) }
    val tasks = plannerRecords(taskResult.data, cachedTasks, pendingTaskDeletes)
    val tasksById = tasks.associateBy { it.field("id") }
    val tasksByDate = tasks.groupBy { it.field("dueDate") }
    val dueTasks = (if (weekView) (0L..6L).map { monday.plusDays(it) } else listOf(day))
        .flatMap { tasksByDate[it.toString()].orEmpty() }
    fun linkedTask(event: JSONObject): PlannerTaskRef? = event.field("taskId").takeIf(String::isNotBlank)?.let { id ->
        PlannerTaskRef(id, tasksById[id]?.field("title") ?: event.field("title"))
    }
    fun eventsOn(date: LocalDate): List<PlannerItem> {
        val start = date.atStartOfDay(zone).toInstant()
        val end = date.plusDays(1).atStartOfDay(zone).toInstant()
        return visibleEvents.filter { it.overlaps(start, end) }
    }
    fun openTaskDetail(task: PlannerTaskRef, event: JSONObject? = null) {
        linkedEvent = event
        openTask = task
        openEvent = null
    }
    fun showDate(date: LocalDate) {
        selected = date.toString()
        dayAgendaOpen = true
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_workspace, "Planner", "See scheduled events and protect time for tasks.") {
                FilledTonalIconButton({ editing = JSONObject() }) { Icon(Icons.Filled.Add, "New calendar item") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in listOf("Month", "Week", "Day")) {
                    FilterChip(view == option, { view = option }, { Text(option) })
                }
                IconButton({ result.refresh++; taskResult.refresh++; r.schedule() }) { Icon(Icons.Filled.Refresh, "Refresh planner") }
            }
        }
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton({ selected = (if (monthView) day.minusMonths(1) else if (weekView) day.minusWeeks(1) else day.minusDays(1)).toString() }) {
                    Icon(Icons.Filled.ChevronLeft, "Previous period")
                }
                if (monthView) Text(day.format(DateTimeFormatter.ofPattern("MMMM yyyy")), style = MaterialTheme.typography.titleMedium)
                else if (weekView) Text("${monday.format(DateTimeFormatter.ofPattern("d MMM"))} – ${weekEnd.minusDays(1).format(DateTimeFormatter.ofPattern("d MMM"))}")
                else DateField("Selected date", selected, { selected = it }, Modifier.weight(1f))
                IconButton({ selected = (if (monthView) day.plusMonths(1) else if (weekView) day.plusWeeks(1) else day.plusDays(1)).toString() }) {
                    Icon(Icons.Filled.ChevronRight, "Next period")
                }
                if (!monthView) IconButton({ selected = today.toString() }) {
                    Icon(Icons.Filled.Today, "Go to today")
                }
            }
        }
        if (monthView) item {
            PlannerMonth(month, calendarStart, day, today, ::showDate) { date ->
                !tasksByDate[date.toString()].isNullOrEmpty() || eventsOn(date).isNotEmpty()
            }
        }
        item { WorkspaceStatus(result) }
        if (monthView) item {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(day.format(DateTimeFormatter.ofPattern("EEE, d MMM")), style = MaterialTheme.typography.titleMedium)
                TextButton({ selected = today.toString() }) { Text("Today") }
            }
        }
        if (taskResult.error.isNotBlank()) item { WorkspaceStatus(taskResult) }
        if (entries.isEmpty() && dueTasks.isEmpty() && !result.loading && !taskResult.loading &&
            result.error.isBlank() && taskResult.error.isBlank()) item {
            GlassCard(Modifier.fillMaxWidth(), hero = true) {
                Text("No events or tasks scheduled", style = MaterialTheme.typography.titleMedium)
                TextButton({ editing = JSONObject() }) { Text("Schedule an event or time block") }
            }
        }
        items(entries, key = { "event:${it.event.getString("id")}" }) { item ->
            PlannerEventRow(item, zone, linkedTask(item.event)) { openEvent = item }
        }
        items(dueTasks, key = { "task:${it.getString("id")}" }) { task ->
            FeatureRow(Icons.Filled.TaskAlt, task.field("title"), "Due ${task.field("dueDate")}") {
                openTaskDetail(PlannerTaskRef(task.field("id"), task.field("title")))
            }
        }
    }
    val editor = editing
    val task = openTask
    val event = openEvent
    when {
        editor != null -> PlannerEditor(r, workspaceId, day, editor, tasks) { editing = null }
        task != null -> {
            val editEvent = linkedEvent?.let { item -> { openTask = null; linkedEvent = null; editing = item } }
            PlannerTaskDetail(r, workspaceId, task, tasksById[task.id], editEvent) { openTask = null; linkedEvent = null }
        }
        event != null -> {
            PlannerEventDetail(event, zone, linkedTask(event.event),
                edit = { openEvent = null; editing = event.event },
                showTask = { openTaskDetail(it, event.event) },
                close = { openEvent = null })
        }
        dayAgendaOpen -> FeatureSheet("Agenda · ${day.format(DateTimeFormatter.ofPattern("EEE, d MMM"))}",
            rememberPageAction(), { dayAgendaOpen = false }) {
            WorkspaceStatus(result)
            WorkspaceStatus(taskResult)
            if (entries.isEmpty() && dueTasks.isEmpty() && !result.loading && !taskResult.loading &&
                result.error.isBlank() && taskResult.error.isBlank()) {
                Text("No events, time blocks, or tasks for this date.")
            }
            entries.forEach { item -> PlannerEventRow(item, zone, linkedTask(item.event)) { openEvent = item } }
            dueTasks.forEach { item ->
                FeatureRow(Icons.Filled.TaskAlt, item.field("title"), "Task due on this date") {
                    openTaskDetail(PlannerTaskRef(item.field("id"), item.field("title")))
                }
            }
            FilledTonalButton({ editing = JSONObject() }, Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Add, null)
                Spacer(Modifier.width(8.dp))
                Text("Add event or time block")
            }
        }
    }
}

private fun plannerRecords(remote: List<JSONObject>?, cached: List<JSONObject>, deleted: Set<String>): List<JSONObject> {
    val pending = cached.filter { it.optBoolean("_pending") }.associateBy { it.field("id") }
    return ((remote ?: cached).associateBy { it.field("id") } + pending).values
        .filterNot { it.field("id") in deleted }
}

private data class PlannerTaskRef(val id: String, val title: String)

@Composable
private fun PlannerTaskDetail(r: Repository, workspaceId: String, task: PlannerTaskRef, cached: JSONObject?,
                              editEvent: (() -> Unit)?, close: () -> Unit) {
    val result = workspaceResult(r, task.id) {
        cached ?: r.getRecord("/api/tasks/${task.id}").also { require(it.field("workspaceId") == workspaceId) }
    }
    FeatureSheet("Task details", rememberPageAction(), close) {
        val detail = cached ?: result.data
        Text(detail?.field("title") ?: task.title, style = MaterialTheme.typography.headlineSmall)
        if (detail != null) {
            val status = detail.field("status").replace('_', ' ').lowercase().replaceFirstChar { it.uppercase() }
            Text("Status · $status")
            val priority = detail.field("priority")
            if (priority.isNotBlank() && priority != "NONE") Text("Priority · ${priority.lowercase().replaceFirstChar { it.uppercase() }}")
            detail.field("dueDate").takeIf(String::isNotBlank)?.let {
                Text("Due · ${LocalDate.parse(it).format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy"))}")
            }
            detail.field("notes").takeIf(String::isNotBlank)?.let { Text(it) }
        } else WorkspaceStatus(result)
        if (editEvent != null) OutlinedButton(editEvent) { Text("Edit calendar item") }
    }
}

internal fun calendarRequestWindows(from: Instant, to: Instant): List<Pair<Instant, Instant>> = buildList {
    // The API limits elapsed time, so use UTC instants across daylight saving transitions.
    val maximumSpan = Duration.ofDays(7)
    var start = from
    while (start < to) {
        val end = minOf(start.plus(maximumSpan), to)
        add(start to end)
        start = end
    }
}

private data class PlannerItem(val event: JSONObject, val start: Instant, val end: Instant) {
    val timeBlock get() = event.field("kind") == "TIME_BLOCK"
    val label get() = if (timeBlock) "Time block" else "Event"
    val icon get() = if (timeBlock) Icons.Filled.EventBusy else Icons.Filled.Event
    fun overlaps(from: Instant, to: Instant) = plannerIntervalsOverlap(start, end, from, to)

    fun timeLabel(zone: ZoneId): String {
        val starts = start.atZone(zone)
        val ends = end.atZone(zone)
        val full = DateTimeFormatter.ofPattern("EEE, d MMM · HH:mm")
        val clock = DateTimeFormatter.ofPattern("HH:mm")
        return starts.format(full) + " – " + ends.format(if (starts.toLocalDate() == ends.toLocalDate()) clock else full)
    }
}

internal fun plannerIntervalsOverlap(start: Instant, end: Instant, from: Instant, to: Instant) =
    start < to && end > from

@Composable
private fun PlannerEventRow(item: PlannerItem, zone: ZoneId, task: PlannerTaskRef?, open: () -> Unit) {
    val detail = listOfNotNull(item.label, item.timeLabel(zone), task?.title).joinToString(" · ")
    FeatureRow(item.icon, item.event.field("title"), detail, open)
}

@Composable
private fun PlannerEventDetail(item: PlannerItem, zone: ZoneId, task: PlannerTaskRef?, edit: () -> Unit,
                               showTask: (PlannerTaskRef) -> Unit, close: () -> Unit) {
    FeatureSheet(item.label + " details", rememberPageAction(), close) {
        Text(item.event.field("title"), style = MaterialTheme.typography.headlineSmall)
        Text(item.timeLabel(zone))
        item.event.field("category").takeIf(String::isNotBlank)?.let { Text(it) }
        if (task != null) FeatureRow(Icons.Filled.TaskAlt, task.title, "Linked task") { showTask(task) }
        OutlinedButton(edit, Modifier.fillMaxWidth(), enabled = !item.event.optBoolean("_pending")) {
            Text("Edit calendar item")
        }
    }
}

@Composable
private fun PlannerMonth(month: YearMonth, first: LocalDate, selected: LocalDate, today: LocalDate,
                         select: (LocalDate) -> Unit, hasEvents: (LocalDate) -> Boolean) {
    GlassCard(Modifier.fillMaxWidth().dayoraEntrance()) {
        Row(Modifier.fillMaxWidth()) {
            DayOfWeek.entries.forEach { day ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(day.getDisplayName(java.time.format.TextStyle.NARROW, java.util.Locale.getDefault()),
                        style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        repeat(6) { week ->
            Row(Modifier.fillMaxWidth()) {
                repeat(7) { column ->
                    val date = first.plusDays((week * 7 + column).toLong())
                    val active = date == selected
                    val busy = hasEvents(date)
                    Surface(onClick = { select(date) }, modifier = Modifier.weight(1f).heightIn(min = 42.dp)
                        .semantics {
                            contentDescription = date.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")) +
                                (if (busy) ", events or tasks scheduled" else "") + (if (active) ", selected" else "")
                        },
                        shape = CircleShape,
                        color = if (active) MaterialTheme.colorScheme.primaryContainer else androidx.compose.ui.graphics.Color.Transparent) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(date.dayOfMonth.toString(), style = MaterialTheme.typography.labelMedium,
                                color = when {
                                    active -> MaterialTheme.colorScheme.onPrimaryContainer
                                    date == today -> MaterialTheme.colorScheme.primary
                                    YearMonth.from(date) != month -> MaterialTheme.colorScheme.outline
                                    else -> MaterialTheme.colorScheme.onSurface
                                })
                            if (busy) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).size(4.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlannerEditor(r: Repository, workspaceId: String, day: LocalDate, event: JSONObject,
                          tasks: List<JSONObject>, close: () -> Unit) {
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
    FeatureSheet(if (existing) "Edit calendar item" else "New calendar item", action, close) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!block, { block = false }, { Text("Event") })
            FilterChip(block, { block = true }, { Text("Time block") })
        }
        OutlinedTextField(title, { title = it.take(240) }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
        LocalTimestampFields("Start", from, { from = it })
        LocalTimestampFields("End", to, { to = it })
        RecordPicker("Task (optional)", tasks.filterNot { it.optBoolean("_pending") }, taskId, { taskId = it }, "title")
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
