// History, past bundle, and settings screens.
@file:OptIn(ExperimentalMaterial3Api::class)

package com.skillshelf.app

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date

private fun formatTime(time: Long) = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

@Composable
private fun Stats(history: List<HistoryEntry>) {
    val weeks = remember(history) { firesPerWeek(history, System.currentTimeMillis()) }
    val top = remember(history) { topSkills(history) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text("${weeks.last()} fires in the last 7 days", style = MaterialTheme.typography.titleSmall)
            Row(
                Modifier.fillMaxWidth().height(40.dp).padding(vertical = 4.dp)
                    .semantics { contentDescription = "Fires per week, oldest first: ${weeks.joinToString()}" },
                horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom,
            ) {
                val max = weeks.max().coerceAtLeast(1)
                weeks.forEach {
                    Box(Modifier.weight(1f).fillMaxHeight((it.toFloat() / max).coerceAtLeast(0.08f)).clip(RoundedCornerShape(4.dp)).background(MaterialTheme.colorScheme.primary))
                }
            }
            if (top.isNotEmpty()) Text("Most used: " + top.joinToString { "${it.first} (${it.second})" }, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun HistoryScreen(store: Store, go: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var starred by rememberSaveable { mutableStateOf(false) }
    var clearing by rememberSaveable { mutableStateOf(false) }
    val haptic = rememberHaptic(store)
    val q = query.trim()
    val shown = store.history.filter { h ->
        (!starred || h.starred) && (q.isEmpty() || h.task.contains(q, true) || h.skills.any { it.contains(q, true) })
    }
    Column(Modifier.fillMaxSize()) {
        TopAppBar(
            title = { Text("History") },
            actions = {
                IconToggleButton(starred, { starred = it }) { Icon(if (starred) Icons.Filled.Star else Icons.Filled.StarBorder, "Starred only") }
                if (store.history.any { !it.starred }) TextButton({ clearing = true }) { Text("Clear") }
            },
        )
        if (store.history.isEmpty()) {
            Teach(Icons.Filled.Bolt, "Nothing fired yet", "Tap ⚡ on a skill, type a task and Fire. It shows up here so you can send it again.")
            return
        }
        OutlinedTextField(
            query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            placeholder = { Text("Search tasks or skills") }, leadingIcon = { Icon(Icons.Filled.Search, null) }, singleLine = true,
        )
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (q.isEmpty() && !starred) item(key = "stats") { Stats(store.history) }
            if (shown.isEmpty()) item { Text("Nothing matches.", Modifier.padding(16.dp)) }
            items(shown, key = { it.id }) { h ->
                val dismiss = rememberSwipeToDismissBoxState(confirmValueChange = {
                    if (it != SwipeToDismissBoxValue.Settled) { haptic(); store.deleteHistory(h.id) }
                    false // the list removes the row itself, so undo brings it back unswiped
                })
                SwipeToDismissBox(
                    dismiss,
                    modifier = Modifier.animateItem(),
                    backgroundContent = {
                        Row(Modifier.fillMaxSize().padding(horizontal = 20.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Icon(Icons.Filled.Delete, null)
                            Icon(Icons.Filled.Delete, null)
                        }
                    },
                ) {
                    Card(onClick = { go("entry:${h.id}") }, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(start = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(h.task, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(h.skills.joinToString(), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(formatTime(h.time), style = MaterialTheme.typography.labelSmall)
                            }
                            IconButton({ haptic(); store.star(h.id) }) { Icon(if (h.starred) Icons.Filled.Star else Icons.Filled.StarBorder, if (h.starred) "Unstar" else "Star") }
                        }
                    }
                }
            }
        }
    }
    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Clear history?") },
            text = { Text("Past bundles are deleted. Starred ones stay.") },
            confirmButton = { TextButton({ clearing = false; store.clearHistory() }) { Text("Clear") } },
            dismissButton = { TextButton({ clearing = false }) { Text("Cancel") } },
        )
    }
}

/** One past fire: exactly what was sent, with re-fire, copy, re-edit and delete. */
@Composable
fun EntryScreen(store: Store, id: String, onBack: () -> Unit, go: (String) -> Unit) {
    val entry = store.entry(id)
    if (entry == null) {
        LaunchedEffect(id) { onBack() }
        return
    }
    val context = LocalContext.current
    val haptic = rememberHaptic(store)
    val chunks = remember(entry.bundle) { bundleChunks(entry.bundle) }
    Page(
        formatTime(entry.time), onBack,
        actions = {
            IconButton({ store.copy(entry.bundle); haptic() }) { Icon(Icons.Filled.ContentCopy, "Copy as text") }
            IconButton({ onBack(); store.deleteHistory(id) }) { Icon(Icons.Filled.Delete, "Delete") }
        },
        bottom = {
            Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ store.reEdit(entry); go("compose") }, Modifier.weight(1f)) { Text("Edit task") }
                Button({ haptic(); store.share(context, entry.bundle, store.useTxt) }, Modifier.weight(1f)) { Text("Fire again") }
            }
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp)) {
            items(chunks) { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun Toggle(title: String, detail: String, on: Boolean, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = set).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (detail.isNotEmpty()) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null)
    }
}

