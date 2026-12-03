package app.dayora.android

import android.content.ActivityNotFoundException
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

internal fun deviceSetupComplete(blocking: Boolean, usageAccess: Boolean, recording: Boolean) =
    blocking && usageAccess && recording

@Composable
internal fun DayoraEntry(r: Repository, foregroundToken: Int, focusEvent: Int, habitEvent: Int,
                         blocking: Boolean, usageAccess: Boolean) {
    val signedIn by r.authenticated.collectAsState()
    val owner = r.owner
    var readyOwner by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(signedIn, owner, blocking, usageAccess, retry) {
        readyOwner = ""
        error = ""
        if (!signedIn || owner.isBlank()) return@LaunchedEffect
        try {
            if (!usageAccess && r.activityUsage.tracking(owner)) r.activityUsage.setTracking(false)
            if (blocking && usageAccess) {
                r.activityUsage.setTracking(true)
                if (r.authenticated.value && r.owner == owner && r.activityUsage.tracking(owner)) readyOwner = owner
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (blocking && usageAccess) error = "Could not start local app usage recording. Try again."
        }
    }

    when {
        !signedIn -> Login(r)
        deviceSetupComplete(blocking, usageAccess, readyOwner == owner && owner.isNotBlank()) ->
            App(r, foregroundToken, focusEvent, habitEvent)
        else -> RequiredDeviceSetup(blocking, usageAccess, error) { retry++ }
    }
}

@Composable
private fun RequiredDeviceSetup(blocking: Boolean, usageAccess: Boolean, error: String, retry: () -> Unit) {
    val context = LocalContext.current
    var settingsError by remember { mutableStateOf("") }
    fun openSettings(action: String) {
        settingsError = ""
        try { context.startActivity(Intent(action)) }
        catch (_: ActivityNotFoundException) { settingsError = "Open Android Settings to change this permission." }
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 540.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                PhotoHeader(R.drawable.dayora_workspace, "Set up Dayora",
                    "Enable both permissions to continue.")
                DevicePermissionCard(
                    "App blocking", "Allow Dayora’s Accessibility service to detect the app in the foreground and apply your blocking rules.",
                    blocking, Icons.Filled.Shield, "Open Accessibility settings"
                ) { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
                DevicePermissionCard(
                    "App usage recording", "Usage Access lets Dayora record app names and time in use, including when your timer is off. Your history stays on this device unless you enable account sync.",
                    usageAccess, Icons.Filled.Insights, "Open Usage Access settings"
                ) { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
                if (settingsError.isNotBlank()) Text(settingsError, color = MaterialTheme.colorScheme.error)
                if (blocking && usageAccess) {
                    if (error.isNotBlank()) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        Button(retry) { Text("Try again") }
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Starting app usage recording…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}

@Composable
private fun DevicePermissionCard(title: String, detail: String, enabled: Boolean, icon: ImageVector,
                                 actionLabel: String, openSettings: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(if (enabled) Icons.Filled.CheckCircle else icon, null, tint = MaterialTheme.colorScheme.primary)
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (enabled) Text("Enabled", color = MaterialTheme.colorScheme.primary)
        }
        Text(detail, style = MaterialTheme.typography.bodyMedium)
        if (!enabled) FilledTonalButton(openSettings, Modifier.fillMaxWidth()) { Text(actionLabel) }
    }
}
