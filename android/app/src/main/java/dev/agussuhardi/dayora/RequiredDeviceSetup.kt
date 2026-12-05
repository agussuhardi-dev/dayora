package dev.agussuhardi.dayora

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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

internal fun deviceSetupComplete(blocking: Boolean, usageAccess: Boolean, recording: Boolean) =
    blocking && usageAccess && recording

internal fun shouldShowDeviceSetup(confirmed: Boolean, blocking: Boolean, open: Boolean) =
    !confirmed || !blocking || open

internal fun canContinueDeviceSetup(confirmed: Boolean, blocking: Boolean, usageAccess: Boolean, recording: Boolean) =
    if (confirmed) blocking else deviceSetupComplete(blocking, usageAccess, recording)

@Composable
internal fun DayoraEntry(r: Repository, foregroundToken: Int, focusEvent: Int, habitEvent: Int,
                         blocking: Boolean, usageAccess: Boolean) {
    val signedIn by r.authenticated.collectAsState()
    val owner = r.owner
    val preferences = remember(r) { r.context.getSharedPreferences("device-setup", android.content.Context.MODE_PRIVATE) }
    var confirmed by remember(owner) {
        // Existing installations could already have passed the old automatic setup.
        mutableStateOf(preferences.getBoolean("confirmed", r.activityUsage.tracking(owner)))
    }
    var setupOpen by rememberSaveable(owner) { mutableStateOf(false) }
    val pages = rememberSaveableStateHolder()
    var readyOwner by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(signedIn, owner, blocking) {
        if (signedIn && owner.isNotBlank()) {
            if (!preferences.contains("confirmed")) preferences.edit().putBoolean("confirmed", confirmed).apply()
            if (!blocking) setupOpen = true
        }
    }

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
        shouldShowDeviceSetup(confirmed, blocking, setupOpen) -> {
            val recording = readyOwner == owner && owner.isNotBlank()
            val ready = canContinueDeviceSetup(confirmed, blocking, usageAccess, recording)
            RequiredDeviceSetup(
                blocking, usageAccess, confirmed, recording, error, ready,
                retry = { retry++ },
                continueSetup = {
                    if (ready) {
                        preferences.edit().putBoolean("confirmed", true).apply()
                        confirmed = true
                        setupOpen = false
                    }
                },
            )
        }
        else -> pages.SaveableStateProvider(owner) { App(r, foregroundToken, focusEvent, habitEvent) }
    }
}

@Composable
private fun RequiredDeviceSetup(
    blocking: Boolean, usageAccess: Boolean, confirmed: Boolean, recording: Boolean,
    error: String, canContinue: Boolean, retry: () -> Unit, continueSetup: () -> Unit,
) {
    val context = LocalContext.current
    var settingsError by remember { mutableStateOf("") }
    fun openSettings(action: String) {
        settingsError = if (context.openDayoraSystemSettings(Intent(action))) ""
            else "Open Android Settings to change this permission."
    }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier.widthIn(max = 540.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                PhotoHeader(R.drawable.dayora_workspace, "Set up Dayora",
                    if (confirmed) "Enable app blocking, then tap Continue." else "Enable app blocking and usage recording, then tap Continue.")
                DevicePermissionCard(
                    "App blocking", "Accessibility checks the foreground app, interface identifiers, and selected tab labels for supported rules. Dayora processes tab labels on your device.",
                    blocking, Icons.Filled.Shield, "Open Accessibility settings"
                ) { openSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS) }
                DevicePermissionCard(
                    "App usage recording", "Usage Access lets Dayora record app names and time in use, including when your timer is off. By default, new activity syncs to your Dayora account. You can turn sync off in Activity.",
                    usageAccess, Icons.Filled.Insights, "Open Usage Access settings"
                ) { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS) }
                GlassCard(Modifier.fillMaxWidth()) {
                    BatteryOptimizationSettings()
                }
                if (settingsError.isNotBlank()) Text(settingsError, color = MaterialTheme.colorScheme.error)
                if (blocking && usageAccess && !recording) {
                    if (error.isNotBlank()) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        Button(retry) { Text("Try again") }
                    } else {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Starting app usage recording…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(continueSetup, Modifier.fillMaxWidth(), enabled = canContinue) { Text("Continue") }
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
