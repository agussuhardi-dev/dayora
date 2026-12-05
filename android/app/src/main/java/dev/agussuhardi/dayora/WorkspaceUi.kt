package dev.agussuhardi.dayora

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.widget.ImageView
import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

internal fun JSONObject.field(name: String): String = if (isNull(name)) "" else optString(name)
internal fun JSONObject.recordPath(collection: String) = "$collection/${getString("id")}?baseRevision=${getLong("revision")}"
internal fun JSONArray.records() = List(length()) { getJSONObject(it) }
internal suspend fun Repository.getRecords(path: String) = JSONArray(request("GET", path)).records()
internal suspend fun Repository.getRecord(path: String) = JSONObject(request("GET", path))
internal suspend fun Repository.taskPages(workspaceId: String? = null): List<JSONObject> = buildList {
    val workspace = workspaceId?.let { "&workspaceId=${queryValue(it)}" }.orEmpty()
    var page = 0
    do {
        val result = getRecord("/api/tasks?page=$page&size=100$workspace")
        addAll(result.getJSONArray("content").records())
        page++
    } while (page < result.optInt("totalPages", 1))
}
internal fun queryValue(value: String): String = java.net.URLEncoder.encode(value, Charsets.UTF_8.name())

internal class PageAction(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
    fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: HttpFailure) {
                error = if (e.status == 409) "This item changed. Refresh and open it again."
                else if (e.status in 400..499) "Dayora could not save these details (${e.status})."
                else "Save could not be confirmed. Refresh before trying again."
            }
            catch (e: java.io.IOException) { error = "Connection interrupted. Refresh before trying again." }
            catch (e: Exception) { error = e.message ?: "Could not finish this action." }
            finally { busy = false }
        }
    }
}

@Composable
internal fun rememberPageAction(): PageAction {
    val scope = rememberCoroutineScope()
    return remember(scope) { PageAction(scope) }
}

internal class WorkspaceResult<T> {
    var data by mutableStateOf<T?>(null)
    var error by mutableStateOf("")
    var loading by mutableStateOf(true)
    var refresh by mutableIntStateOf(0)
}

@Composable
internal fun <T> workspaceResult(r: Repository, filter: Any? = null, load: suspend () -> T): WorkspaceResult<T> {
    val changes by r.workspaceChanges.collectAsState()
    val result = remember(r, filter) { WorkspaceResult<T>() }
    LaunchedEffect(result, changes, result.refresh) {
        result.loading = true
        result.error = ""
        try { result.data = load() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { result.error = "Could not refresh from Dayora. Check your connection and retry." }
        finally { result.loading = false }
    }
    return result
}

@Composable
internal fun WorkspaceStatus(result: WorkspaceResult<*>, action: PageAction? = null) {
    if (result.loading) WorkspaceLoading()
    if (result.error.isNotBlank()) {
        GlassCard(Modifier.fillMaxWidth()) {
            Text(result.error, color = MaterialTheme.colorScheme.error)
            OutlinedButton({ result.refresh++ }) { Text("Retry") }
        }
    }
    if (!action?.error.isNullOrBlank()) Text(action!!.error, color = MaterialTheme.colorScheme.error)
}

@Composable
private fun WorkspaceLoading() {
    val resources = LocalContext.current.resources
    val animated = remember(resources) {
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) null else runCatching {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(resources, R.raw.dayora_loading)) as? AnimatedImageDrawable
        }.getOrNull()
    }
    val tint = MaterialTheme.colorScheme.primary.toArgb()
    DisposableEffect(animated) { onDispose { animated?.stop() } }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (animated != null) AndroidView(
            factory = { context -> ImageView(context).apply { setImageDrawable(animated); animated.start() } },
            modifier = Modifier.size(width = 40.dp, height = 24.dp),
            update = { it.setColorFilter(tint) }
        )
        Text("Loading…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun Modifier.dayoraEntrance(slide: Boolean = false): Modifier {
    var shown by remember { mutableStateOf(!android.animation.ValueAnimator.areAnimatorsEnabled()) }
    LaunchedEffect(Unit) { shown = true }
    val progress by animateFloatAsState(if (shown) 1f else 0f, tween(360), label = "Dayora entrance")
    return graphicsLayer {
        alpha = .65f + .35f * progress
        translationY = if (slide) 7.dp.toPx() * (1f - progress) else 0f
    }
}

@Composable
internal fun PhotoHeader(
    @DrawableRes photo: Int,
    title: String,
    detail: String? = null,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    trailing: @Composable (() -> Unit)? = null
) {
    val solid = LocalSolidSurfaces.current
    Surface(modifier.fillMaxWidth().dayoraEntrance(slide = true), shape = RoundedCornerShape(24.dp), color = Color(0xFF251F37)) {
        Box {
            if (!solid) Image(
                painterResource(photo), null, Modifier.matchParentSize(),
                contentScale = ContentScale.Crop
            )
            Row(
                Modifier.fillMaxWidth().heightIn(min = if (compact) 78.dp else 132.dp).background(
                    Brush.horizontalGradient(0f to Color(0xF5231C35), .54f to Color(0xD9251C43), 1f to Color(0x70251C43))
                ).padding(horizontal = 20.dp, vertical = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(title, Modifier.semantics { heading() }, color = Color.White,
                        style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall)
                    if (!detail.isNullOrBlank()) Text(detail, color = Color(0xFFEFE9F9), style = MaterialTheme.typography.bodyMedium)
                }
                trailing?.invoke()
            }
        }
    }
}

