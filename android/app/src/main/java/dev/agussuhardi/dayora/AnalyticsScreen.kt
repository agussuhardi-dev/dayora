package dev.agussuhardi.dayora

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.time.DateTimeException
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

private data class AnalyticsReport(val summary: AnalyticsTotals, val days: List<AnalyticsDay>)
private val reportDate = DateTimeFormatter.ofPattern("d MMM yyyy")
private val chartDate = DateTimeFormatter.ofPattern("d MMM")
private const val PAGE_SIZE = 10

private fun JSONObject.analyticsTotals() = AnalyticsTotals(
    optLong("focusSeconds"), optLong("manualSeconds"), optLong("completedSessions"),
    optLong("completedTasks"), optLong("habitSeconds"), optLong("completedHabits"),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnalyticsScreen(r: Repository, workspaceId: String, openEntries: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var zone by rememberSaveable { mutableStateOf(ZoneId.systemDefault().id) }
    val today = LocalDate.now(ZoneId.of(zone))
    var from by rememberSaveable { mutableStateOf(today.minusDays(6).toString()) }
    var to by rememberSaveable { mutableStateOf(today.toString()) }
    var customRange by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable(from, to, zone) { mutableIntStateOf(0) }
    var pendingCsv by rememberSaveable(workspaceId) { mutableStateOf<String?>(null) }
    var exportMessage by remember(workspaceId) { mutableStateOf("") }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        val csv = pendingCsv
        pendingCsv = null
        if (uri != null && csv != null) scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri) ?: throw IOException("No output stream")
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(csv) }
                }
                exportMessage = "Analytics CSV saved."
            } catch (_: IOException) {
                exportMessage = "Could not save the CSV."
            } catch (_: SecurityException) {
                exportMessage = "Could not write to the selected file."
            }
        }
    }
    val result = workspaceResult(r, workspaceId to Triple(from, to, zone)) {
        val query = "from=$from&to=$to&timezone=${queryValue(zone)}&workspaceId=$workspaceId"
        coroutineScope {
            val summary = async { r.getRecord("/api/analytics/summary?$query").analyticsTotals() }
            val days = async {
                r.getRecords("/api/analytics/daily?$query").map {
                    AnalyticsDay(LocalDate.parse(it.getString("date")), it.analyticsTotals())
                }.sortedBy { it.date }
            }
            AnalyticsReport(summary.await(), days.await())
        }
    }
    var piePeriod by rememberSaveable { mutableStateOf(AnalyticsPiePeriod.DAY) }
    var pieAnchor by rememberSaveable(workspaceId, zone, to) { mutableStateOf(to) }
    val pieRange = piePeriod.range(LocalDate.parse(pieAnchor), today)
    val pieResult = workspaceResult(r, Triple(workspaceId, pieRange, zone to result.refresh)) {
        val query = "from=${pieRange.start}&to=${pieRange.end}&timezone=${queryValue(zone)}&workspaceId=$workspaceId"
        r.getRecord("/api/analytics/summary?$query").analyticsTotals()
    }
    val report = result.data
    val rows = report?.days.orEmpty().asReversed()
    val lastPage = ((rows.size - 1) / PAGE_SIZE).coerceAtLeast(0)
    val pageIndex = page.coerceIn(0, lastPage)
    val firstRow = pageIndex * PAGE_SIZE
    val visibleRows = rows.drop(firstRow).take(PAGE_SIZE)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_workspace, "Analytics") {
                FilledTonalIconButton({ result.refresh++ }, enabled = !result.loading) {
                    Icon(Icons.Filled.Refresh, "Refresh analytics")
                }
            }
        }
        item {
            GlassCard(Modifier.fillMaxWidth()) {
                Text("${LocalDate.parse(from).format(reportDate)} – ${LocalDate.parse(to).format(reportDate)}",
                    style = MaterialTheme.typography.titleMedium)
                Text(zone, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (length in listOf(7, 30, 90)) {
                        val start = today.minusDays(length - 1L).toString()
                        FilterChip(from == start && to == today.toString(), {
                            from = start
                            to = today.toString()
                        }, { Text("$length days") })
                    }
                    AssistChip({ customRange = true }, { Text("Custom range") },
                        leadingIcon = { Icon(Icons.Filled.DateRange, null, Modifier.size(18.dp)) })
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(openEntries) { Text("Time entries") }
                    TextButton(
                        onClick = {
                            if (report != null && rows.isNotEmpty()) {
                                exportMessage = ""
                                pendingCsv = analyticsCsv(report.days, zone)
                                try {
                                    export.launch("dayora-analytics-$from-to-$to.csv")
                                } catch (_: ActivityNotFoundException) {
                                    pendingCsv = null
                                    exportMessage = "No file picker is available."
                                }
                            }
                        },
                        enabled = rows.isNotEmpty() && !result.loading && result.error.isBlank() && pendingCsv == null,
                    ) {
                        Icon(Icons.Filled.Download, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Export CSV")
                    }
                }
                if (exportMessage.isNotEmpty()) Text(exportMessage, style = MaterialTheme.typography.bodySmall)
            }
        }
        item { WorkspaceStatus(result) }
        if (report != null) {
            item { AnalyticsOverview(report.summary) }
            item(key = "analytics-time-pie") {
                AnalyticsTimePie(piePeriod, pieRange, today, pieResult, { piePeriod = it }) { pieAnchor = it.toString() }
            }
            if (rows.isEmpty()) item {
                Text("No daily activity for this range.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                item { AnalyticsTrend(report.days) }
                item {
                    Text("Daily activity", style = MaterialTheme.typography.titleLarge)
                }
                if (lastPage > 0) item {
                    Row(
                        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        IconButton({ page = pageIndex - 1 }, enabled = pageIndex > 0) {
                            Icon(Icons.Filled.ChevronLeft, "Previous activity page")
                        }
                        Text("${firstRow + 1}–${firstRow + visibleRows.size} of ${rows.size} days")
                        IconButton({ page = pageIndex + 1 }, enabled = pageIndex < lastPage) {
                            Icon(Icons.Filled.ChevronRight, "Next activity page")
                        }
                    }
                }
                items(visibleRows, key = { it.date.toString() }) { day -> AnalyticsDayRow(day) }
            }
        }
    }

    if (customRange) AnalyticsRangeSheet(from, to, zone, { customRange = false }) { start, end, timezone ->
        from = start
        to = end
        zone = timezone
        customRange = false
    }
}

