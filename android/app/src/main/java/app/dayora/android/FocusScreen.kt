package app.dayora.android

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.time.Instant
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import java.time.format.DateTimeFormatter

private fun isEligibleFocusTask(task: JSONObject, id: String) = eligibleFocusTask(
    task.optString("id"), id, task.optString("status").takeUnless { it == "null" }.orEmpty(),
    !task.isNull("completedAt") && task.optString("completedAt").isNotEmpty(), task.optBoolean("_pending"))

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable fun FocusScreen(r: Repository, openSessions: () -> Unit, modifier: Modifier = Modifier) {
    val scope = rememberCoroutineScope()
    val tick by r.changed.collectAsState()
    val workspaceChanges by r.workspaceChanges.collectAsState()
    var habits by remember { mutableStateOf(emptyList<JSONObject>()) }
    var habitCheckIn by remember { mutableStateOf<JSONObject?>(null) }
    var habitError by remember { mutableStateOf("") }
    var checkingIn by remember { mutableStateOf(false) }
    var sessions by remember { mutableStateOf(emptyList<JSONObject>()) }
    var tasks by remember { mutableStateOf(emptyList<JSONObject>()) }
    var workspaces by remember { mutableStateOf(emptyList<JSONObject>()) }
    var workspaceId by remember { mutableStateOf(r.context.getSharedPreferences("workspace", 0).getString("selectedId", "").orEmpty()) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var online by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf("NORMAL") }
    var minutes by rememberSaveable { mutableIntStateOf(25) }
    var shortBreakMinutes by rememberSaveable { mutableIntStateOf(5) }
    var longBreakMinutes by rememberSaveable { mutableIntStateOf(15) }
    var taskId by rememberSaveable { mutableStateOf("") }
    var habitId by rememberSaveable { mutableStateOf("") }
    var activityChanged by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var picking by rememberSaveable { mutableStateOf(false) }
    var choosingEndTime by rememberSaveable { mutableStateOf(false) }
    var countUpTarget by rememberSaveable { mutableStateOf("") }
    var confirmAction by remember { mutableStateOf<FocusConfirmation?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val notificationPermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(tick) {
        try {
            workspaceId = r.context.getSharedPreferences("workspace", 0).getString("selectedId", workspaceId).orEmpty()
            sessions = r.list("focus").sortedByDescending { it.optString("startedAt") }
            tasks = r.list("tasks")
            workspaces = r.list("workspaces")
            if (workspaceId.isBlank() || workspaces.none { it.optString("id") == workspaceId }) {
                workspaceId = workspaces.firstOrNull()?.optString("id").orEmpty()
                r.context.getSharedPreferences("workspace", 0).edit().putString("selectedId", workspaceId).apply()
            }
            val pomodoro = r.list("settings").firstOrNull()?.optJSONObject("settings")?.optJSONObject("pomodoro")
            if (pomodoro != null && sessions.none { it.optString("state") in listOf("RUNNING", "PAUSED") }) {
                if(sessions.isEmpty()) mode = pomodoro.optString("mode", mode)
                minutes = pomodoro.optInt("focusMinutes", minutes)
                shortBreakMinutes = pomodoro.optInt("shortBreakMinutes", shortBreakMinutes)
                longBreakMinutes = pomodoro.optInt("longBreakMinutes", longBreakMinutes)
            }
            loaded = true
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            error = "Could not load saved sessions. ${e.message.orEmpty()}"
        }
    }
    val active = sessions.firstOrNull { it.optString("state") in listOf("RUNNING", "PAUSED") }
    val latest = sessions.firstOrNull()
    LaunchedEffect(latest?.optString("id"),latest?.optString("state")) {
        latest?.optString("mode")?.takeIf{it=="NORMAL"||it=="POMODORO"}?.let{mode=it}
    }
    val nextPhase = latest?.takeIf { !activityChanged && active == null && it.optString("state") == "COMPLETED" && it.optString("mode") == "POMODORO" && it.optString("workspaceId") == workspaceId }
    val runningSinceMs = if (active?.optString("state") == "RUNNING") runCatching { Instant.parse(active.getString("runningSince")).toEpochMilli() }.getOrNull() else null
    LaunchedEffect(active?.optString("state"), runningSinceMs) {
        while (true) {
            now = r.focusNowMs()
            val network = r.context.getSystemService(ConnectivityManager::class.java)
            online = network.getNetworkCapabilities(network.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            delay(1000L - Math.floorMod(now - (runningSinceMs ?: 0L), 1000L))
        }
    }
    LaunchedEffect(workspaceId, online) {
        habits = emptyList()
        habitCheckIn = null
        habitError = ""
    }
    LaunchedEffect(workspaceId, online, workspaceChanges) {
        if (workspaceId.isBlank() || !online) return@LaunchedEffect
        try {
            habits = r.getRecords("/api/workspaces/$workspaceId/habits").filter { !it.optBoolean("archived") }
            if (habits.none { it.optString("id") == habitId }) habitId = ""
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            habitError = "Could not load habits. Refresh to retry."
        }
    }
    LaunchedEffect(workspaceId, online, workspaceChanges, latest?.optString("id"), latest?.optString("state")) {
        if (workspaceId.isBlank() || !online) return@LaunchedEffect
        try {
            habitCheckIn = r.getRecord("/api/focus/habit-check-in?workspaceId=$workspaceId").optJSONObject("checkIn")
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            habitError = "Could not load the habit check-in. Refresh to retry."
        }
    }
    fun request(path: String, body: JSONObject = JSONObject()) {
        if (path == "/api/focus" && android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        if (busy || !online) return
        busy = true
        error = ""
        scope.launch {
            try {
                r.focusAction(path, body)
                if (path == "/api/focus") activityChanged = false
                if (path.endsWith("/complete")) r.invalidateWorkspace()
                playDayoraSound(context, if (path.endsWith("/complete") || path.endsWith("/next")) R.raw.dayora_phase else R.raw.dayora_switch)
            }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                error = if (e is HttpFailure && e.status in 400..499) e.message.orEmpty().removePrefix("HTTP ${e.status}: ").take(200) else "Request not confirmed. Refresh before retrying; it may have reached the server. ${e.message.orEmpty()}"
            } finally { busy = false }
        }
    }
    fun refresh() {
        if (busy || !online) return
        busy = true
        scope.launch {
            try { r.sync(); error = "" }
            catch (e: Exception) {
                if (e is CancellationException) throw e
                error = "Refresh failed. Saved sessions retained. ${e.message.orEmpty()}"
            } finally { busy = false }
        }
    }
    val workspaceTasks = tasks.filter { it.optString("workspaceId") == workspaceId }
    val selectedTask = workspaceTasks.firstOrNull { isEligibleFocusTask(it, taskId) }
    val selectedHabit = habits.firstOrNull { it.optString("workspaceId") == workspaceId && it.optString("id") == habitId }
    fun startPayload(): JSONObject = JSONObject().put("mode", mode).put("workspaceId", workspaceId).apply {
        if (selectedHabit != null) put("habitId", selectedHabit.getString("id"))
        else selectedTask?.optString("id")?.takeIf{it.isNotBlank()}?.let{put("taskId",it)}
        if(mode=="POMODORO"){
            put("focusDurationMinutes",minutes)
            put("shortBreakDurationMinutes",shortBreakMinutes)
            put("longBreakDurationMinutes",longBreakMinutes)
        }
    }
    LaunchedEffect(workspaceId, taskId, workspaceTasks) { if (taskId.isNotEmpty() && selectedTask == null) taskId = "" }
    fun countUpSeconds(): Long {
        val now = java.time.LocalDateTime.now()
        val target = runCatching { LocalTime.parse(countUpTarget, DateTimeFormatter.ofPattern("HH:mm")) }.getOrNull() ?: return 0
        var finish = now.toLocalDate().atTime(target)
        if (!finish.isAfter(now)) finish = finish.plusDays(1)
        return (ChronoUnit.MILLIS.between(now, finish) + 999) / 1000
    }
    BoxWithConstraints(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val accent = MaterialTheme.colorScheme.primary
        // ponytail: blur decorative layers only; native Compose has no cross-version backdrop blur.
        Box(Modifier.align(Alignment.TopEnd).size(260.dp).blur(64.dp).background(Brush.radialGradient(listOf(accent.copy(.22f), Color.Transparent)), CircleShape))
        Box(Modifier.align(Alignment.BottomStart).size(220.dp).blur(56.dp).background(Brush.radialGradient(listOf(MaterialTheme.colorScheme.secondary.copy(.18f), Color.Transparent)), CircleShape))
        val compact = maxHeight < 620.dp || maxWidth < 360.dp
        Column(
            Modifier.widthIn(max = 540.dp).fillMaxWidth().imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 4.dp else 12.dp, vertical = if (compact) 8.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp, Alignment.CenterVertically)
        ) {
            if (error.isNotEmpty()) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            val running = active?.optString("state") == "RUNNING"
            val displayedSession = active ?: latest?.takeIf { it.optString("mode") == mode }
            val timer = focusTimer(displayedSession?.optLong("durationSeconds") ?: minutes * 60L, displayedSession?.optLong("activeDurationSeconds") ?: 0L, runningSinceMs, now)
            val normal = (displayedSession?.optString("mode") ?: mode) == "NORMAL"
            val display = if (normal) timer.elapsed else timer.remaining
            val progress by animateFloatAsState(timer.progress.coerceIn(0f, 1f), label = "focus progress")
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                val diameter = minOf(maxWidth, if (compact) 224.dp else 280.dp)
                val timerScale by animateFloatAsState(if (running) 1f else .97f, tween(280), label = "timer scale")
                val timerElevation by animateDpAsState(if (running) 18.dp else 10.dp, tween(280), label = "timer elevation")
                Surface(Modifier.size(diameter).graphicsLayer { scaleX = timerScale; scaleY = timerScale }, shape = CircleShape, color = MaterialTheme.colorScheme.surfaceContainerHigh, border = BorderStroke(2.dp, accent.copy(alpha = if (running) .38f else .22f)), shadowElevation = timerElevation) {
                    Box(contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(accent.copy(alpha = .12f), Color.Transparent))))
                        CircularProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxSize().padding(10.dp).semantics { contentDescription = "${(progress * 100).toInt()} percent complete" }, color = accent, trackColor = accent.copy(alpha = .12f), strokeWidth = 9.dp, strokeCap = StrokeCap.Round)
                        Column(Modifier.padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Surface(shape = RoundedCornerShape(20.dp), color = accent.copy(.12f)) {
                                Text(displayedSession?.optString("state") ?: "READY", Modifier.padding(horizontal = 12.dp, vertical = 5.dp), color = accent, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            }
                            Text(formatFocusCounter(display, normal), style = MaterialTheme.typography.displaySmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
                            val activityTitle = if (active == null) selectedHabit?.optString("name") ?: selectedTask?.optString("title")
                            else if (!active.isNull("habitId")) {
                                habits.firstOrNull { it.optString("id") == active.optString("habitId") }?.optString("name") ?: "Habit"
                            } else tasks.firstOrNull { it.optString("id") == active.optString("taskId") }?.optString("title")
                            if (active == null) TextButton({ picking = true }, enabled = !busy, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)) {
                                Text(activityTitle ?: "Choose activity", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                            } else if (activityTitle != null) Text(activityTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface.copy(.42f), border = BorderStroke(1.dp, Color.White.copy(.45f))) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(4.dp)) {
                    listOf("NORMAL" to "Count up", "POMODORO" to "Pomodoro").forEachIndexed { index, (value, label) ->
                        SegmentedButton(selected = (active?.optString("mode") ?: mode) == value, onClick = { mode = value }, enabled = active == null && !busy,
                            shape = SegmentedButtonDefaults.itemShape(index, 2),
                            colors = SegmentedButtonDefaults.colors(activeContainerColor = accent.copy(.18f), inactiveContainerColor = Color.Transparent),
                            icon = { Icon(if (value == "NORMAL") Icons.Filled.Timer else Icons.Filled.AvTimer, null, Modifier.size(18.dp)) }) { Text(label) }
                    }
                }
            }
            habitCheckIn?.let { candidate ->
                Surface(shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surface) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(candidate.optString("name"), fontWeight = FontWeight.SemiBold)
                            Text(candidate.optString("date"), style = MaterialTheme.typography.bodySmall)
                        }
                        if (candidate.optBoolean("checkedIn")) Text("Checked in")
                        else OutlinedButton(enabled = online && !checkingIn, onClick = {
                            val selectedWorkspace = workspaceId
                            checkingIn = true
                            habitError = ""
                            scope.launch {
                                try {
                                    r.workspaceMutation("POST", "/api/focus/${candidate.getString("sessionId")}/habit-check-in", JSONObject())
                                    if (workspaceId == selectedWorkspace && habitCheckIn === candidate) {
                                        habitCheckIn = JSONObject(candidate.toString()).put("checkedIn", true)
                                    }
                                } catch (e: Exception) {
                                    if (e is CancellationException) throw e
                                    habitError = "Could not check in this habit. Try again."
                                } finally { checkingIn = false }
                            }
                        }) { Text("Check in habit") }
                    }
                }
            }
            if (habitError.isNotEmpty()) Text(habitError, color = MaterialTheme.colorScheme.error)
            val enabled = online && loaded && !busy && error.isEmpty()
            Surface(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(28.dp),
                color = Color.White.copy(alpha = .26f),
                border = BorderStroke(1.dp, Color.White.copy(alpha = .42f)),
                tonalElevation = 2.dp
            ) {
                FlowRow(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Button(onClick = { if (active != null) { if (running) confirmAction = FocusConfirmation(active.getString("id"), "RUNNING", "pause") else request("/api/focus/${active.getString("id")}/resume") } else if (nextPhase != null && mode == "POMODORO") { request("/api/focus/${nextPhase.getString("id")}/next") } else if (mode == "NORMAL") { countUpTarget = LocalTime.now().plusHours(1).format(DateTimeFormatter.ofPattern("HH:mm")); choosingEndTime = true } else request("/api/focus", startPayload()) }, enabled = enabled && (active != null || workspaceId.isNotBlank()), modifier = Modifier.size(68.dp), shape = RoundedCornerShape(22.dp), colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), elevation = ButtonDefaults.buttonElevation(defaultElevation = 5.dp, pressedElevation = 1.dp), contentPadding = PaddingValues(0.dp)) {
                            Icon(if (active == null || !running) Icons.Filled.PlayArrow else Icons.Filled.Pause, if (active == null && nextPhase != null && mode == "POMODORO") "Start next phase" else if (active == null) "Start focus" else if (running) "Pause" else "Resume", Modifier.size(30.dp))
                        }
                    }
                    if (active != null) FilledTonalButton(
                        onClick = { confirmAction = FocusConfirmation(active.getString("id"), active.optString("state"), "complete") },
                        enabled = enabled,
                        modifier = Modifier.size(68.dp),
                        shape = RoundedCornerShape(22.dp),
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = .82f), contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                        elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp, pressedElevation = 0.dp),
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Icon(Icons.Filled.Check, "Finish", Modifier.size(30.dp))
                    }
                    if(active!=null) TextButton(
                        onClick={confirmAction=FocusConfirmation(active.getString("id"),active.optString("state"),"cancel")},
                        enabled=enabled
                    ){Text("Cancel session")}
                }
            }
        }
    }
    if (choosingEndTime) GlassDialog({ choosingEndTime = false }) {
        Text("Focus until", style = MaterialTheme.typography.headlineSmall)
        val initialTime = LocalTime.parse(countUpTarget)
        val timeState = rememberTimePickerState(initialHour = initialTime.hour, initialMinute = initialTime.minute, is24Hour = true)
        LaunchedEffect(timeState.hour, timeState.minute) { countUpTarget = "%02d:%02d".format(timeState.hour, timeState.minute) }
        TimePicker(timeState, Modifier.align(Alignment.CenterHorizontally))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton({ choosingEndTime = false }) { Text("Cancel") }
            Button(onClick = { choosingEndTime = false; request("/api/focus", startPayload().put("durationSeconds", countUpSeconds())) }, enabled = countUpSeconds() > 0) { Text("Start") }
        }
    }

    confirmAction?.let { captured -> GlassDialog({ confirmAction = null }) {
        Text(when(captured.action){"pause"->"Pause focus?";"cancel"->"Cancel session?";else->"Finish session?"}, style = MaterialTheme.typography.headlineSmall)
        Text(when(captured.action){"pause"->"Resume when you are ready.";"cancel"->"Keep this session in history without adding tracked time.";else->"Save your progress and end this session."}, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton({ confirmAction = null }) { Text("Keep working") }
            Button({
                val current = sessions.firstOrNull { it.optString("id") == captured.sessionId }
                confirmAction = null
                if (captured.matches(current?.optString("id"), current?.optString("state"))) request("/api/focus/${captured.sessionId}/${captured.action}") else error = "Session changed elsewhere. Refresh before retrying."
            }) { Text(when(captured.action){"pause"->"Pause";"cancel"->"Cancel session";else->"Finish"}) }
        }
    } }

    if (picking) GlassDialog({ picking = false }) {
        Text("Choose activity", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search tasks or habits") }, singleLine = true)
        TextButton({ taskId = ""; habitId = ""; activityChanged = true; picking = false }) { Text("No activity") }
        Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            workspaceTasks.filter { isEligibleFocusTask(it, it.optString("id")) && it.optString("title").contains(query, true) }.forEach { task ->
                Surface(onClick = { taskId = task.getString("id"); habitId = ""; activityChanged = true; picking = false },
                    color = MaterialTheme.colorScheme.surface.copy(.45f), shape = RoundedCornerShape(16.dp)) {
                    ListItem(headlineContent = { Text(task.optString("title")) }, supportingContent = { Text("Task") })
                }
            }
            habits.filter { it.optString("name").contains(query, true) }.forEach { habit ->
                Surface(onClick = { habitId = habit.getString("id"); taskId = ""; activityChanged = true; picking = false },
                    color = MaterialTheme.colorScheme.surface.copy(.45f), shape = RoundedCornerShape(16.dp)) {
                    ListItem(headlineContent = { Text(habit.optString("name")) }, supportingContent = { Text("Habit") })
                }
            }
        }
        TextButton({ picking = false }, Modifier.align(Alignment.End)) { Text("Close") }
    }
}
