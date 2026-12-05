package dev.agussuhardi.dayora

import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun BatteryOptimizationSettings() {
    val context = LocalContext.current
    var battery by remember(context) {
        mutableStateOf(context.dayoraBatteryStatus())
    }
    var settingsError by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        battery = context.dayoraBatteryStatus()
        onPauseOrDispose { }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Filled.BatterySaver, null, tint = MaterialTheme.colorScheme.primary)
            Text("Battery optimization", style = MaterialTheme.typography.titleMedium)
        }
        Text(
            battery.label,
            style = MaterialTheme.typography.bodySmall,
            color = if (battery.ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(onClick = {
            settingsError = !context.openDayoraBatterySettings()
        }, modifier = Modifier.fillMaxWidth()) { Text("Open battery settings") }
        OutlinedButton(onClick = {
            settingsError = !context.openDayoraAppSettings()
        }, modifier = Modifier.fillMaxWidth()) { Text("Open Dayora app settings") }
        if (!battery.ready) Text(
            "Open Dayora’s app settings and select Battery → Unrestricted or Allow background activity if available.",
            style = MaterialTheme.typography.bodySmall,
        )
        if (settingsError) Text(
            "Open Android Settings and find Dayora under Apps to change its battery settings.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error,
        )
    }
}

internal data class DayoraBatteryStatus(val exempt: Boolean?, val backgroundRestricted: Boolean?) {
    val ready get() = exempt == true && backgroundRestricted != true
    val label get() = when {
        backgroundRestricted == true -> "Android restricts Dayora’s background activity"
        exempt == true -> "Dayora is exempt from battery optimization"
        exempt == false -> "Battery optimization is active for Dayora"
        else -> "Battery optimization status is unavailable"
    }
}

internal fun Context.dayoraBatteryStatus() = DayoraBatteryStatus(
    getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName),
    getSystemService(ActivityManager::class.java)?.isBackgroundRestricted,
)

internal fun Context.openDayoraBatterySettings(): Boolean =
    openDayoraSystemSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) ||
        openDayoraAppSettings()

internal fun Context.openDayoraAppSettings(): Boolean =
    openDayoraSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

internal fun Context.openDayoraSystemSettings(intent: Intent): Boolean = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
