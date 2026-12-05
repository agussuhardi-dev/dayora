package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private data class SignedInDevice(
    val id: String,
    val name: String,
    val signedInAt: Instant,
    val lastActivityAt: Instant,
    val current: Boolean,
)

private data class DeviceSignOut(val device: SignedInDevice?)

@Composable
internal fun SignedInDevicesSection(repository: Repository) {
    val result = workspaceResult(repository) {
        repository.getRecords("/api/auth/sessions").map { row ->
            SignedInDevice(row.getString("id"), row.getString("name"),
                Instant.parse(row.getString("signedInAt")), Instant.parse(row.getString("lastActivityAt")),
                row.getBoolean("current"))
        }
    }
    val action = rememberPageAction()
    var confirmation by remember { mutableStateOf<DeviceSignOut?>(null) }
    var feedback by remember { mutableStateOf("") }
    val devices = result.data.orEmpty()
    val ready = !result.loading && !action.busy
    val zone = ZoneId.systemDefault()
    val formatter = remember(zone) { DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM).withZone(zone) }

    GlassCard(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Filled.Devices, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Text("Signed-in devices", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            IconButton(onClick = { result.refresh++ }, enabled = ready) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh signed-in devices")
            }
        }
        if (result.loading || action.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (result.error.isNotBlank()) Text(result.error, color = MaterialTheme.colorScheme.error)
        for (device in devices) {
            HorizontalDivider(Modifier.padding(top = 10.dp))
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(device.name, style = MaterialTheme.typography.titleSmall)
                    Text("Signed in ${formatter.format(device.signedInAt)}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Last active ${formatter.format(device.lastActivityAt)}", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (device.current) Badge { Text("This device") }
                else OutlinedButton(onClick = { confirmation = DeviceSignOut(device) }, enabled = ready) { Text("Sign out") }
            }
        }
        if (devices.any { !it.current }) {
            TextButton(onClick = { confirmation = DeviceSignOut(null) }, enabled = ready,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                Text("Sign out all other devices")
            }
        }
        if (feedback.isNotBlank()) Text(feedback, style = MaterialTheme.typography.bodySmall)
        if (action.error.isNotBlank()) Text("Could not confirm sign-out. Refresh the list and try again.",
            color = MaterialTheme.colorScheme.error)
    }

    confirmation?.let { target ->
        val device = target.device
        AlertDialog(
            onDismissRequest = { confirmation = null },
            title = { Text(if (device == null) "Sign out all other devices?" else "Sign out this device?") },
            text = { Text(if (device == null) "Your other devices will need to sign in again." else "${device.name} will need to sign in again.") },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } },
            confirmButton = {
                Button(onClick = {
                    confirmation = null
                    feedback = ""
                    action.run {
                        repository.workspaceMutation("DELETE", "/api/auth/sessions/${device?.id ?: "others"}")
                        result.data = devices.filter { if (device == null) it.current else it.id != device.id }
                        feedback = if (device == null) "Other devices signed out." else "${device.name} signed out."
                    }
                }) { Text("Sign out") }
            },
        )
    }
}
