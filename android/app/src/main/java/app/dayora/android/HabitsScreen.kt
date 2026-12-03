package app.dayora.android

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private data class HabitActivity(val habit: JSONObject, val recorded: Boolean, val trackedSeconds: Long = 0)
private data class HabitDetails(val streak: Int, val goal: JSONObject, val reminder: JSONObject?)

private fun JSONObject.scheduledDays(): Set<Int> =
    if (field("frequency") == "DAILY") (1..7).toSet()
    else field("weekdays").split(',').mapNotNull(String::toIntOrNull).toSet()

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HabitsScreen(r: Repository) {
    val today = LocalDate.now()
    var dayText by rememberSaveable { mutableStateOf(today.toString()) }
    val day = LocalDate.parse(dayText)
    var archived by rememberSaveable { mutableStateOf(false) }
    var editor by remember { mutableStateOf<JSONObject?>(null) }
    var detail by remember { mutableStateOf<JSONObject?>(null) }
    val route = "/api/habits"
    val action = rememberPageAction()
    val result = workspaceResult(r, day to archived) {
        val habits = r.getRecords(route).filter { it.optBoolean("archived") == archived }
        if (archived) habits.map { HabitActivity(it, false) }
        else coroutineScope {
            val progress = r.getRecords("$route/daily-progress?date=$day").associateBy { it.getString("habitId") }
            val reads = Semaphore(4)
            habits.map { habit ->
                async {
                    val checked = reads.withPermit {
                        r.getRecords("$route/${habit.getString("id")}/logs?from=$day&to=$day").isNotEmpty()
                    }
                    HabitActivity(habit, checked, progress[habit.getString("id")]?.optLong("trackedSeconds") ?: 0)
                }
            }.map { it.await() }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_morning, "Habits", "Track routines and find your weekly rhythm.") {
                FilledTonalIconButton({ editor = JSONObject() }) { Icon(Icons.Filled.Add, "New habit") }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!archived, { archived = false }, { Text("Active") })
                FilterChip(archived, { archived = true }, { Text("Archived") })
                IconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh habits") }
            }
        }
        if (!archived) item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton({ dayText = day.minusDays(1).toString() }) { Icon(Icons.Filled.ChevronLeft, "Previous day") }
                Text(day.format(DateTimeFormatter.ofPattern("EEE, d MMM")), style = MaterialTheme.typography.titleMedium)
                IconButton({ dayText = day.plusDays(1).toString() }, enabled = day < today) { Icon(Icons.Filled.ChevronRight, "Next day") }
            }
        }
        item { WorkspaceStatus(result, action) }
        if (result.data?.isEmpty() == true) item {
            GlassCard(Modifier.fillMaxWidth()) { Text(if (archived) "No archived routines." else "Add a habit to start tracking your time.") }
        }
        items(result.data.orEmpty(), key = { it.habit.getString("id") }) { entry ->
            val habit = entry.habit
            val scheduled = day.dayOfWeek.value in habit.scheduledDays()
            Card(Modifier.fillMaxWidth().animateContentSize()) {
                ListItem(
                    headlineContent = { Text(habit.field("name")) },
                    supportingContent = {
                        val target = habit.optInt("dailyTargetMinutes")
                        val status = when {
                            archived -> "Archived"
                            !scheduled -> "Rest day"
                            entry.recorded -> "Activity recorded"
                            else -> "Scheduled"
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(status)
                            if (!archived) {
                                val duration = formatFocusCounter(entry.trackedSeconds, true)
                                Text(if (target > 0 && scheduled) "$duration / $target min daily goal" else duration)
                                if (target > 0 && scheduled) {
                                    LinearProgressIndicator(progress = { (entry.trackedSeconds / (target * 60f)).coerceIn(0f, 1f) })
                                }
                            }
                        }
                    },
                    leadingContent = {
                        val emoji = habit.field("emoji")
                        if (archived) Icon(Icons.Filled.Archive, null)
                        else if (emoji.isNotEmpty()) Text(emoji, style = MaterialTheme.typography.titleLarge)
                        else Icon(Icons.Filled.Repeat, null)
                    },
                    trailingContent = { IconButton({ detail = habit }) { Icon(Icons.Filled.Tune, "Habit details") } }
                )
            }
        }
    }

    editor?.let { habit -> HabitEditor(r, route, habit) { editor = null } }
    detail?.let { habit -> HabitDetailsSheet(r, route, habit, day, { detail = null }) {
        detail = null
        editor = habit
    } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HabitEditor(r: Repository, collection: String, habit: JSONObject, close: () -> Unit) {
    val action = rememberPageAction()
    val existing = habit.has("id")
    var name by rememberSaveable { mutableStateOf(habit.field("name")) }
    var weekly by rememberSaveable { mutableStateOf(habit.field("frequency") == "WEEKLY") }
    var archived by rememberSaveable { mutableStateOf(habit.optBoolean("archived")) }
    var days by rememberSaveable { mutableStateOf(habit.field("weekdays")) }
    var emoji by rememberSaveable { mutableStateOf(habit.field("emoji")) }
    var dailyTarget by rememberSaveable { mutableStateOf(habit.optInt("dailyTargetMinutes").takeIf { it > 0 }?.toString().orEmpty()) }
    val goalValid = dailyTarget.isBlank() || dailyTarget.toIntOrNull() in 1..1440
    var confirmDelete by remember { mutableStateOf(false) }
    val selected = days.split(',').mapNotNull(String::toIntOrNull).toSet()
    FeatureSheet(if (existing) "Edit habit" else "New habit", action, close) {
        OutlinedTextField(name, { name = it.take(200) }, Modifier.fillMaxWidth(), label = { Text("Habit name") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!weekly, { weekly = false }, { Text("Daily") })
            FilterChip(weekly, { weekly = true }, { Text("Weekly") })
        }
        AnimatedVisibility(weekly) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DayOfWeek.entries.forEach { day ->
                    val value = day.value
                    FilterChip(value in selected, {
                        val updated = if (value in selected) selected - value else selected + value
                        days = updated.sorted().joinToString(",")
                    }, { Text(day.getDisplayName(TextStyle.SHORT, Locale.getDefault())) })
                }
            }
        }
        Text("Icon", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(emoji.isEmpty(), { emoji = "" }, { Text("Default") })
            listOf("🚿" to "Shower", "🏃" to "Exercise", "📚" to "Read", "💧" to "Water", "🧘" to "Meditate",
                "🛌" to "Sleep", "🧹" to "Clean", "🎵" to "Music").forEach { (symbol, label) ->
                FilterChip(emoji == symbol, { emoji = symbol }, { Text("$symbol $label") })
            }
        }
        OutlinedTextField(dailyTarget, { dailyTarget = it.filter(Char::isDigit).take(4) }, Modifier.fillMaxWidth(),
            label = { Text("Daily goal (minutes)") }, supportingText = { Text("Optional for scheduled days") },
            isError = !goalValid, singleLine = true)
        if (existing) Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(archived, { archived = it }, enabled = !action.busy)
            Text("Archived", Modifier.padding(start = 10.dp))
        }
        Button(
            onClick = { action.run {
                val payload = JSONObject().put("name", name.trim()).put("frequency", if (weekly) "WEEKLY" else "DAILY")
                    .put("weekdays", if (weekly) selected.sorted().joinToString(",") else JSONObject.NULL)
                    .put("color", habit.opt("color") ?: JSONObject.NULL).put("archived", archived)
                    .put("emoji", emoji).put("dailyTargetMinutes", dailyTarget.toIntOrNull() ?: 0)
                r.workspaceMutation(if (existing) "PUT" else "POST", if (existing) habit.recordPath(collection) else collection, payload)
                playDayoraSound(r.context, R.raw.dayora_confirm)
                close()
            } },
            enabled = !action.busy && goalValid && name.isNotBlank() && (!weekly || selected.isNotEmpty()), modifier = Modifier.fillMaxWidth()
        ) { Text("Save habit") }
        if (existing) TextButton({ confirmDelete = true }, enabled = !action.busy) { Text("Delete habit", color = MaterialTheme.colorScheme.error) }
    }
    if (confirmDelete) DeleteConfirmation(name, action.busy, { confirmDelete = false }) {
        action.run { r.workspaceMutation("DELETE", habit.recordPath(collection)); close() }
    }
}