@Composable
private fun <T> Choice(title: String, options: List<Pair<T, String>>, selected: T, set: (T) -> Unit) {
    Text(title)
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (value, label) ->
            SegmentedButton(selected == value, { set(value) }, SegmentedButtonDefaults.itemShape(i, options.size), icon = {}) { Text(label, maxLines = 1) }
        }
    }
}

@Composable
fun SettingsScreen(store: Store, go: (String) -> Unit) {
    val exporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(store::export) }
    val historyExporter = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { it?.let(store::exportHistory) }
    val autoBackup = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) {
        if (it != null) runCatching { store.autoBackup(it) }.onFailure { e -> store.say("Cannot keep access to that file: ${e.message}") }
    }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(store::import) }
    var clearing by rememberSaveable { mutableStateOf<Int?>(null) }
    val context = LocalContext.current

    @Composable
    fun section(title: String) = Text(title, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)

    Column(Modifier.fillMaxSize()) {
        TopAppBar(title = { Text("Settings") })
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            section("Look and feel")
            Choice("Theme", listOf(0 to "System", 1 to "Light", 2 to "Dark"), store.theme) { store.theme = it }
            if (android.os.Build.VERSION.SDK_INT >= 31) Toggle("Wallpaper colours", "", store.dynamicColor) { store.dynamicColor = it }
            Toggle("Haptics", "", store.haptics) { store.haptics = it }

            section("Firing")
            Choice("Share as", listOf(false to ".md", true to ".txt"), store.useTxt) { store.useTxt = it }
            Toggle("Include metadata", "Source, commit, author and license per skill", store.includeMetadata) { store.includeMetadata = it }
            Toggle("Copy after sharing", "Also put the bundle on the clipboard", store.autoCopy) { store.autoCopy = it }
            Choice("Warn above", listOf(50 to "50 KB", 100 to "100 KB", 200 to "200 KB", 500 to "500 KB"), store.warnKb) { store.warnKb = it }

            section("Library and history")
            Toggle("Offer links from clipboard", "Android shows a notice when the app reads it", store.clipboardPrompt) { store.clipboardPrompt = it }
            Choice("Auto-clear history", listOf(0 to "Never", 7 to "7 days", 30 to "30 days", 90 to "90 days"), store.clearDays) {
                if (store.wouldClear(it) > 0) clearing = it else store.setAutoClear(it)
            }

            section("Backup")
            Text("Your skills as one JSON file. Importing never overwrites.", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ runCatching { exporter.launch("skillshelf-backup.json") } }) { Text("Export") }
                OutlinedButton({ runCatching { importer.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) } }) { Text("Import") }
                OutlinedButton({ runCatching { historyExporter.launch("skillshelf-history.json") } }) { Text("History") }
            }
            Toggle("Auto-backup", "Rewrites a file you pick after every library change", store.backupUri.isNotEmpty()) {
                if (it) runCatching { autoBackup.launch("skillshelf-auto-backup.json") } else store.backupUri = ""
            }

            section("Home screen")
            val widgets = android.appwidget.AppWidgetManager.getInstance(context)
            if (android.os.Build.VERSION.SDK_INT >= 26 && widgets.isRequestPinAppWidgetSupported) {
                OutlinedButton({ widgets.requestPinAppWidget(android.content.ComponentName(context, SkillWidget::class.java), null, null) }) {
                    Text("Add widget")
                }
            }

            section("Premium")
            ListItem(
                headlineContent = { Text(if (store.premium) "Premium unlocked" else "Get Premium · ₹29") },
                modifier = Modifier.clickable { go("premium") },
            )

            if (store.hasKey) {
                section("AI skill maker")
                OutlinedButton({ store.removeKey() }) { Text("Remove API key") }
            }

            section("Updates")
            Toggle("Update automatically", "Installs new releases from GitHub", store.autoUpdate) { store.autoUpdate = it }
            OutlinedButton({ store.checkUpdate(manual = true) }) { Text("Check now · v${BuildConfig.VERSION_NAME}") }

            section("Help")
            ListItem(headlineContent = { Text("Show the guide again") }, modifier = Modifier.clickable { store.guided = false })
        }
    }
    clearing?.let { days ->
        AlertDialog(
            onDismissRequest = { clearing = null },
            title = { Text("Delete old history?") },
            text = { Text("${store.wouldClear(days)} entries older than $days days are deleted now. Starred ones stay.") },
            confirmButton = { TextButton({ clearing = null; store.setAutoClear(days) }) { Text("Delete") } },
            dismissButton = { TextButton({ clearing = null }) { Text("Cancel") } },
        )
    }
}
