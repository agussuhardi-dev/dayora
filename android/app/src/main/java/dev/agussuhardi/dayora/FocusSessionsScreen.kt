package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
fun FocusSessionsScreen(r: Repository, workspaceId: String) {
    val result = workspaceResult(r) { r.getRecords("/api/focus/history?workspaceId=$workspaceId") }
    val changes by r.changed.collectAsState()
    var cached by remember { mutableStateOf(emptyList<JSONObject>()) }
    LaunchedEffect(changes, workspaceId) { cached = r.list("focus").filter { it.field("workspaceId") == workspaceId } }

    var period by rememberSaveable { mutableIntStateOf(1) }
    val zone = ZoneId.systemDefault()
    val from = LocalDate.now(zone).minusDays(period - 1L).atStartOfDay(zone).toInstant()
    val sessions = (result.data ?: cached).filter { !Instant.parse(it.getString("startedAt")).isBefore(from) }
        .sortedByDescending { Instant.parse(it.getString("startedAt")) }
    val completed = sessions.count { it.field("state") == "COMPLETED" }
    val minutes = sessions.filter { it.field("state") == "COMPLETED" && it.field("phase") == "FOCUS" }
        .sumOf { it.optLong("activeDurationSeconds") } / 60
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.session_hourglass_poster, "Focus history", "$completed completed sessions · $minutes min focused") {
                FilledTonalIconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh focus history") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(1 to "Today", 7 to "7 days", 30 to "30 days").forEach { (days, label) ->
                    FilterChip(period == days, { period = days }, { Text(label) })
                }
            }
        }
        item { WorkspaceStatus(result) }
        if (sessions.isEmpty() && !result.loading) item {
            GlassCard(Modifier.fillMaxWidth()) { Text("No focus sessions in this period.") }
        }
        items(sessions, key = { it.getString("id") }) { session ->
            val phase = when (session.field("phase")) {
                "SHORT_BREAK" -> "Short break"
                "LONG_BREAK" -> "Long break"
                else -> if (session.field("mode") == "POMODORO") "Pomodoro focus" else "Count Up"
            }
            val date = Instant.parse(session.getString("startedAt")).atZone(zone)
                .format(DateTimeFormatter.ofPattern("d MMM · HH:mm"))
            val state = session.field("state").lowercase().replaceFirstChar(Char::uppercase)
            ListItem(
                headlineContent = { Text(phase) },
                supportingContent = { Text("$date · $state") },
                leadingContent = { Icon(Icons.Filled.Timer, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { Text(formatFocusCounter(session.optLong("activeDurationSeconds"), true), style = MaterialTheme.typography.bodyMedium) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)
            )
        }
    }
}