@Composable
private fun HabitDetailsSheet(r: Repository, collection: String, habit: JSONObject, day: LocalDate, close: () -> Unit, edit: () -> Unit) {
    val path = "$collection/${habit.getString("id")}"
    val action = rememberPageAction()
    val result = workspaceResult(r, day) {
        coroutineScope {
            val streak = async { r.getRecord("$path/streak?date=$day").optInt("current") }
            val goal = async { r.getRecord("$path/goal") }
            val reminder = async {
                try { r.getRecord("$path/reminder") }
                catch (e: HttpFailure) { if (e.status == 404) null else throw e }
            }
            HabitDetails(streak.await(), goal.await(), reminder.await())
        }
    }
    val current = result.data
    val context = LocalContext.current
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    var target by rememberSaveable { mutableStateOf("") }
    var time by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(current?.goal?.field("targetCount"), current?.reminder?.field("localTime")) {
        if (current != null) {
            target = current.goal.field("targetCount")
            time = current.reminder?.field("localTime").orEmpty().take(5)
        }
    }
    FeatureSheet(habit.field("name"), action, close) {
        WorkspaceStatus(result)
        if (current != null) {
            Text("${current.streak} check-ins in your current streak", style = MaterialTheme.typography.titleMedium)
            val goal = current.goal.optInt("targetCount")
            val completed = current.goal.optInt("completedCount")
            if (goal > 0) {
                val progress by animateFloatAsState((completed.toFloat() / goal).coerceIn(0f, 1f), label = "weekly habit progress")
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                Text("$completed of $goal check-ins this week")
            }
            OutlinedTextField(target, { target = it.take(1) }, Modifier.fillMaxWidth(), label = { Text("Weekly goal (1–7)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({ action.run { r.workspaceMutation("PUT", "$path/goal", JSONObject().put("targetCount", target.toInt())) } },
                    enabled = !action.busy && target.toIntOrNull() in 1..7) { Text("Save goal") }
                if (goal > 0) TextButton({ action.run { r.workspaceMutation("DELETE", "$path/goal") } }, enabled = !action.busy) { Text("Clear") }
            }
            HorizontalDivider()
            OutlinedTextField(time, { time = it.take(5) }, Modifier.fillMaxWidth(), label = { Text("Reminder time (HH:mm)") }, singleLine = true)
            Text(current.reminder?.field("timezone").orEmpty().ifBlank { "Uses your Dayora account time zone" }, style = MaterialTheme.typography.bodySmall)
            val validTime = time.matches(Regex("\\d{2}:\\d{2}")) && runCatching { LocalTime.parse(time) }.isSuccess
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton({
                    if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context,
                            android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                    }
                    action.run { r.workspaceMutation("PUT", "$path/reminder", JSONObject().put("localTime", time)) }
                }, enabled = validTime && !action.busy) { Text("Save reminder") }
                if (!current.reminder?.field("localTime").isNullOrBlank()) TextButton({
                    action.run { r.workspaceMutation("DELETE", "$path/reminder") }
                }, enabled = !action.busy) { Text("Clear") }
            }
        }
        OutlinedButton(edit, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) { Text("Edit habit") }
    }
}
