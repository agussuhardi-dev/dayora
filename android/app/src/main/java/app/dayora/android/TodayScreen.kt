package app.dayora.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter

@Composable fun Today(r: Repository, navigate: (String) -> Unit) {
    val greeting = when (LocalTime.now().hour) { in 0..11 -> "Good morning"; in 12..17 -> "Good afternoon"; else -> "Good evening" }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(
            Brush.linearGradient(
                listOf(
                    Color(0xFFDCD8FA),
                    Color(0xFFE8E5FA),
                    Color(0xFFDCEAF4)
                )
            )
        )
    ) {
        val accent = MaterialTheme.colorScheme.primary
        // ponytail: decorative blur matches Focus; native Compose lacks cross-version backdrop blur.
        Box(Modifier.align(Alignment.TopEnd).offset(x = 72.dp, y = (-54).dp).size(340.dp).blur(72.dp).background(Brush.radialGradient(listOf(accent.copy(.36f), Color.Transparent)), CircleShape))
        Box(Modifier.align(Alignment.BottomStart).offset(x = (-64).dp, y = 48.dp).size(300.dp).blur(64.dp).background(Brush.radialGradient(listOf(Color(0xFF73B5D8).copy(.28f), Color.Transparent)), CircleShape))
        val compact = maxWidth < 360.dp || maxHeight < 640.dp
        Column(
            Modifier.fillMaxSize().widthIn(max = 600.dp).align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = if (compact) 16.dp else 24.dp, vertical = if (compact) 12.dp else 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = .30f),
                border = androidx.compose.foundation.BorderStroke(1.dp, Color.White.copy(alpha = .52f)),
                tonalElevation = 2.dp
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(greeting, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Make today count", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(LocalDate.now().format(DateTimeFormatter.ofPattern("EEEE, d MMMM")), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .78f))
                    }
                    FilledTonalIconButton(onClick = { navigate("Sessions") }, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Filled.History, "Session history")
                    }
                }
            }
            Spacer(Modifier.height(if (compact) 8.dp else 12.dp))
            FocusScreen(r, { navigate("Sessions") }, Modifier.weight(1f))
        }
    }
}