@Composable
private fun AnalyticsRangeSheet(from: String, to: String, zone: String, close: () -> Unit,
                                apply: (String, String, String) -> Unit) {
    val action = rememberPageAction()
    var start by rememberSaveable { mutableStateOf(from) }
    var end by rememberSaveable { mutableStateOf(to) }
    var timezone by rememberSaveable { mutableStateOf(zone) }
    var error by rememberSaveable { mutableStateOf("") }
    FeatureSheet("Report range", action, close) {
        DateField("From", start, { start = it }, Modifier.fillMaxWidth())
        DateField("To", end, { end = it }, Modifier.fillMaxWidth())
        OutlinedTextField(timezone, { timezone = it }, Modifier.fillMaxWidth(), label = { Text("Report time zone") }, singleLine = true)
        TextButton({ timezone = ZoneId.systemDefault().id }) { Text("Use device time zone") }
        if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
        Button({
            val range = ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(end))
            if (range !in 0..365) {
                error = "Choose a date range of 1–366 days."
            } else {
                try {
                    apply(start, end, ZoneId.of(timezone.trim()).id)
                } catch (_: DateTimeException) {
                    error = "Enter a valid time zone, for example Asia/Makassar."
                }
            }
        }, Modifier.fillMaxWidth()) { Text("Apply range") }
    }
}

@Composable
private fun AnalyticsOverview(totals: AnalyticsTotals) {
    GlassCard(Modifier.fillMaxWidth().dayoraEntrance()) {
        Text("Workspace", style = MaterialTheme.typography.titleMedium)
        AnalyticsMetric(Icons.Filled.Timer, "Focus time", analyticsDuration(totals.focus), "${totals.sessions} sessions")
        AnalyticsMetric(Icons.Filled.Schedule, "Manual time", analyticsDuration(totals.manual))
        AnalyticsMetric(Icons.Filled.TaskAlt, "Tasks done", totals.tasks.toString())
        HorizontalDivider()
        Text("Habits · Account", style = MaterialTheme.typography.titleMedium)
        AnalyticsMetric(Icons.Filled.Timelapse, "Habit time", analyticsDuration(totals.habitTime))
        AnalyticsMetric(Icons.Filled.CheckCircle, "Habit check-ins", totals.checkIns.toString())
    }
}

