package dev.agussuhardi.dayora

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun BlockingPermissionSettings(r: Repository) {
    val context = LocalContext.current
    var blocking by remember { mutableStateOf(FocusBlockerService.enabled(context)) }
    var usageAccess by remember(r) { mutableStateOf(r.activityUsage.hasPermission()) }
    var battery by remember { mutableStateOf(context.dayoraBatteryStatus()) }
    val notificationManager = remember(context) { context.getSystemService(NotificationManager::class.java) }
    var notifications by remember(notificationManager) { mutableStateOf(notificationManager.areNotificationsEnabled()) }
    var settingsError by remember { mutableStateOf(false) }
    LifecycleResumeEffect(context, r) {
        blocking = FocusBlockerService.enabled(context)
        usageAccess = r.activityUsage.hasPermission()
        battery = context.dayoraBatteryStatus()
        notifications = notificationManager.areNotificationsEnabled()
        onPauseOrDispose { }
    }

    Column(Modifier.fillMaxWidth()) {
        Text("Permissions & settings", style = MaterialTheme.typography.titleSmall)
        PermissionSettingRow("Accessibility", if (blocking) "App blocking enabled" else "Required for app blocking", blocking) {
            settingsError = !context.openDayoraSystemSettings(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        PermissionSettingRow("Usage Access", if (usageAccess) "Usage Access enabled" else "Required for recording and limits", usageAccess) {
            settingsError = !context.openDayoraSystemSettings(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
        PermissionSettingRow("Battery optimization", battery.label, battery.ready) {
            settingsError = if (battery.backgroundRestricted == true) !context.openDayoraAppSettings()
                else !context.openDayoraBatterySettings()
        }
        if (!battery.ready) TextButton({ settingsError = !context.openDayoraAppSettings() }) {
            Text("Open Dayora app settings")
        }
        PermissionSettingRow("Notifications", if (notifications) "Enabled" else "Off · Timers and reminders", notifications) {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            settingsError = !context.openDayoraSystemSettings(intent)
        }
        if (settingsError) Text("Open Android Settings to manage Dayora’s permissions.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun PermissionSettingRow(title: String, status: String, active: Boolean, open: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium)
            Text(status, style = MaterialTheme.typography.bodySmall,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(open, modifier = Modifier.semantics { contentDescription = "Open $title settings" }) {
            Text("Settings")
        }
    }
}
