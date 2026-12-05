package dev.agussuhardi.dayora

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.PieChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val periodDate = DateTimeFormatter.ofPattern("d MMM yyyy")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnalyticsTimePie(
    period: AnalyticsPiePeriod, dateRange: AnalyticsDateRange, today: LocalDate, result: WorkspaceResult<AnalyticsTotals>,
    selectPeriod: (AnalyticsPiePeriod) -> Unit, selectDate: (LocalDate) -> Unit,
) {
    val dateLabel = if (dateRange.start == dateRange.end) dateRange.start.format(periodDate)
        else "${dateRange.start.format(periodDate)} – ${dateRange.end.format(periodDate)}"
    val next = period.shift(dateRange.start, 1)

    GlassCard(Modifier.fillMaxWidth().dayoraEntrance()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.PieChart, null, tint = MaterialTheme.colorScheme.primary)
            Text("Time breakdown", style = MaterialTheme.typography.titleLarge)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (option in AnalyticsPiePeriod.entries) {
                FilterChip(period == option, { selectPeriod(option) }, { Text(option.label) })
            }
        }
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton({ selectDate(period.shift(dateRange.start, -1)) }) {
                Icon(Icons.Filled.ChevronLeft, "Previous chart period")
            }
            Text(dateLabel, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            IconButton({ selectDate(next) }, enabled = next <= today) {
                Icon(Icons.Filled.ChevronRight, "Next chart period")
            }
        }
        WorkspaceStatus(result)
        result.data?.let { totals ->
            val slices = listOf(
                PieSlice("Focus", totals.focus, MaterialTheme.colorScheme.primary),
                PieSlice("Manual", totals.manual, MaterialTheme.colorScheme.tertiary),
                PieSlice("Habit · Account", totals.habitTime, MaterialTheme.colorScheme.secondary),
            )
            val recorded = slices.sumOf { it.seconds }
            if (recorded > 0) {
                PieBreakdown(slices, recorded, dateRange)
            } else {
                Text("No time recorded in this period.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private data class PieSlice(val label: String, val seconds: Long, val color: Color)

@Composable
private fun PieBreakdown(slices: List<PieSlice>, total: Long, range: AnalyticsDateRange) {
    var selected by rememberSaveable(range.start.toString(), range.end.toString()) { mutableIntStateOf(-1) }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(172.dp)) {
            var start = -90f
            slices.forEachIndexed { index, slice ->
                val sweep = (360.0 * slice.seconds / total).toFloat()
                if (sweep > 0f) {
                    val color = slice.color.copy(alpha = if (selected == -1 || selected == index) 1f else .35f)
                    drawArc(color, start, sweep, useCenter = true)
                }
                start += sweep
            }
        }
    }
    Text("${analyticsDuration(total)} recorded", style = MaterialTheme.typography.titleMedium)
    Column(Modifier.fillMaxWidth().selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        slices.forEachIndexed { index, slice ->
            val active = selected == index
            val percent = String.format(Locale.getDefault(), "%.1f%%", 100.0 * slice.seconds / total)
            val background = if (active) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent
            Row(
                Modifier.fillMaxWidth().background(background, RoundedCornerShape(10.dp))
                    .selectable(active, enabled = slice.seconds > 0, role = Role.RadioButton,
                        onClick = { selected = if (active) -1 else index })
                    .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(Modifier.size(10.dp).background(slice.color, CircleShape))
                Text(slice.label, Modifier.weight(1f))
                Text(analyticsDuration(slice.seconds), style = MaterialTheme.typography.bodyMedium)
                Text(percent, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
