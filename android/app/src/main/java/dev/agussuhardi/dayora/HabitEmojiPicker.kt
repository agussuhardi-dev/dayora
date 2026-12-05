package dev.agussuhardi.dayora

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import java.io.IOException

private data class HabitEmoji(val symbol: String, val name: String, val category: Int, val keywords: String) {
    val searchable = "$symbol $name $keywords".lowercase()
}

private val categories = mapOf(
    0 to "Smileys & emotion", 1 to "People & body", 3 to "Animals & nature",
    4 to "Food & drink", 5 to "Travel & places", 6 to "Activities", 7 to "Objects",
    8 to "Symbols", 9 to "Flags",
)

@Composable
internal fun HabitEmojiPicker(current: String, dismiss: () -> Unit, select: (String) -> Unit) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableIntStateOf(-1) }
    var categoryMenu by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf(emptyList<HabitEmoji>()) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }

    LaunchedEffect(context, retry) {
        loading = true
        failed = false
        try {
            catalog = withContext(Dispatchers.IO) {
                val data = JSONArray(context.assets.open("catalog-17.json").bufferedReader().use { it.readText() })
                List(data.length()) { index ->
                    val row = data.getJSONArray(index)
                    HabitEmoji(row.getString(0), row.getString(1), row.getInt(2), row.getString(3))
                }
            }
        } catch (_: IOException) {
            failed = true
        } catch (_: JSONException) {
            failed = true
        } finally {
            loading = false
        }
    }

    val results = remember(catalog, query, category) {
        val terms = query.lowercase().trim().split(Regex("\\s+")).filter(String::isNotBlank)
        catalog.filter { emoji ->
            (category == -1 || emoji.category == category) && terms.all { it in emoji.searchable }
        }
    }

    Dialog(dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                .widthIn(max = 500.dp).fillMaxWidth().heightIn(max = 620.dp),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose an emoji", style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Search emoji") }, singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                )
                Box {
                    OutlinedButton({ categoryMenu = true }) {
                        Text(categories[category] ?: "All categories")
                        Icon(Icons.Filled.ExpandMore, null, Modifier.size(18.dp))
                    }
                    DropdownMenu(categoryMenu, { categoryMenu = false }) {
                        DropdownMenuItem({ Text("All categories") }, { category = -1; categoryMenu = false })
                        for ((id, label) in categories) {
                            DropdownMenuItem({ Text(label) }, { category = id; categoryMenu = false })
                        }
                    }
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when {
                        loading -> CircularProgressIndicator()
                        failed -> TextButton({ retry++ }) { Text("Could not load emoji. Retry") }
                        results.isEmpty() -> Text("No emoji match your search.")
                        else -> key(category, query) {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(48.dp), modifier = Modifier.fillMaxSize(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                items(results, key = { it.symbol }) { emoji ->
                                    FilledTonalIconToggleButton(
                                        checked = current == emoji.symbol,
                                        onCheckedChange = { select(emoji.symbol) },
                                        modifier = Modifier.semantics { contentDescription = emoji.name },
                                    ) {
                                        Text(emoji.symbol, style = MaterialTheme.typography.titleLarge)
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton({ select("") }) { Text("Use default icon") }
                    TextButton(dismiss) { Text("Cancel") }
                }
            }
        }
    }
}
