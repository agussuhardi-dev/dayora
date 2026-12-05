package dev.agussuhardi.dayora

import android.net.Uri
import android.provider.Settings
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog

@Composable
internal fun SessionConfirmationDialog(
    title: String, description: String, confirmLabel: String, cancelLabel: String,
    onDismiss: () -> Unit, onConfirm: () -> Unit,
    transition: Pair<String, String>? = null,
) {
    val context = LocalContext.current
    val animate = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    Dialog(onDismissRequest = onDismiss) {
        Card(Modifier.fillMaxWidth().widthIn(max = 460.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().height(148.dp).background(Color(0xFF261C47))) {
                    Image(painterResource(R.drawable.session_hourglass_poster), null,
                        Modifier.fillMaxWidth(.64f).fillMaxHeight().align(Alignment.CenterEnd), contentScale = ContentScale.Crop)
                    if (animate) {
                        AndroidView(
                            factory = { ctx ->
                                VideoView(ctx).apply {
                                    setOnPreparedListener { player ->
                                        player.setVolume(0f, 0f)
                                        start()
                                    }
                                    setOnErrorListener { _, _, _ -> visibility = android.view.View.INVISIBLE; true }
                                    setVideoURI(Uri.parse("android.resource://${ctx.packageName}/${R.raw.session_hourglass}"))
                                }
                            },
                            modifier = Modifier.fillMaxWidth(.64f).fillMaxHeight().align(Alignment.CenterEnd),
                            onRelease = { it.stopPlayback() },
                            update = {},
                        )
                    }
                    Text(title, Modifier.align(Alignment.BottomStart).background(
                        Brush.horizontalGradient(listOf(Color(0xFF261C47), Color(0xE6261C47))))
                        .padding(horizontal = 20.dp, vertical = 10.dp),
                        color = Color.White, style = MaterialTheme.typography.headlineSmall)
                }
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    transition?.let { (from, to) ->
                        Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Current session", style = MaterialTheme.typography.labelSmall)
                                    Text(from, style = MaterialTheme.typography.titleSmall)
                                }
                                Text("→")
                                Column(Modifier.weight(1f)) {
                                    Text("Next session", style = MaterialTheme.typography.labelSmall)
                                    Text(to, style = MaterialTheme.typography.titleSmall)
                                }
                            }
                        }
                    }
                    Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onDismiss) { Text(cancelLabel) }
                        Button(onConfirm) { Text(confirmLabel) }
                    }
                }
            }
        }
    }
}