@Composable
internal fun FeatureRow(icon: ImageVector, title: String, detail: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
        ListItem(
            headlineContent = { Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            supportingContent = { Text(detail, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            leadingContent = {
                Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                    Icon(icon, null, Modifier.padding(11.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
            },
            trailingContent = { Icon(Icons.Filled.ChevronRight, null) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FeatureSheet(title: String, action: PageAction, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { it != SheetValue.Hidden || !action.busy })
    ModalBottomSheet(onDismissRequest = { if (!action.busy) close() }, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
                .padding(start = 22.dp, end = 22.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                IconButton(close, enabled = !action.busy) { Icon(Icons.Filled.Close, "Close") }
            }
            content()
            if (action.error.isNotBlank()) Text(action.error, color = MaterialTheme.colorScheme.error)
            if (action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

@Composable
internal fun DeleteConfirmation(
    label: String,
    busy: Boolean,
    cancel: () -> Unit,
    message: String = "This change applies to the workspace on all devices.",
    confirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        title = { Text("Delete $label?") },
        text = { Text(message) },
        confirmButton = { TextButton(confirm, enabled = !busy) { Text("Delete", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(cancel, enabled = !busy) { Text("Cancel") } }
    )
}

internal fun playDayoraSound(context: Context, @RawRes resource: Int) {
    if (!context.getSharedPreferences("visual-accessibility", 0).getBoolean("effects", false)) return
    val audio = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    val player = MediaPlayer.create(context.applicationContext, resource, audio, 0) ?: return
    player.setVolume(.32f, .32f)
    player.setOnCompletionListener { it.release() }
    player.setOnErrorListener { media, _, _ -> media.release(); true }
    try { player.start() } catch (_: IllegalStateException) { player.release() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DateField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    var picking by remember { mutableStateOf(false) }
    val selected = remember(value) { runCatching { java.time.LocalDate.parse(value) }.getOrNull() }
    val display = selected?.format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy")).orEmpty()
    OutlinedTextField(
        display, {}, modifier, label = { Text(label) }, readOnly = true, singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium,
        trailingIcon = { IconButton({ picking = true }) { Icon(Icons.Filled.CalendarToday, "Choose $label") } }
    )
    if (picking) {
        CalendarDateDialog(
            selected ?: LocalDate.now(),
            onDismiss = { picking = false },
            onSelect = { onChange(it.toString()) },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CalendarDateDialog(
    selected: LocalDate,
    onDismiss: () -> Unit,
    onSelect: (LocalDate) -> Unit,
    latestDate: LocalDate? = null,
    showModeToggle: Boolean = true,
) {
    val selectable = remember(latestDate) {
        object : SelectableDates {
            override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                latestDate == null || Instant.ofEpochMilli(utcTimeMillis).atOffset(ZoneOffset.UTC).toLocalDate() <= latestDate
            override fun isSelectableYear(year: Int): Boolean = latestDate == null || year <= latestDate.year
        }
    }
    val state = rememberDatePickerState(
        initialSelectedDateMillis = selected.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
        selectableDates = selectable,
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton({
            state.selectedDateMillis?.let { onSelect(Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate()) }
            onDismiss()
        }, enabled = state.selectedDateMillis != null) { Text("Select") } },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } },
    ) { DatePicker(state, showModeToggle = showModeToggle) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalTimestampFields(label: String, value: String, onChange: (String) -> Unit) {
    val date = value.substringBefore("T")
    val time = value.substringAfter("T", "09:00")
    var pickingTime by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        DateField("$label date", date, { onChange("${it}T$time") }, Modifier.weight(1.4f))
        OutlinedTextField(time, {}, Modifier.weight(1f), label = { Text("$label time") }, readOnly = true, singleLine = true,
            trailingIcon = { IconButton({ pickingTime = true }) { Icon(Icons.Filled.Schedule, "Choose $label time") } })
    }
    if (pickingTime) {
        val current = runCatching { java.time.LocalTime.parse(time) }.getOrElse { java.time.LocalTime.of(9, 0) }
        val state = rememberTimePickerState(current.hour, current.minute, is24Hour = true)
        AlertDialog(
            onDismissRequest = { pickingTime = false },
            title = { Text("$label time") },
            text = { TimePicker(state) },
            confirmButton = { TextButton({
                onChange("${date}T${java.time.LocalTime.of(state.hour, state.minute)}")
                pickingTime = false
            }) { Text("Select") } },
            dismissButton = { TextButton({ pickingTime = false }) { Text("Cancel") } }
        )
    }
}

internal fun parseLocalTimestamp(input: String, zone: java.time.ZoneId): java.time.Instant {
    val dateTime = java.time.LocalDateTime.parse(input)
    val offset = zone.rules.getValidOffsets(dateTime).firstOrNull() ?: throw IllegalArgumentException("Choose a time that exists in ${zone.id}.")
    return dateTime.toInstant(offset)
}

@Composable
internal fun RecordPicker(label: String, records: List<JSONObject>, selected: String, onSelect: (String) -> Unit, name: String) {
    var open by remember { mutableStateOf(false) }
    val selection = records.firstOrNull { it.field("id") == selected }?.field(name) ?: if (selected.isBlank()) "None" else "Linked item"
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton({ open = true }, modifier = Modifier.fillMaxWidth()) {
            Text("$label · $selection", Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Filled.ExpandMore, null)
        }
        DropdownMenu(open, { open = false }, Modifier.heightIn(max = 320.dp)) {
            DropdownMenuItem(text = { Text("None") }, onClick = { onSelect(""); open = false })
            records.forEach { record ->
                DropdownMenuItem(text = { Text(record.field(name), maxLines = 2) },
                    onClick = { onSelect(record.field("id")); open = false })
            }
        }
    }
}
