package dev.agussuhardi.dayora

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject

@Composable
internal fun NotesScreen(r: Repository, workspaceId: String) {
    var query by rememberSaveable { mutableStateOf("") }
    var editor by remember { mutableStateOf<JSONObject?>(null) }
    var deletion by remember { mutableStateOf<JSONObject?>(null) }
    val action = rememberPageAction()
    val collection = "/api/notes"
    val result = workspaceResult(r, query) {
        if (query.isNotBlank()) delay(280)
        val search = query.trim().takeIf { it.isNotEmpty() }?.let { "&q=${queryValue(it)}" }.orEmpty()
        r.getRecords("$collection?workspaceId=$workspaceId$search")
    }

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { PhotoHeader(R.drawable.dayora_workspace, "Notes", "Search and edit notes in this workspace.") {
            FilledTonalIconButton({ action.error = ""; editor = JSONObject() }) { Icon(Icons.Filled.Add, "New note") }
        } }
        item {
            OutlinedTextField(
                query, { query = it.take(240) }, Modifier.fillMaxWidth(), label = { Text("Search notes") },
                leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true,
                trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Filled.Close, "Clear search") } }
            )
        }
        item { WorkspaceStatus(result) }
        if (result.data?.isEmpty() == true) item {
            GlassCard(Modifier.fillMaxWidth()) { Text(if (query.isBlank()) "No notes in this workspace yet." else "No matching notes.") }
        }
        items(result.data.orEmpty(), key = { it.getString("id") }) { note ->
            FeatureRow(Icons.Filled.Description, note.field("title"), note.field("body").lineSequence().firstOrNull().orEmpty().ifBlank { "Open note" }) {
                action.error = ""
                editor = note
            }
        }
    }

    editor?.let { note ->
        val existing = note.has("id")
        val close = { editor = null; action.error = "" }
        var title by rememberSaveable(note.field("id")) { mutableStateOf(note.field("title")) }
        var body by rememberSaveable(note.field("id")) { mutableStateOf(note.field("body")) }
        var markdown by rememberSaveable(note.field("id")) { mutableStateOf(note.field("bodyFormat") == "MARKDOWN" || !existing) }
        var preview by rememberSaveable(note.field("id")) { mutableStateOf(false) }
        FeatureSheet(if (existing) "Edit note" else "New note", action, close) {
            OutlinedTextField(title, { title = it.take(240) }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(markdown, { markdown = true }, { Text("Markdown") }, enabled = !action.busy)
                FilterChip(!markdown, { markdown = false; preview = false }, { Text("Plain text") }, enabled = !action.busy)
                if (markdown) FilterChip(preview, { preview = !preview }, { Text("Preview") }, enabled = !action.busy)
            }
            if (preview) SelectionContainer {
                GlassCard(Modifier.fillMaxWidth()) { MarkdownPreview(body) }
            } else {
                OutlinedTextField(body, { body = it }, Modifier.fillMaxWidth(), label = { Text("Body") }, minLines = 6, maxLines = 12)
            }
            Button(
                onClick = { action.run {
                    val payload = JSONObject().put("workspaceId", workspaceId).put("title", title.trim())
                        .put("body", body).put("bodyFormat", if (markdown) "MARKDOWN" else "PLAIN_TEXT")
                    r.workspaceMutation(if (existing) "PUT" else "POST", if (existing) note.recordPath(collection) else collection, payload)
                    playDayoraSound(r.context, R.raw.dayora_confirm)
                    close()
                } },
                enabled = title.isNotBlank() && !action.busy, modifier = Modifier.fillMaxWidth()
            ) { Text("Save note") }
            if (existing) TextButton({ deletion = note }, enabled = !action.busy) { Text("Delete note", color = MaterialTheme.colorScheme.error) }
        }
        deletion?.let { selected ->
            DeleteConfirmation(selected.field("title"), action.busy, { deletion = null }) {
                action.run { r.workspaceMutation("DELETE", selected.recordPath(collection)); deletion = null; close() }
            }
        }
    }
}

private val noteMarks = Regex("\\*\\*([^*]+)\\*\\*|`([^`]+)`|\\*([^*]+)\\*")

@Composable
private fun MarkdownPreview(body: String) {
    if (body.isBlank()) { Text("Nothing to preview yet."); return }
    val typography = MaterialTheme.typography
    var code = false
    body.lineSequence().take(400).forEach { line ->
        if (line.startsWith("```")) { code = !code; return@forEach }
        val level = line.takeWhile { it == '#' }.length
        val heading = level in 1..6 && line.getOrNull(level) == ' '
        val content = when {
            heading -> line.drop(level + 1)
            line.startsWith("- ") || line.startsWith("* ") -> "• " + line.drop(2)
            else -> line
        }
        val rich = buildAnnotatedString {
            if (code) withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(line) }
            else {
                var end = 0
                noteMarks.findAll(content).forEach { match ->
                    append(content.substring(end, match.range.first))
                    when {
                        match.groups[1] != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(match.groupValues[1]) }
                        match.groups[2] != null -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace)) { append(match.groupValues[2]) }
                        else -> withStyle(SpanStyle(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)) { append(match.groupValues[3]) }
                    }
                    end = match.range.last + 1
                }
                append(content.substring(end))
            }
        }
        Text(rich, style = if (heading && !code) typography.titleMedium else typography.bodyMedium)
    }
}