@Composable
private fun AnalyticsMetric(icon: ImageVector, label: String, value: String, detail: String? = null) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(icon, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.weight(1f)) {
            Text(label)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

private enum class TrendMetric(val label: String) {
    TIME("Focus & manual"), HABIT("Habit time"), TASKS("Tasks");

    fun values(totals: AnalyticsTotals): Pair<Long, Long> = when (this) {
        TIME -> totals.focus to totals.manual
        HABIT -> totals.habitTime to 0L
        TASKS -> totals.tasks to 0L
    }

    fun describe(totals: AnalyticsTotals): String = when (this) {
        TIME -> "Focus ${analyticsDuration(totals.focus)} · Manual ${analyticsDuration(totals.manual)}"
        HABIT -> "Habit time ${analyticsDuration(totals.habitTime)} · ${totals.checkIns} check-ins"
        TASKS -> "${totals.tasks} tasks done"
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AnalyticsTrend(days: List<AnalyticsDay>) {
    val buckets = remember(days) { analyticsBuckets(days) }
    var metric by rememberSaveable { mutableStateOf(TrendMetric.TIME) }
    var selected by rememberSaveable(days.first().date.toString(), days.last().date.toString()) {
        mutableIntStateOf(buckets.lastIndex)
    }
    val primary = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.tertiary
    val maxValue = buckets.maxOf { bucket -> metric.values(bucket.totals).let { it.first + it.second } }
    val detail = buckets[selected.coerceIn(buckets.indices)]

    GlassCard(Modifier.fillMaxWidth().dayoraEntrance()) {
        Text("Activity trend", style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in TrendMetric.entries) {
                FilterChip(metric == option, { metric = option }, { Text(option.label) })
            }
        }
        if (maxValue == 0L) {
            Text("No ${metric.label.lowercase()} recorded for this range.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            if (metric == TrendMetric.TIME) Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ChartLegend("Focus", primary)
                ChartLegend("Manual", secondary)
            }
            Row(Modifier.fillMaxWidth().height(120.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                buckets.forEachIndexed { index, bucket ->
                    val (first, second) = metric.values(bucket.totals)
                    val selectedColor = if (index == selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
                    Box(
                        Modifier.weight(1f).fillMaxHeight().background(selectedColor, RoundedCornerShape(5.dp))
                            .selectable(index == selected, role = Role.RadioButton, onClick = { selected = index })
                            .semantics { contentDescription = "${bucket.rangeLabel()}, ${metric.describe(bucket.totals)}" }
                            .padding(horizontal = 2.dp, vertical = 3.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        if (first + second == 0L) {
                            Box(Modifier.fillMaxWidth().height(2.dp).background(MaterialTheme.colorScheme.outlineVariant))
                        } else {
                            Column(Modifier.fillMaxWidth().fillMaxHeight((first + second).toFloat() / maxValue)) {
                                if (second > 0) Box(Modifier.fillMaxWidth().weight(second.toFloat()).background(secondary))
                                if (first > 0) Box(Modifier.fillMaxWidth().weight(first.toFloat()).background(primary))
                            }
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(days.first().date.format(chartDate), style = MaterialTheme.typography.labelSmall)
                Text(days.last().date.format(chartDate), style = MaterialTheme.typography.labelSmall)
            }
            Text(detail.rangeLabel(), style = MaterialTheme.typography.titleSmall)
            Text(metric.describe(detail.totals), style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun AnalyticsBucket.rangeLabel() =
    if (from == to) from.format(reportDate) else "${from.format(chartDate)} – ${to.format(reportDate)}"

@Composable
private fun ChartLegend(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.size(9.dp).background(color, RoundedCornerShape(2.dp)))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AnalyticsDayRow(day: AnalyticsDay) {
    val totals = day.totals
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(day.date.format(reportDate), style = MaterialTheme.typography.titleMedium)
            Text("Focus ${analyticsDuration(totals.focus)} · Manual ${analyticsDuration(totals.manual)}")
            Text("${totals.sessions} sessions · ${totals.tasks} tasks done", style = MaterialTheme.typography.bodySmall)
            Text("Habit ${analyticsDuration(totals.habitTime)} · ${totals.checkIns} check-ins",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
