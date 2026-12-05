package dev.agussuhardi.dayora

import android.content.ActivityNotFoundException
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private data class HabitActivity(val habit: JSONObject, val trackedSeconds: Long = 0)
private data class HabitDetails(val streak: Int, val goal: JSONObject, val reminder: JSONObject?, val dates: List<String>)

private fun JSONObject.scheduledDays(): Set<Int> =
    if (field("frequency") == "DAILY") (1..7).toSet()
    else field("weekdays").split(',').mapNotNull(String::toIntOrNull).toSet()

private fun JSONObject.scheduleLabel(): String =
    if (optBoolean("archived")) "Archived"
    else if (field("frequency") == "DAILY") "Daily"
    else DayOfWeek.entries.filter { it.value in scheduledDays() }
        .joinToString(", ") { it.getDisplayName(TextStyle.SHORT, Locale.getDefault()) }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HabitsScreen(r: Repository) {
    val today = LocalDate.now()
    var dayText by rememberSaveable { mutableStateOf(today.toString()) }
    val day = LocalDate.parse(dayText)
    var archived by rememberSaveable { mutableStateOf(false) }
    var pickingDay by rememberSaveable { mutableStateOf(false) }
    var pickingTemplate by rememberSaveable { mutableStateOf(false) }
    var editor by remember { mutableStateOf<JSONObject?>(null) }
    var detail by remember { mutableStateOf<JSONObject?>(null) }
    val route = "/api/habits"
    val result = workspaceResult(r, day to archived) {
        val habits = r.getRecords(route).filter { it.optBoolean("archived") == archived }
        if (archived) habits.map { HabitActivity(it) }
        else {
            val progress = r.getRecords("$route/daily-progress?date=$day").associateBy { it.getString("habitId") }
            habits.map { habit -> HabitActivity(habit, progress[habit.getString("id")]?.optLong("trackedSeconds") ?: 0) }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_morning, "Habits", modifier = Modifier.padding(bottom = 12.dp), compact = true) {
                FilledTonalIconButton({ editor = JSONObject() }) { Icon(Icons.Filled.Add, "Add habit") }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!archived, { archived = false }, { Text("Active") })
                FilterChip(archived, { archived = true }, { Text("Archived") })
                OutlinedButton({ pickingTemplate = true }) {
                    Icon(Icons.Filled.LibraryAdd, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Templates")
                }
                IconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh habits") }
            }
        }
        if (!archived) item {
            Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                IconButton({ dayText = day.minusDays(1).toString() }) { Icon(Icons.Filled.ChevronLeft, "Previous day") }
                FilledTonalButton({ pickingDay = true }, Modifier.weight(1f)) {
                    Icon(Icons.Filled.CalendarToday, "Choose activity date", Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(day.format(DateTimeFormatter.ofPattern("EEE, d MMM")))
                }
                IconButton({ dayText = day.plusDays(1).toString() }, enabled = day < today) { Icon(Icons.Filled.ChevronRight, "Next day") }
            }
        }
        item { WorkspaceStatus(result) }
        if (result.data?.isEmpty() == true) item {
            GlassCard(Modifier.fillMaxWidth()) { Text(if (archived) "No archived routines." else "Add a habit to start tracking your time.") }
        }
        items(result.data.orEmpty(), key = { it.habit.getString("id") }) { entry ->
            val habit = entry.habit
            val scheduled = day.dayOfWeek.value in habit.scheduledDays()
            Surface(onClick = { detail = habit }, modifier = Modifier.fillMaxWidth()) {
                ListItem(
                    headlineContent = { Text(habit.field("name")) },
                    supportingContent = { Text(habit.scheduleLabel()) },
                    leadingContent = {
                        val emoji = habit.field("emoji")
                        Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.secondaryContainer) {
                            Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
                                if (emoji.isNotEmpty()) Text(emoji, style = MaterialTheme.typography.titleLarge)
                                else Icon(Icons.Filled.Repeat, null, Modifier.size(20.dp))
                            }
                        }
                    },
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (!archived) Column(horizontalAlignment = Alignment.End) {
                                Text(formatFocusCounter(entry.trackedSeconds, true), style = MaterialTheme.typography.bodyMedium)
                                val target = habit.optInt("dailyTargetMinutes")
                                if (scheduled && target > 0) Text("/ ${habitDurationLabel(target)}", style = MaterialTheme.typography.labelSmall)
                            }
                            Icon(Icons.Filled.ChevronRight, null, Modifier.size(18.dp))
                        }
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
    }

    if (pickingDay) CalendarDateDialog(
        day, onDismiss = { pickingDay = false }, onSelect = { dayText = it.toString() },
        latestDate = today, showModeToggle = false,
    )
    if (pickingTemplate) HabitTemplatePicker(r, { pickingTemplate = false }) { template ->
        pickingTemplate = false
        editor = template
    }
    editor?.let { habit -> HabitEditor(r, route, habit) { editor = null } }
    detail?.let { habit ->
        val tracked = result.data?.firstOrNull { it.habit.field("id") == habit.field("id") }?.trackedSeconds ?: 0
        HabitDetailsSheet(r, route, habit, day, tracked, { detail = null }) {
            detail = null
            editor = habit
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HabitTemplatePicker(r: Repository, close: () -> Unit, select: (JSONObject) -> Unit) {
    val result = workspaceResult(r) { r.getRecords("/api/habits/templates") }
    var query by rememberSaveable { mutableStateOf("") }
    val search = query.trim()
    val categories = result.data.orEmpty()
        .filter { item -> listOf("name", "nameId", "category").any { item.field(it).contains(search, ignoreCase = true) } }
        .groupBy { it.field("category") }
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.85f).imePadding().padding(horizontal = 20.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Habit templates", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                IconButton(close) { Icon(Icons.Filled.Close, "Close templates") }
            }
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search templates") },
                placeholder = { Text("Walk, makan, game") }, singleLine = true,
            )
            Spacer(Modifier.height(12.dp))
            WorkspaceStatus(result)
            if (!result.loading && result.error.isBlank() && categories.isEmpty()) {
                Text("No matching habit templates.")
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 20.dp)) {
                for ((category, templates) in categories) {
                    item(key = "category:$category") {
                        Text(category, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
                    }
                    items(templates, key = { it.field("code") }) { template ->
                        val name = template.field("name")
                        val translated = template.field("nameId")
                        val duration = template.optInt("dailyTargetMinutes").takeIf { it > 0 }?.let(::habitDurationLabel)
                        val details = listOfNotNull(translated.takeIf { it != name }, template.scheduleLabel(), duration)
                        Surface(onClick = { select(template) }, modifier = Modifier.fillMaxWidth()) {
                            ListItem(
                                headlineContent = { Text(name) },
                                supportingContent = { Text(details.joinToString(" · ")) },
                                leadingContent = { Text(template.field("emoji"), style = MaterialTheme.typography.titleLarge) },
                                trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
                            )
                        }
                    }
                }
            }
        }
    }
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
    var pickingEmoji by rememberSaveable { mutableStateOf(false) }
    var dailyTarget by rememberSaveable { mutableIntStateOf(habit.optInt("dailyTargetMinutes").coerceIn(0, 1440)) }
    var pickingDuration by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val selected = days.split(',').mapNotNull(String::toIntOrNull).toSet()
    FeatureSheet(if (existing) "Edit habit" else "Add habit", action, close) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedIconButton(
                { pickingEmoji = true }, Modifier.size(50.dp).semantics {
                    contentDescription = if (emoji.isBlank()) "Choose emoji" else "Change emoji"
                }, enabled = !action.busy,
            ) {
                if (emoji.isBlank()) Icon(Icons.Filled.EmojiEmotions, null)
                else Text(emoji, style = MaterialTheme.typography.titleLarge)
            }
            OutlinedTextField(
                name, { name = it.take(200) }, Modifier.weight(1f), label = { Text("Habit name") },
                enabled = !action.busy, singleLine = true,
            )
        }
        HabitFormSection("Repeat schedule", Icons.Filled.CalendarToday) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!weekly, { weekly = false }, { Text("Every day") }, enabled = !action.busy)
                FilterChip(weekly, { weekly = true }, { Text("Selected days") }, enabled = !action.busy)
            }
            AnimatedVisibility(weekly) {
                Column {
                    if (selected.isEmpty()) Text("Choose at least one day.", style = MaterialTheme.typography.bodySmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        DayOfWeek.entries.forEach { day ->
                            val value = day.value
                            FilterChip(value in selected, {
                                val updated = if (value in selected) selected - value else selected + value
                                days = updated.sorted().joinToString(",")
                            }, { Text(day.getDisplayName(TextStyle.SHORT, Locale.getDefault())) }, enabled = !action.busy)
                        }
                    }
                }
            }
        }
        HabitFormSection("Daily time goal", Icons.Filled.Timer) {
            val presets = listOf(5, 15, 30, 60)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(dailyTarget == 0, { dailyTarget = 0 }, { Text("No goal") }, enabled = !action.busy)
                for (minutes in presets) {
                    FilterChip(dailyTarget == minutes, { dailyTarget = minutes },
                        { Text(habitDurationLabel(minutes)) }, enabled = !action.busy)
                }
            }
            FilledTonalButton({ pickingDuration = true }, Modifier.fillMaxWidth(), enabled = !action.busy) {
                Icon(Icons.Filled.Tune, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (dailyTarget > 0 && dailyTarget !in presets) "Custom · ${habitDurationLabel(dailyTarget)}" else "Custom duration")
            }
        }
        if (existing) Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(archived, { archived = it }, enabled = !action.busy)
            Text("Archived", Modifier.padding(start = 10.dp))
        }
        Button(
            onClick = { action.run {
                val payload = JSONObject().put("name", name.trim()).put("frequency", if (weekly) "WEEKLY" else "DAILY")
                    .put("weekdays", if (weekly) selected.sorted().joinToString(",") else JSONObject.NULL)
                    .put("color", habit.opt("color") ?: JSONObject.NULL).put("archived", archived)
                    .put("emoji", emoji).put("dailyTargetMinutes", dailyTarget)
                r.workspaceMutation(if (existing) "PUT" else "POST", if (existing) habit.recordPath(collection) else collection, payload)
                playDayoraSound(r.context, R.raw.dayora_confirm)
                close()
            } },
            enabled = !action.busy && name.isNotBlank() && (!weekly || selected.isNotEmpty()), modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Filled.Check, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(if (existing) "Save changes" else "Add habit")
        }
        if (existing) TextButton({ confirmDelete = true }, enabled = !action.busy) { Text("Delete habit", color = MaterialTheme.colorScheme.error) }
    }
    if (pickingEmoji) HabitEmojiPicker(emoji, dismiss = { pickingEmoji = false }) { choice ->
        emoji = choice
        pickingEmoji = false
    }
    if (pickingDuration) HabitDurationPicker(dailyTarget, dismiss = { pickingDuration = false }) { minutes ->
        dailyTarget = minutes
        pickingDuration = false
    }
    if (confirmDelete) DeleteConfirmation(
        name, action.busy, { confirmDelete = false },
        message = "This removes the habit from your account on all devices.",
    ) { action.run { r.workspaceMutation("DELETE", habit.recordPath(collection)); close() } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HabitDetailsSheet(r: Repository, collection: String, habit: JSONObject, day: LocalDate,
                              trackedSeconds: Long, close: () -> Unit, edit: () -> Unit) {
    val path = "$collection/${habit.getString("id")}"
    val action = rememberPageAction()
    val result = workspaceResult(r, day) {
        coroutineScope {
            val streak = async { r.getRecord("$path/streak?date=$day").optInt("current") }
            val goal = async { r.getRecord("$path/goal") }
            val history = async {
                r.getRecords("$path/logs?from=${day.minusDays(29)}&to=$day")
                    .map { it.field("date") }.filter(String::isNotBlank).sortedDescending()
            }
            val reminder = async {
                try { r.getRecord("$path/reminder") }
                catch (e: HttpFailure) { if (e.status == 404) null else throw e }
            }
            HabitDetails(streak.await(), goal.await(), reminder.await(), history.await())
        }
    }
    val current = result.data
    val context = LocalContext.current
    var soundStatus by remember(context) { mutableStateOf(HabitReminderNotifications.soundStatus(context)) }
    var notificationSettingsUnavailable by remember { mutableStateOf(false) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) {
        soundStatus = HabitReminderNotifications.soundStatus(context)
    }
    LifecycleResumeEffect(context) {
        soundStatus = HabitReminderNotifications.soundStatus(context)
        onPauseOrDispose { }
    }
    var target by rememberSaveable { mutableIntStateOf(0) }
    var time by rememberSaveable { mutableStateOf("") }
    var pickingTime by rememberSaveable { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    val sleepPreset = habit.field("presetKey") == "SLEEP" && !habit.optBoolean("archived")
    var detectSleep by remember(r.owner) { mutableStateOf(r.sleepDetection.enabled()) }
    val savedGoal = current?.goal?.optInt("targetCount") ?: 0
    val savedTime = current?.reminder?.field("localTime").orEmpty().take(5)
    LaunchedEffect(savedGoal) { target = savedGoal }
    LaunchedEffect(savedTime) { time = savedTime }
    FeatureSheet(habit.field("name"), action, close) {
        Text(habit.scheduleLabel(), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!habit.optBoolean("archived")) {
            val scheduled = day.dayOfWeek.value in habit.scheduledDays()
            val targetMinutes = habit.optInt("dailyTargetMinutes").takeIf { scheduled && it > 0 }
            val duration = formatFocusCounter(trackedSeconds, true)
            Text(if (targetMinutes == null) duration else "$duration / ${habitDurationLabel(targetMinutes)} daily goal")
            if (targetMinutes != null) LinearProgressIndicator(
                progress = { (trackedSeconds / (targetMinutes * 60f)).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (sleepPreset) HabitFormSection("Automatic sleep", Icons.Filled.Bedtime) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Estimate sleep from overnight screen inactivity and save it to your Dayora account.",
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(detectSleep, { enabled ->
                    r.sleepDetection.setEnabled(enabled)
                    detectSleep = r.sleepDetection.enabled()
                }, modifier = Modifier.semantics { contentDescription = "Automatic sleep" })
            }
        }
        WorkspaceStatus(result)
        if (current != null) {
            Text("${current.streak} check-ins in a row", style = MaterialTheme.typography.bodyMedium)
            OutlinedButton({ showHistory = !showHistory }, modifier = Modifier.fillMaxWidth()) {
                Text(if (showHistory) "Hide history" else "Activity history · ${current.dates.size}")
            }
            AnimatedVisibility(showHistory) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (current.dates.isEmpty()) Text("No activity recorded in the last 30 days.")
                    else current.dates.forEach { date -> Text(date, style = MaterialTheme.typography.bodyMedium) }
                }
            }
            HabitFormSection("Reminder", Icons.Filled.Notifications) {
                OutlinedButton({ pickingTime = true }, Modifier.fillMaxWidth(), enabled = !action.busy) {
                    Icon(Icons.Filled.Schedule, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (time.isBlank()) "Choose reminder time" else "Reminder time · $time")
                }
                Text(current.reminder?.field("timezone").orEmpty().ifBlank { "Uses your Dayora account time zone" },
                    style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({
                        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context,
                                android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                            permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                        action.run { r.workspaceMutation("PUT", "$path/reminder", JSONObject().put("localTime", time)) }
                    }, enabled = time.isNotBlank() && time != savedTime && !action.busy) { Text("Save reminder") }
                    if (savedTime.isNotBlank()) TextButton({
                        action.run { r.workspaceMutation("DELETE", "$path/reminder") }
                    }, enabled = !action.busy) { Text("Clear reminder") }
                }
                HorizontalDivider()
                Text(soundStatus.label, style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton({
                        HabitReminderNotifications.post(context, "sound-test", "Dayora · Reminder test", habit.field("name"))
                        soundStatus = HabitReminderNotifications.soundStatus(context)
                    }, enabled = soundStatus == HabitReminderNotifications.SoundStatus.ENABLED) {
                        Text("Test sound")
                    }
                    TextButton({
                        notificationSettingsUnavailable = try {
                            context.startActivity(HabitReminderNotifications.settingsIntent(context))
                            false
                        } catch (_: ActivityNotFoundException) {
                            true
                        }
                    }) { Text("Notification settings") }
                }
                if (notificationSettingsUnavailable) Text(
                    "Open Android Settings → Apps → Dayora → Notifications.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
                )
            }
            val completed = current.goal.optInt("completedCount")
            HabitFormSection("Weekly goal", Icons.Filled.Flag) {
                if (savedGoal > 0) {
                    val progress by animateFloatAsState((completed.toFloat() / savedGoal).coerceIn(0f, 1f), label = "weekly habit progress")
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text("$completed of $savedGoal check-ins this week")
                } else Text("Choose how many days to aim for each week.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (days in 1..7) {
                        FilterChip(target == days, { target = days }, { Text("$days") },
                            modifier = Modifier.semantics { contentDescription = if (days == 1) "1 day" else "$days days" },
                            enabled = !action.busy)
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ action.run { r.workspaceMutation("PUT", "$path/goal", JSONObject().put("targetCount", target)) } },
                        enabled = !action.busy && target in 1..7 && target != savedGoal) { Text("Save goal") }
                    if (savedGoal > 0) TextButton({ action.run { r.workspaceMutation("DELETE", "$path/goal") } }, enabled = !action.busy) {
                        Text("Clear goal")
                    }
                }
            }
        }
        OutlinedButton(edit, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) { Text("Edit habit") }
    }
    if (pickingTime) {
        val initial = runCatching { LocalTime.parse(time) }.getOrDefault(LocalTime.of(7, 0))
        HabitReminderTimeDialog(initial, { pickingTime = false }) { selected ->
            time = selected.toString()
            pickingTime = false
        }
    }
}

@Composable
private fun HabitFormSection(title: String, icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            content()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HabitReminderTimeDialog(initial: LocalTime, dismiss: () -> Unit, select: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(initial.hour, initial.minute, is24Hour = true)
    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(12.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp), color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Reminder time", style = MaterialTheme.typography.titleLarge)
                TimePicker(state, modifier = Modifier.align(Alignment.CenterHorizontally), layoutType = TimePickerLayoutType.Vertical)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(dismiss) { Text("Cancel") }
                    Button({ select(LocalTime.of(state.hour, state.minute)) }) {
                        Text("Select time")
                    }
                }
            }
        }
    }
}
