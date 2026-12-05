package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal fun habitDurationLabel(totalMinutes: Int): String {
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours == 0 -> "$minutes min"
        minutes == 0 -> "$hours hr"
        else -> "$hours hr $minutes min"
    }
}

@Composable
internal fun HabitDurationPicker(current: Int, dismiss: () -> Unit, select: (Int) -> Unit) {
    val initial = if (current > 0) current else 15
    var hours by rememberSaveable { mutableIntStateOf(initial / 60) }
    var minutes by rememberSaveable { mutableIntStateOf(initial % 60) }
    val totalMinutes = hours * 60 + minutes

    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(16.dp).widthIn(max = 400.dp).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Daily time goal", style = MaterialTheme.typography.titleLarge)
                Surface(
                    Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Box(Modifier.padding(14.dp), contentAlignment = Alignment.Center) {
                        Text(habitDurationLabel(totalMinutes), style = MaterialTheme.typography.headlineSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer)
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    DurationUnitMenu("Hours", hours, 24, Modifier.weight(1f)) { choice ->
                        hours = choice
                        if (choice == 24) minutes = 0
                    }
                    DurationUnitMenu("Minutes", minutes, 59, Modifier.weight(1f), enabled = hours < 24) { minutes = it }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(dismiss) { Text("Cancel") }
                    Button({ select(totalMinutes) }, enabled = totalMinutes in 1..1440) { Text("Set duration") }
                }
            }
        }
    }
}

@Composable
private fun DurationUnitMenu(
    label: String, value: Int, maximum: Int, modifier: Modifier, enabled: Boolean = true, select: (Int) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium)
        Box {
            OutlinedButton(
                { expanded = true },
                Modifier.fillMaxWidth().semantics { contentDescription = "$label: $value" },
                enabled = enabled,
            ) {
                Text(value.toString(), Modifier.weight(1f))
                Icon(Icons.Filled.ExpandMore, null, Modifier.size(18.dp))
            }
            DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 260.dp)) {
                for (option in 0..maximum) {
                    DropdownMenuItem(
                        text = { Text(option.toString()) },
                        onClick = { select(option); expanded = false },
                        trailingIcon = if (option == value) ({ Icon(Icons.Filled.Check, null) }) else null,
                    )
                }
            }
        }
    }
}
