package dev.agussuhardi.dayora

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject

private val legacyStatuses = mapOf("TODO" to "To do", "IN_PROGRESS" to "In progress", "DONE" to "Done", "CANCELED" to "Canceled")

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Tasks(r: Repository, workspaceId: String) {
    val changes by r.changed.collectAsState()
    var tasks by remember { mutableStateOf(emptyList<JSONObject>()) }
    var editor by remember { mutableStateOf<JSONObject?>(null) }
    var links by remember { mutableStateOf<JSONObject?>(null) }
    var filter by rememberSaveable { mutableStateOf("Open") }
    var query by rememberSaveable { mutableStateOf("") }
    val statuses = workspaceResult(r) { r.getRecords("/api/workspaces/$workspaceId/task-statuses") }
    val action = rememberPageAction()
    LaunchedEffect(changes, workspaceId) {
        tasks = r.list("tasks").filter { it.field("workspaceId") == workspaceId }
    }
    val visible = tasks.filter { task ->
        task.field("title").contains(query.trim(), ignoreCase = true) && when (filter) {
            "Open" -> task.field("status") !in listOf("DONE", "CANCELED")
            "Done" -> task.field("status") == "DONE"
            else -> true
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            PhotoHeader(R.drawable.dayora_workspace, "Tasks", "${tasks.count { it.field("status") !in listOf("DONE", "CANCELED") }} open in this workspace") {
                FilledTonalIconButton({ editor = JSONObject() }) { Icon(Icons.Filled.Add, "New task") }
            }
        }
        item {
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(), label = { Text("Search tasks") },
                leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("Open", "Done", "All").forEach { value -> FilterChip(filter == value, { filter = value }, { Text(value) }) }
                IconButton({ r.schedule(); statuses.refresh++ }) { Icon(Icons.Filled.Refresh, "Sync tasks") }
            }
        }
        if (action.error.isNotBlank()) item { Text(action.error, color = MaterialTheme.colorScheme.error) }
        if (visible.isEmpty()) item {
            GlassCard(Modifier.fillMaxWidth()) { Text(if (query.isBlank()) "No tasks in this view." else "No tasks match your search.") }
        }
        items(visible, key = { it.getString("id") }) { task ->
            val status = task.field("status")
            val stage = statuses.data.orEmpty().firstOrNull { it.field("id") == task.field("statusId") }?.field("name")
                ?: legacyStatuses[status].orEmpty()
            val detail = listOf(stage, task.field("dueDate"), task.field("priority").takeUnless { it == "NONE" }.orEmpty(),
                "Pending sync".takeIf { task.optBoolean("_pending") }.orEmpty()).filter(String::isNotBlank).joinToString(" · ")
            val pending = task.optBoolean("_pending")
            Card(Modifier.fillMaxWidth().animateContentSize()) {
                ListItem(
                    headlineContent = { Text(task.field("title")) },
                    supportingContent = { Text(detail) },
                    leadingContent = {
                        val done = status == "DONE"
                        IconButton(onClick = {
                            action.run {
                                val next = if (done) "TODO" else "DONE"
                                val edited = JSONObject(task.toString()).put("status", next)
                                    .put("completedAt", if (done) JSONObject.NULL else java.time.Instant.now().toString())
                                edited.remove("statusId")
                                r.edit("tasks", edited)
                                if (!done) playDayoraSound(r.context, R.raw.dayora_confirm)
                            }
                        }, enabled = !pending && !action.busy) {
                            Icon(if (done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                                if (done) "Reopen task" else "Complete task", tint = MaterialTheme.colorScheme.primary)
                        }
                    },
                    trailingContent = {
                        IconButton({ editor = task }, enabled = !pending) { Icon(Icons.Filled.Edit, "Edit task") }
                    }
                )
            }
        }
    }
    editor?.let { task -> TaskEditor(r, workspaceId, task, statuses.data.orEmpty(), { editor = null }) {
        editor = null
        links = task
    } }
    links?.let { task -> TaskLinks(r, workspaceId, task) { links = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskEditor(r: Repository, workspaceId: String, task: JSONObject, statuses: List<JSONObject>, close: () -> Unit, openLinks: () -> Unit) {
    val action = rememberPageAction()
    val existing = task.has("id")
    var title by rememberSaveable { mutableStateOf(task.field("title")) }
    var notes by rememberSaveable { mutableStateOf(task.field("notes")) }
    var due by rememberSaveable { mutableStateOf(task.field("dueDate")) }
    var priority by rememberSaveable { mutableStateOf(task.field("priority").ifBlank { "NONE" }) }
    var status by rememberSaveable { mutableStateOf(task.field("status")) }
    var statusId by rememberSaveable { mutableStateOf(task.field("statusId")) }
    var deletion by remember { mutableStateOf(false) }
    FeatureSheet(if (existing) "Edit task" else "New task", action, close) {
        OutlinedTextField(title, { title = it.take(240) }, Modifier.fillMaxWidth(), label = { Text("Title") }, singleLine = true)
        OutlinedTextField(notes, { notes = it.take(10_000) }, Modifier.fillMaxWidth(), label = { Text("Notes") }, minLines = 2, maxLines = 5)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            DateField("Due date", due, { due = it }, Modifier.weight(1f))
            if (due.isNotBlank()) IconButton({ due = "" }) { Icon(Icons.Filled.Close, "Clear due date") }
        }
        Text("Priority", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("NONE" to "Normal", "LOW" to "Low", "MEDIUM" to "Medium", "HIGH" to "High").forEach { (value, label) ->
                FilterChip(priority == value, { priority = value }, { Text(label) })
            }
        }
        if (statuses.isNotEmpty()) {
            RecordPicker("Task status", statuses.filter { !it.optBoolean("archived") || it.field("id") == task.field("statusId") },
                statusId, { statusId = it; status = "" }, "name")
        } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            legacyStatuses.forEach { (value, label) ->
                FilterChip(status == value, { status = value; statusId = "" }, { Text(label) })
            }
        }
        Button({
            action.run {
                val payload = JSONObject(task.toString()).put("workspaceId", workspaceId).put("title", title.trim()).put("notes", notes)
                    .put("dueDate", due.ifBlank { null } ?: JSONObject.NULL).put("priority", priority)
                    .put("status", status.ifBlank { null } ?: JSONObject.NULL).put("statusId", statusId.ifBlank { null } ?: JSONObject.NULL)
                val unchanged = statusId == task.field("statusId") && status == task.field("status")
                if (!unchanged) payload.remove("completedAt")
                r.edit("tasks", payload)
                playDayoraSound(r.context, R.raw.dayora_confirm)
                close()
            }
        }, modifier = Modifier.fillMaxWidth(), enabled = title.isNotBlank() && !action.busy) { Text("Save task") }
        if (existing) {
            OutlinedButton(openLinks, enabled = !action.busy, modifier = Modifier.fillMaxWidth()) { Text("Project and labels") }
            TextButton({ deletion = true }, enabled = !action.busy) { Text("Delete task", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (deletion) DeleteConfirmation(title, action.busy, { deletion = false }) {
        action.run { r.edit("tasks", task, delete = true); close() }
    }
}

private data class Links(val projects: List<JSONObject>, val labels: List<JSONObject>, val assigned: Set<String>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TaskLinks(r: Repository, workspaceId: String, task: JSONObject, close: () -> Unit) {
    val id = task.getString("id")
    val root = "/api/workspaces/$workspaceId"
    val action = rememberPageAction()
    val result = workspaceResult(r) {
        coroutineScope {
            val projects = async { r.getRecords("$root/projects") }
            val labels = async { r.getRecords("$root/labels") }
            val assigned = async { r.getRecords("/api/tasks/$id/labels").map { it.getString("id") }.toSet() }
            Links(projects.await(), labels.await(), assigned.await())
        }
    }
    var project by rememberSaveable { mutableStateOf(task.field("projectId")) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(result.data?.assigned) { result.data?.let { selected = it.assigned } }
    FeatureSheet("Project and labels", action, close) {
        WorkspaceStatus(result)
        result.data?.let { data ->
            RecordPicker("Project", data.projects.filter { !it.optBoolean("archived") || it.field("id") == project }, project, { project = it }, "name")
            FilledTonalButton({
                action.run {
                    val route = "/api/tasks/$id/project?baseRevision=${task.getLong("revision")}"
                    r.workspaceMutation("PUT", route, JSONObject().put("projectId", project.ifBlank { null } ?: JSONObject.NULL))
                    r.schedule()
                    close()
                }
            }, enabled = project != task.field("projectId") && !action.busy) { Text("Save project") }
            HorizontalDivider()
            Text("Task labels", style = MaterialTheme.typography.titleMedium)
            if (data.labels.isEmpty()) Text("Create labels in Workspace settings.")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                data.labels.forEach { label ->
                    val key = label.getString("id")
                    FilterChip(key in selected, { selected = if (key in selected) selected - key else selected + key }, { Text(label.field("name")) })
                }
            }
            FilledTonalButton({
                action.run {
                    r.workspaceMutation("PUT", "/api/tasks/$id/labels", JSONObject().put("labelIds", JSONArray(selected.toList())))
                    close()
                }
            }, enabled = selected != data.assigned && !action.busy) { Text("Save labels") }
        }
    }
}
