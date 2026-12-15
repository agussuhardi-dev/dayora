package dev.agussuhardi.dayora

import android.Manifest
import android.app.Activity
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Colors
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import org.json.JSONObject

private val WatchColors = Colors(
    primary = Color(0xFF9D8BFF),
    primaryVariant = Color(0xFF7561D8),
    secondary = Color(0xFF8FE3B0),
    onPrimary = Color.Black,
    onSecondary = Color.Black,
    background = Color(0xFF101018),
    onBackground = Color.White,
    surface = Color(0xFF211E2D),
    onSurface = Color.White,
    error = Color(0xFFFF8F8F),
    onError = Color.Black,
)

@Composable
fun WatchApp() {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val store = remember { WatchStore(context) }
    val scope = rememberCoroutineScope()
    val revision by WatchStore.changes.collectAsState()
    val state = remember(revision) { store.read() }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var connected by remember { mutableStateOf(false) }
    var actionError by remember { mutableStateOf("") }
    var optionsOpen by remember { mutableStateOf(false) }
    var confirmCancel by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }

    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    suspend fun syncPhone(onlyPending: Boolean = false) {
        runCatching {
            val nodes = Wearable.getNodeClient(context).connectedNodes.await()
            connected = nodes.isNotEmpty()
            if (connected) {
                store.flush(context, onlyPending = onlyPending)
            }
        }.onFailure {
            if (it is CancellationException) throw it
            connected = false
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            syncPhone(onlyPending = false)
            delay(5_000L)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                now = System.currentTimeMillis()
                scope.launch { syncPhone(onlyPending = false) }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val session = state.optJSONObject("session")
    val active = session?.takeIf { it.optString("state") in setOf("RUNNING", "PAUSED") }
    val running = active?.optString("state") == "RUNNING"
    val mode = effectiveMode(state, active)
    val duration = effectiveDurationSeconds(state, mode, active)

    LaunchedEffect(running, active?.optString("id")) {
        now = System.currentTimeMillis()
        while (running) {
            delay(1_000L - (System.currentTimeMillis() % 1_000L))
            now = System.currentTimeMillis()
        }
    }

    val elapsed = active?.let { store.elapsed(it, now) } ?: 0L
    val shown = timerDisplay(mode, elapsed, duration)

    // When a running Pomodoro countdown hits 0:00, immediately sync so the server settles the phase.
    var settledZeroForId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(running, mode, shown, active?.optString("id")) {
        val activeId = active?.optString("id")
        if (running && mode == MODE_POMODORO && shown == 0L && activeId != null && settledZeroForId != activeId) {
            settledZeroForId = activeId
            syncPhone(onlyPending = false)
        }
    }

    DisposableEffect(running) {
        val window = (context as? Activity)?.window
        if (running) window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    // Vibrate & notify on server-driven state/phase completion transitions.
    var prevId by remember { mutableStateOf(session?.optString("id")) }
    var prevState by remember { mutableStateOf(session?.optString("state")) }
    var prevPhase by remember { mutableStateOf(session?.optString("phase")) }
    LaunchedEffect(session?.optString("id"), session?.optString("state"), session?.optString("phase")) {
        val id = session?.optString("id")
        val status = session?.optString("state")
        val phase = session?.optString("phase")
        val completed = status == "COMPLETED" ||
            (prevState == "RUNNING" && prevPhase == "FOCUS" && phase in setOf("SHORT_BREAK", "LONG_BREAK"))
        if (completed && (status != prevState || id != prevId || phase != prevPhase)) {
            vibrateWatch(context, 220L)
            notifyFocusComplete(context, phase)
        }
        prevId = id
        prevState = status
        prevPhase = phase
    }

    LaunchedEffect(active == null) {
        if (active == null) confirmCancel = false
    }
    LaunchedEffect(state.optBoolean("paired")) {
        if (!state.optBoolean("paired")) {
            optionsOpen = false
            confirmCancel = false
            confirmForget = false
        }
    }

    fun performAction(action: String) {
        actionError = ""
        runCatching {
            store.action(action)
            vibrateWatch(context, if (action == "complete") 180L else 45L)
            scope.launch { syncPhone(onlyPending = true) }
        }.onFailure {
            actionError = it.message ?: "Action failed"
        }
    }

    MaterialTheme(colors = WatchColors) {
        when {
            !state.optBoolean("paired") -> UnpairedScreen(
                state = state,
                connected = connected,
                onRequestPair = {
                    scope.launch {
                        runCatching { store.requestPairing(context) }
                            .onFailure { actionError = it.message ?: "Could not reach phone" }
                    }
                },
            )
            state.optString("commandError").isNotEmpty() -> CommandErrorScreen(
                state = state,
                confirmDiscard = confirmDiscard,
                onToggleDiscard = { confirmDiscard = it },
                onRetry = {
                    store.retryPending()
                    actionError = ""
                    scope.launch { syncPhone(onlyPending = true) }
                },
                onDiscard = {
                    store.discardPending()
                    confirmDiscard = false
                    actionError = ""
                    scope.launch { syncPhone(onlyPending = false) }
                },
            )
            confirmForget -> {
                BackHandler { confirmForget = false }
                ConfirmScreen(
                    title = "Forget this phone?",
                    subtitle = "Sync stops until you pair again from Dayora on your phone.",
                    confirmLabel = "Forget phone",
                    cancelLabel = "Keep paired",
                    destructive = true,
                    onConfirm = {
                        confirmForget = false
                        optionsOpen = false
                        vibrateWatch(context, 100L)
                        scope.launch { store.forgetAndNotify(context) }
                    },
                    onCancel = { confirmForget = false },
                )
            }
            confirmCancel -> {
                BackHandler { confirmCancel = false }
                ConfirmScreen(
                    title = "Cancel session?",
                    subtitle = "Progress from this session will not be counted.",
                    confirmLabel = "Cancel session",
                    cancelLabel = "Keep running",
                    destructive = true,
                    onConfirm = {
                        confirmCancel = false
                        optionsOpen = false
                        performAction("cancel")
                    },
                    onCancel = { confirmCancel = false },
                )
            }
            optionsOpen -> {
                BackHandler { optionsOpen = false }
                OptionsScreen(
                    state = state,
                    active = active,
                    mode = mode,
                    connected = connected,
                    onSelectMode = { chosen ->
                        store.update { it.put("selectedMode", chosen) }
                        optionsOpen = false
                    },
                    onCancelSession = { confirmCancel = true },
                    onSyncActivity = { scope.launch { syncPhone(onlyPending = true) } },
                    onForgetPhone = { confirmForget = true },
                    onBack = { optionsOpen = false },
                )
            }
            else -> TimerScreen(
                state = state,
                active = active,
                mode = mode,
                elapsed = elapsed,
                duration = duration,
                shown = shown,
                connected = connected,
                error = actionError.ifEmpty { state.optString("syncError") },
                onAction = ::performAction,
                onOpenOptions = { optionsOpen = true },
            )
        }
    }
}

@Composable
private fun UnpairedScreen(
    state: JSONObject,
    connected: Boolean,
    onRequestPair: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val claiming = state.has("token")
    val syncError = state.optString("syncError")

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colors.background),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    text = if (claiming) "Pairing with Dayora…" else "Connect Dayora",
                    style = MaterialTheme.typography.title3,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                Text(
                    text = when {
                        claiming -> "Confirming link with your phone"
                        syncError.isNotEmpty() -> syncError
                        else -> "Open Settings → Watch on your phone to pair"
                    },
                    style = MaterialTheme.typography.caption2,
                    color = if (syncError.isNotEmpty()) MaterialTheme.colors.error else Color.LightGray,
                    textAlign = TextAlign.Center,
                )
            }
            if (!claiming && connected) {
                item {
                    Chip(
                        onClick = onRequestPair,
                        label = { Text("Check connection") },
                        icon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                        colors = ChipDefaults.secondaryChipColors(),
                    )
                }
            }
        }
    }
}

