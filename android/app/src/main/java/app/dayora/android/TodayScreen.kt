package app.dayora.android

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Today(r: Repository, navigate: (String) -> Unit, blockerEnabled: Boolean) {
    val greeting = when (LocalTime.now().hour) {
        in 0..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val counter = workspaceResult(r) { r.getRecord("/api/habit-counter") }
    val context = LocalContext.current
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val compact = maxWidth < 360.dp || maxHeight < 610.dp
        Column(
            Modifier.widthIn(max = 620.dp).fillMaxSize()
                .padding(horizontal = if (compact) 12.dp else 20.dp, vertical = if (compact) 8.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            PhotoHeader(R.drawable.dayora_morning, greeting, LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM"))) {
                FilledTonalIconButton({ navigate("Sessions") }) { Icon(Icons.Filled.History, "Focus history") }
            }
            if (!blockerEnabled) {
                AssistChip(
                    onClick = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) },
                    label = { Text("Set up app blocking") },
                    leadingIcon = { Icon(Icons.Filled.Shield, null, Modifier.size(18.dp)) }
                )
            }
            PrimaryTabRow(selectedTabIndex = tab) {
                Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Focus") })
                Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Habit Counter") })
            }
            if (tab == 0) FocusScreen(r, { navigate("Sessions") }, Modifier.weight(1f),
                habitCounterRunning = counter.data?.optJSONObject("current") != null)
            else HabitCounterScreen(r, counter, { navigate("Habits") }, Modifier.weight(1f))
        }
    }
}