private val projectColors = listOf("#7561D8", "#167D79", "#BD5B27", "#BA497B", "#3271AC", "#54832C")
private val projectColorPattern = Regex("#[0-9a-fA-F]{6}")

private fun projectColor(value: String, id: String): Color {
    val index = Math.floorMod(id.hashCode(), projectColors.size)
    val hex = value.takeIf(projectColorPattern::matches) ?: projectColors[index]
    return Color(android.graphics.Color.parseColor(hex))
}

@Composable
internal fun ProjectsScreen(r: Repository, workspaceId: String) {
    val collection = "/api/workspaces/$workspaceId/projects"
    val result = workspaceResult(r) { r.getRecords(collection) }
    val action = rememberPageAction()
    var archived by rememberSaveable { mutableStateOf(false) }
    var editor by remember { mutableStateOf<JSONObject?>(null) }
    var deletion by remember { mutableStateOf<JSONObject?>(null) }
    val entries = result.data.orEmpty().filter { it.optBoolean("archived") == archived }

    LazyColumn(
        Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { PhotoHeader(R.drawable.dayora_workspace, "Projects", "See task progress and organize related work.") {
            FilledTonalIconButton({ action.error = ""; editor = JSONObject() }) { Icon(Icons.Filled.Add, "New project") }
        } }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!archived, { archived = false }, { Text("Active") })
                FilterChip(archived, { archived = true }, { Text("Archived") })
                IconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh projects") }
            }
        }
        item { WorkspaceStatus(result) }
        if (result.data != null && entries.isEmpty()) item {
            GlassCard(Modifier.fillMaxWidth()) { Text(if (archived) "No archived projects." else "Create a project to group related tasks.") }
        }
        items(entries, key = { it.getString("id") }) { project ->
            val color = projectColor(project.field("color"), project.field("id"))
            val progress = project.optInt("completedTasks")
            val total = project.optInt("totalTasks")
            val percent by animateFloatAsState(if (total == 0) 0f else (progress.toFloat() / total).coerceIn(0f, 1f), label = "project progress")
            Card(onClick = { action.error = ""; editor = project }, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (archived) Icons.Filled.Archive else Icons.Filled.Folder, null, tint = color)
                        Text(project.field("name"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        Icon(Icons.Filled.ChevronRight, null)
                    }
                    Text("$progress of $total tasks complete", style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(progress = { percent }, modifier = Modifier.fillMaxWidth(),
                        color = color)
                }
            }
        }
    }
    editor?.let { project ->
        val existing = project.has("id")
        val close = { editor = null; action.error = "" }
        var title by rememberSaveable(project.field("id")) { mutableStateOf(project.field("name")) }
        var color by rememberSaveable(project.field("id")) { mutableStateOf(project.field("color")) }
        var isArchived by rememberSaveable(project.field("id")) { mutableStateOf(project.optBoolean("archived")) }
        FeatureSheet(if (existing) "Edit project" else "New project", action, close) {
            OutlinedTextField(title, { title = it.take(160) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            OutlinedTextField(color, { color = it.take(7) }, Modifier.fillMaxWidth(), label = { Text("Color (optional)") },
                placeholder = { Text("#7561D8") }, singleLine = true,
                leadingIcon = { Icon(Icons.Filled.Folder, null, tint = projectColor(color, project.field("id"))) })
            if (existing) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(isArchived, { isArchived = it }, enabled = !action.busy)
                Text("Archived", Modifier.padding(top = 13.dp))
            }
            Button(
                onClick = { action.run {
                    val payload = JSONObject().put("name", title.trim()).put("color", color.ifBlank { null } ?: JSONObject.NULL).put("archived", isArchived)
                    r.workspaceMutation(if (existing) "PUT" else "POST", if (existing) project.recordPath(collection) else collection, payload)
                    playDayoraSound(r.context, R.raw.dayora_confirm)
                    close()
                } },
                enabled = !action.busy && title.isNotBlank() && (color.isBlank() || projectColorPattern.matches(color)),
                modifier = Modifier.fillMaxWidth()
            ) { Text("Save project") }
            if (existing) TextButton({ deletion = project }, enabled = !action.busy) { Text("Delete project", color = MaterialTheme.colorScheme.error) }
        }
        deletion?.let { selected ->
            DeleteConfirmation(selected.field("name"), action.busy, { deletion = null }) {
                action.run { r.workspaceMutation("DELETE", selected.recordPath(collection)); deletion = null; close() }
            }
        }
    }
}
