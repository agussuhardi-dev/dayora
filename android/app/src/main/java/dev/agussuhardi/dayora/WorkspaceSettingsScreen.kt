package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

private val categories = linkedMapOf("UNSTARTED" to "To do", "STARTED" to "In progress", "COMPLETED" to "Done", "CANCELED" to "Canceled")
private data class WorkspaceOptions(val statuses: List<JSONObject>, val labels: List<JSONObject>)

@Composable
internal fun WorkspaceSettingsScreen(r: Repository, workspaceId: String) {
    val root = "/api/workspaces/$workspaceId"
    var labels by rememberSaveable { mutableStateOf(false) }
    var editor by remember { mutableStateOf<JSONObject?>(null) }
    val action = rememberPageAction()
    val result = workspaceResult(r) {
        coroutineScope {
            val statuses = async { r.getRecords("$root/task-statuses") }
            val tags = async { r.getRecords("$root/labels") }
            WorkspaceOptions(statuses.await(), tags.await())
        }
    }
    val records = if (labels) result.data?.labels.orEmpty() else result.data?.statuses.orEmpty()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_workspace, "Workspace settings", "Customize task stages and labels.") {
                FilledTonalIconButton({ editor = JSONObject() }) { Icon(Icons.Filled.Add, if (labels) "New label" else "New status") }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!labels, { labels = false }, { Text("Statuses") })
                FilterChip(labels, { labels = true }, { Text("Labels") })
                IconButton({ result.refresh++ }) { Icon(Icons.Filled.Refresh, "Refresh workspace settings") }
            }
        }
        item { WorkspaceStatus(result, action) }
        if (result.data != null && records.isEmpty()) item {
            GlassCard(Modifier.fillMaxWidth()) { Text(if (labels) "No labels yet." else "No statuses available.") }
        }
        items(records, key = { it.getString("id") }) { record ->
            val detail = if (labels) record.field("color")
            else listOfNotNull(categories[record.field("category")], "Default".takeIf { record.optBoolean("isDefault") },
                "Archived".takeIf { record.optBoolean("archived") }).joinToString(" · ")
            FeatureRow(if (labels) Icons.Filled.Label else Icons.Filled.Tune, record.field("name"), detail) { editor = record }
        }
    }
    editor?.let { record ->
        if (labels) LabelEditor(r, "$root/labels", record) { editor = null }
        else StatusEditor(r, "$root/task-statuses", record, records) { editor = null }
    }
}

@Composable
private fun LabelEditor(r: Repository, path: String, label: JSONObject, close: () -> Unit) {
    val action = rememberPageAction()
    val existing = label.has("id")
    var name by rememberSaveable { mutableStateOf(label.field("name")) }
    var color by rememberSaveable { mutableStateOf(label.field("color").ifBlank { "#7561D8" }) }
    var delete by remember { mutableStateOf(false) }
    FeatureSheet(if (existing) "Label" else "New label", action, close) {
        OutlinedTextField(name, { name = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true, readOnly = existing)
        OutlinedTextField(color, { color = it.take(7) }, Modifier.fillMaxWidth(), label = { Text("Color") }, singleLine = true, readOnly = existing)
        if (existing) TextButton({ delete = true }, enabled = !action.busy) { Text("Delete label", color = MaterialTheme.colorScheme.error) }
        else Button({
            action.run {
                r.workspaceMutation("POST", path, JSONObject().put("name", name.trim()).put("color", color))
                close()
            }
        }, enabled = name.isNotBlank() && color.matches(Regex("#[0-9a-fA-F]{6}")) && !action.busy, modifier = Modifier.fillMaxWidth()) { Text("Create label") }
    }
    if (delete) DeleteConfirmation(name, action.busy, { delete = false }) {
        action.run { r.workspaceMutation("DELETE", "$path/${label.getString("id")}"); close() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusEditor(r: Repository, collection: String, status: JSONObject, statuses: List<JSONObject>, close: () -> Unit) {
    val action = rememberPageAction()
    val id = status.field("id")
    val existing = id.isNotBlank()
    val path = "$collection/$id"
    val archived = status.optBoolean("archived")
    val wasDefault = status.optBoolean("isDefault")
    var name by rememberSaveable { mutableStateOf(status.field("name")) }
    var category by rememberSaveable { mutableStateOf(status.field("category").ifBlank { "UNSTARTED" }) }
    var color by rememberSaveable { mutableStateOf(status.field("color").ifBlank { "#7561D8" }) }
    var isDefault by rememberSaveable { mutableStateOf(wasDefault) }
    var replacement by rememberSaveable { mutableStateOf("") }
    var delete by remember { mutableStateOf(false) }
    val index = statuses.indexOfFirst { it.field("id") == id }
    fun move(direction: Int) = action.run {
        val ids = statuses.map { it.getString("id") }.toMutableList()
        java.util.Collections.swap(ids, index, index + direction)
        r.workspaceMutation("POST", "$collection/reorder", JSONObject().put("statusIds", JSONArray(ids)))
        close()
    }
    FeatureSheet(if (existing) "Edit task status" else "New task status", action, close) {
        OutlinedTextField(name, { name = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        OutlinedTextField(color, { color = it.take(7) }, Modifier.fillMaxWidth(), label = { Text("Color") }, singleLine = true)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            categories.forEach { (key, label) ->
                FilterChip(category == key, { category = key; if (key != "UNSTARTED") isDefault = false }, { Text(label) },
                    enabled = !wasDefault && !action.busy)
            }
        }
        if (category == "UNSTARTED" && !archived) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Checkbox(isDefault, { isDefault = it }, enabled = !wasDefault && !action.busy)
            Text("Default for new tasks", Modifier.padding(top = 14.dp))
        }
        Button({
            action.run {
                val payload = JSONObject().put("name", name.trim()).put("category", category).put("color", color).put("isDefault", isDefault)
                r.workspaceMutation(if (existing) "PATCH" else "POST", if (existing) path else collection, payload)
                close()
            }
        }, enabled = !action.busy && name.isNotBlank() && color.matches(Regex("#[0-9a-fA-F]{6}")), modifier = Modifier.fillMaxWidth()) {
            Text("Save status")
        }
        if (existing) {
            HorizontalDivider()
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ move(-1) }, enabled = index > 0 && !action.busy) { Text("Move up") }
                OutlinedButton({ move(1) }, enabled = index in 0 until statuses.lastIndex && !action.busy) { Text("Move down") }
            }
            if (archived) OutlinedButton({ action.run { r.workspaceMutation("POST", "$path/restore"); close() } }, enabled = !action.busy) {
                Text("Restore status")
            } else if (!wasDefault) {
                RecordPicker("Move existing tasks to", statuses.filter { it.field("id") != id && !it.optBoolean("archived") },
                    replacement, { replacement = it }, "name")
                OutlinedButton({
                    action.run {
                        val body = JSONObject().put("replacementStatusId", replacement.ifBlank { null } ?: JSONObject.NULL)
                        r.workspaceMutation("POST", "$path/archive", body)
                        r.schedule()
                        close()
                    }
                }, enabled = !action.busy) { Text("Archive status") }
            }
            if (!wasDefault) TextButton({ delete = true }, enabled = !action.busy) { Text("Delete status", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (delete) DeleteConfirmation(name, action.busy, { delete = false }) {
        action.run { r.workspaceMutation("DELETE", path); close() }
    }
}