@Composable
private fun CommandErrorScreen(
    state: JSONObject,
    confirmDiscard: Boolean,
    onToggleDiscard: (Boolean) -> Unit,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val pending = state.optJSONArray("queue")?.length() ?: 0

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colors.background),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text("Sync failed", style = MaterialTheme.typography.title3, textAlign = TextAlign.Center)
            }
            item {
                Text(
                    text = state.optString("commandError"),
                    style = MaterialTheme.typography.caption2,
                    color = MaterialTheme.colors.error,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                Text(
                    text = "$pending pending ${if (pending == 1) "change" else "changes"}",
                    style = MaterialTheme.typography.caption3,
                    color = Color.LightGray,
                    textAlign = TextAlign.Center,
                )
            }
            if (confirmDiscard) {
                item {
                    Text(
                        text = "Discard pending watch changes? Server state stays intact.",
                        style = MaterialTheme.typography.caption3,
                        textAlign = TextAlign.Center,
                    )
                }
                item {
                    Chip(
                        onClick = onDiscard,
                        label = { Text("Discard changes") },
                        colors = ChipDefaults.chipColors(
                            backgroundColor = MaterialTheme.colors.error,
                            contentColor = MaterialTheme.colors.onError,
                        ),
                    )
                }
                item {
                    Chip(
                        onClick = { onToggleDiscard(false) },
                        label = { Text("Keep changes") },
                        colors = ChipDefaults.secondaryChipColors(),
                    )
                }
            } else {
                item {
                    Chip(
                        onClick = onRetry,
                        label = { Text("Retry sync") },
                        icon = { Icon(Icons.Filled.Refresh, contentDescription = null) },
                    )
                }
                item {
                    Chip(
                        onClick = { onToggleDiscard(true) },
                        label = { Text("Discard pending") },
                        colors = ChipDefaults.secondaryChipColors(),
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfirmScreen(
    title: String,
    subtitle: String,
    confirmLabel: String,
    cancelLabel: String,
    destructive: Boolean = false,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colors.background),
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(title, style = MaterialTheme.typography.title3, textAlign = TextAlign.Center)
            }
            item {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.caption2,
                    color = Color.LightGray,
                    textAlign = TextAlign.Center,
                )
            }
            item {
                Chip(
                    onClick = onConfirm,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(confirmLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = if (destructive) {
                        ChipDefaults.chipColors(
                            backgroundColor = MaterialTheme.colors.error,
                            contentColor = MaterialTheme.colors.onError,
                        )
                    } else {
                        ChipDefaults.primaryChipColors()
                    },
                )
            }
            item {
                Chip(
                    onClick = onCancel,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(cancelLabel, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
        }
    }
}

@Composable
private fun OptionsScreen(
    state: JSONObject,
    active: JSONObject?,
    mode: String,
    connected: Boolean,
    onSelectMode: (String) -> Unit,
    onCancelSession: () -> Unit,
    onSyncActivity: () -> Unit,
    onForgetPhone: () -> Unit,
    onBack: () -> Unit,
) {
    val listState = rememberScalingLazyListState()
    val focusMinutes = state.optInt("focusMinutes", DEFAULT_FOCUS_MINUTES).coerceIn(1, 240)
    val pendingActivities = (state.optJSONArray("activityQueue")?.length() ?: 0) +
        (state.optJSONArray("sleepQueue")?.length() ?: 0)
    val activityLabel = if (pendingActivities == 0) "All synced" else "$pendingActivities pending"

    var dragX by remember { mutableFloatStateOf(0f) }

    Scaffold(
        timeText = { TimeText() },
        positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
    ) {
        ScalingLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colors.background)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragX = 0f },
                        onHorizontalDrag = { _, amount -> dragX += amount },
                        onDragEnd = { if (dragX > size.width * 0.2f) onBack() },
                    )
                },
            state = listState,
            horizontalAlignment = Alignment.CenterHorizontally,
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item {
                Text(
                    text = if (active == null) "Timer mode" else "Focus options",
                    style = MaterialTheme.typography.title3,
                    textAlign = TextAlign.Center,
                )
            }
            if (active == null) {
                item {
                    Chip(
                        onClick = { onSelectMode(MODE_POMODORO) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Pomodoro") },
                        secondaryLabel = { Text("$focusMinutes min focus") },
                        icon = { Icon(Icons.Filled.Timer, contentDescription = null) },
                        colors = if (mode == MODE_POMODORO) {
                            ChipDefaults.primaryChipColors()
                        } else {
                            ChipDefaults.secondaryChipColors()
                        },
                    )
                }
                item {
                    Chip(
                        onClick = { onSelectMode(MODE_NORMAL) },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Count up") },
                        secondaryLabel = { Text("Open stopwatch") },
                        icon = { Icon(Icons.Filled.PlayArrow, contentDescription = null) },
                        colors = if (mode == MODE_NORMAL) {
                            ChipDefaults.primaryChipColors()
                        } else {
                            ChipDefaults.secondaryChipColors()
                        },
                    )
                }
            } else {
                item {
                    Chip(
                        onClick = onCancelSession,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Cancel session") },
                        icon = { Icon(Icons.Filled.Close, contentDescription = null) },
                        colors = ChipDefaults.chipColors(
                            backgroundColor = MaterialTheme.colors.error.copy(alpha = 0.2f),
                            contentColor = MaterialTheme.colors.error,
                        ),
                    )
                }
            }
            item {
                Chip(
                    onClick = { if (pendingActivities > 0 && connected) onSyncActivity() },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Activity sync") },
                    secondaryLabel = { Text(activityLabel) },
                    icon = { Icon(Icons.Filled.Bedtime, contentDescription = null) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            item {
                Chip(
                    onClick = onForgetPhone,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Forget phone") },
                    icon = { Icon(Icons.Filled.LinkOff, contentDescription = null) },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
            item {
                Chip(
                    onClick = onBack,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Back to timer") },
                    colors = ChipDefaults.secondaryChipColors(),
                )
            }
        }
    }
}

@Composable
private fun TimerScreen(
    state: JSONObject,
    active: JSONObject?,
    mode: String,
    elapsed: Long,
    duration: Long,
    shown: Long,
    connected: Boolean,
    error: String,
    onAction: (String) -> Unit,
    onOpenOptions: () -> Unit,
) {
    val countUp = mode == MODE_NORMAL
    val sessionState = active?.optString("state")
    val phase = active?.optString("phase", "FOCUS") ?: "FOCUS"
    val focusMinutes = state.optInt("focusMinutes", DEFAULT_FOCUS_MINUTES).coerceIn(1, 240)
    val completedToday = state.optInt("completedToday", 0)
    val pendingOps = state.optJSONArray("queue")?.length() ?: 0
    val ringProgress = when {
        active == null -> 0f
        countUp -> 1f
        else -> progress(elapsed, duration)
    }

    var dragX by remember { mutableFloatStateOf(0f) }

    Scaffold(
        timeText = { TimeText() },
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colors.background)
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { dragX = 0f },
                        onHorizontalDrag = { _, amount -> dragX += amount },
                        onDragEnd = { if (dragX < -size.width * 0.2f) onOpenOptions() },
                    )
                },
            contentAlignment = Alignment.Center,
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(5.dp)
            ) {
                val stroke = 5.dp.toPx()
                val side = minOf(size.width, size.height) - stroke
                val topLeft = Offset((size.width - side) / 2f, (size.height - side) / 2f)
                val arcSize = Size(side, side)
                // Leave a clean gap at the top (-115° to -65°) so TimeText never collides with the ring.
                val startAngle = -65f
                val totalSweep = 310f
                drawArc(
                    color = Color(0xFF2B273C),
                    startAngle = startAngle,
                    sweepAngle = totalSweep,
                    useCenter = false,
                    topLeft = topLeft,
                    size = arcSize,
                    style = Stroke(width = stroke, cap = StrokeCap.Round),
                )
                if (ringProgress > 0f) {
                    val activeColor = when {
                        countUp -> Color(0xFF9D8BFF).copy(alpha = if (sessionState == "RUNNING") 0.65f else 0.35f)
                        phase == "SHORT_BREAK" || phase == "LONG_BREAK" -> Color(0xFF8FE3B0)
                        else -> Color(0xFF9D8BFF)
                    }
                    drawArc(
                        color = activeColor,
                        startAngle = startAngle,
                        sweepAngle = totalSweep * ringProgress,
                        useCenter = false,
                        topLeft = topLeft,
                        size = arcSize,
                        style = Stroke(width = stroke, cap = StrokeCap.Round),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth(0.84f)
                    .padding(top = 18.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                // Status / mode pill
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenOptions() }
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                        .semantics { contentDescription = if (active == null) "Select timer mode" else "Focus options" },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(
                                color = if (connected) Color(0xFF8FE3B0) else Color(0xFF7B788A),
                                shape = CircleShape,
                            )
                    )
                    Text(
                        text = if (active == null) {
                            if (mode == MODE_POMODORO) "Pomodoro · ${focusMinutes}m" else "Count up"
                        } else {
                            formatPhaseLabel(phase, sessionState)
                        },
                        style = MaterialTheme.typography.caption2,
                        color = Color(0xFFD6D2E8),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Live timer display
                Text(
                    text = formatWatchTimer(shown, countUp = countUp),
                    style = MaterialTheme.typography.display2.copy(
                        fontWeight = FontWeight.SemiBold,
                        fontFeatureSettings = "tnum",
                        letterSpacing = (-0.5).sp,
                    ),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    modifier = Modifier.semantics {
                        contentDescription = "${shown / 60} minutes ${shown % 60} seconds ${if (countUp) "elapsed" else "remaining"}"
                    },
                )

                Spacer(Modifier.height(6.dp))

                // Primary control buttons
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val primaryAction = when {
                        active == null -> "start"
                        sessionState == "RUNNING" -> "pause"
                        else -> "resume"
                    }
                    val primaryLabel = when (primaryAction) {
                        "start" -> "Start focus"
                        "pause" -> "Pause"
                        else -> "Resume"
                    }
                    Button(
                        onClick = { onAction(primaryAction) },
                        modifier = Modifier
                            .size(48.dp)
                            .semantics { contentDescription = primaryLabel },
                        shape = CircleShape,
                    ) {
                        Icon(
                            imageVector = if (primaryAction == "pause") Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = primaryLabel,
                        )
                    }
                    if (active != null) {
                        Button(
                            onClick = { onAction("complete") },
                            modifier = Modifier
                                .size(48.dp)
                                .semantics { contentDescription = "Complete focus" },
                            shape = CircleShape,
                            colors = ButtonDefaults.secondaryButtonColors(),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "Complete focus",
                            )
                        }
                    }
                }

                Spacer(Modifier.height(6.dp))

                if (error.isNotEmpty()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.caption3,
                        color = MaterialTheme.colors.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    val statusLine = when {
                        pendingOps > 0 && !connected -> "Saved on watch · $pendingOps pending"
                        !connected -> "Saved on watch"
                        else -> "$completedToday ${if (completedToday == 1) "session" else "sessions"} today"
                    }
                    Text(
                        text = statusLine,
                        style = MaterialTheme.typography.caption3,
                        color = Color(0xFFA7A3BA),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenOptions() }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Tune,
                        contentDescription = null,
                        modifier = Modifier.size(11.dp),
                        tint = Color(0xFF8C88A0),
                    )
                    Spacer(Modifier.width(1.dp))
                    Text(
                        text = "Options",
                        style = MaterialTheme.typography.caption3,
                        color = Color(0xFF8C88A0),
                    )
                }
            }
        }
    }
}

private fun vibrateWatch(context: Context, durationMs: Long) {
    val effect = VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator?.vibrate(effect)
    } else {
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)?.vibrate(effect)
    }
}

private fun notifyFocusComplete(context: Context, phase: String?) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
    ) return

    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    manager.createNotificationChannel(
        NotificationChannel("focus", "Focus", NotificationManager.IMPORTANCE_DEFAULT)
    )
    val title = when (phase) {
        "SHORT_BREAK" -> "Break time"
        "LONG_BREAK" -> "Long break"
        else -> "Focus complete"
    }
    val text = when (phase) {
        "SHORT_BREAK", "LONG_BREAK" -> "Nice focus round. Step back for a moment."
        else -> "Nice work. Take a breath."
    }
    val notification = NotificationCompat.Builder(context, "focus")
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(title)
        .setContentText(text)
        .setAutoCancel(true)
        .build()
    manager.notify(7, notification)
}
