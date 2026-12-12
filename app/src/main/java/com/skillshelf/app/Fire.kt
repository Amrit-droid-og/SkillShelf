// The composer: task + skills -> bundle -> share sheet.
@file:OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)

package com.skillshelf.app

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The bundle as monospace lines, chunked so large ones scroll smoothly. */
fun bundleChunks(bundle: String) = bundle.split('\n').chunked(40) { it.joinToString("\n") }

@Composable
fun ComposeScreen(store: Store, onBack: () -> Unit, go: (String) -> Unit) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val haptic = rememberHaptic(store)
    val scope = rememberCoroutineScope()
    val requester = remember { FocusRequester() }
    var preview by rememberSaveable { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var apps by remember { mutableStateOf<List<Pair<String, String>>?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    // Local field state keeps the cursor where it belongs; the store persists the text.
    // A task already fired is selected, so typing replaces it.
    var field by remember {
        val start = if (store.task == store.history.firstOrNull()?.task) 0 else store.task.length
        mutableStateOf(TextFieldValue(store.task, TextRange(start, store.task.length)))
    }
    fun setTask(t: String) { store.task = t; field = TextFieldValue(t, TextRange(t.length)) }

    val chosen = store.chosen()
    val ready = chosen.isNotEmpty() && store.task.isNotBlank()
    val bundle = remember(store.task, chosen, store.includeMetadata, store.style) { store.bundle(store.task) }
    val bytes = remember(bundle) { bundle.toByteArray().size }
    val chunks = remember(bundle, preview) { if (preview) bundleChunks(bundle) else emptyList() }

    LaunchedEffect(Unit) {
        // First fire ever: something to send with one tap.
        if (store.history.isEmpty() && store.task.isEmpty()) setTask(SAMPLE_TASK)
        delay(300) // after the page transition, so the keyboard animates smoothly
        runCatching { requester.requestFocus() } // not attached while previewing
    }

    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let {
            setTask(if (store.task.isBlank() || store.task == SAMPLE_TASK) it else "${store.task.trimEnd()} $it")
        }
    }

    /** Success tick first, then hand over. */
    fun fire(txt: Boolean, target: String? = null) {
        focus.clearFocus()
        haptic()
        sent = true
        scope.launch {
            delay(450)
            if (store.share(context, bundle, txt, target)) store.record(bundle)
            sent = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        Page(
            "Fire", onBack,
            actions = { TextButton({ preview = !preview; focus.clearFocus() }) { Text(if (preview) "Hide preview" else "Preview") } },
            bottom = {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    val tooBig = bytes / 1024 >= store.warnKb
                    Text(
                        // Rough: about four characters per token.
                        "${bundle.length} characters · ~${(bundle.length + 3) / 4} tokens" + if (tooBig) " · over your ${store.warnKb} KB limit" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (tooBig) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        IconButton({ if (store.copy(bundle)) { haptic(); store.record(bundle) } }, enabled = ready) { Icon(Icons.Filled.ContentCopy, "Copy as text") }
                        TextButton({ fire(!store.useTxt) }, enabled = ready) { Text(if (store.useTxt) ".md" else ".txt") }
                        Box(Modifier.weight(1f)) {
                            // Not a Button: it also needs a long press.
                            Surface(
                                Modifier.fillMaxWidth().height(52.dp).clip(CircleShape).combinedClickable(
                                    enabled = ready, role = Role.Button,
                                    onLongClickLabel = "Send to a specific app",
                                    onLongClick = { haptic(); apps = store.aiApps() },
                                    onClick = { fire(store.useTxt) },
                                ),
                                color = if (ready) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = if (ready) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                Row(Modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterVertically) {
                                    Icon(Icons.Filled.Bolt, null)
                                    Text("  Fire", style = MaterialTheme.typography.titleMedium)
                                }
                            }
                            DropdownMenu(apps != null, { apps = null }) {
                                apps?.forEach { (label, pkg) ->
                                    DropdownMenuItem({ Text("Send to $label") }, { apps = null; fire(store.useTxt, pkg) })
                                }
                                if (apps?.isEmpty() == true) DropdownMenuItem({ Text("No AI apps found") }, { apps = null })
                                DropdownMenuItem({ Text("All apps…") }, { apps = null; fire(store.useTxt) })
                            }
                        }
                    }
                }
            },
        ) { pad ->
            LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (preview) {
                    items(chunks) { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    return@LazyColumn
                }
                item(key = "task") {
                    OutlinedTextField(
                        field, { field = it; store.task = it.text },
                        Modifier.fillMaxWidth().focusRequester(requester),
                        label = { Text("Your task") }, minLines = 3, maxLines = 8,
                        trailingIcon = {
                            Column {
                                if (store.task.isNotEmpty()) IconButton({ setTask("") }) { Icon(Icons.Filled.Close, "Clear task") }
                                IconButton({
                                    val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                    runCatching { voice.launch(ask) }.onFailure { store.say("No voice input on this phone") }
                                }) { Icon(Icons.Filled.Mic, "Speak the task") }
                            }
                        },
                    )
                }
                item(key = "quick") {
                    val saved = store.task.trim() in store.templates
                    val recent = store.history.map { it.task }.distinct().filter { it !in store.templates && it != store.task && it != SAMPLE_TASK }.take(4)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (store.task.isNotBlank() && store.task != SAMPLE_TASK) {
                            AssistChip(
                                { store.templates = if (saved) store.templates - store.task.trim() else listOf(store.task.trim()) + store.templates; haptic() },
                                { Text(if (saved) "Saved" else "Save task") },
                                leadingIcon = { Icon(if (saved) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder, null, Modifier.size(18.dp)) },
                            )
                        }
                        store.templates.filter { it != store.task.trim() }.forEach { t ->
                            SuggestionChip({ setTask(t) }, { Text("★ " + t.take(32)) })
                        }
                        recent.forEach { t -> SuggestionChip({ setTask(t) }, { Text(t.take(32)) }) }
                    }
                }
                item(key = "premium") {
                    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip({
                            val text = clipboard.getText()?.text.orEmpty()
                            if (text.isBlank()) store.say("Clipboard is empty") else setTask(store.task.trimEnd() + "\n\n" + text)
                        }, { Text("Paste text to work on") })
                        STYLES.forEach { (name, _) ->
                            FilterChip(
                                store.style == name,
                                { if (store.premium) store.style = if (store.style == name) "" else name else go("premium") },
                                { Text(if (store.premium) name else "🔒 $name") },
                            )
                        }
                        if (store.premium) {
                            if (chosen.size > 1) AssistChip({ store.saveStack() }, { Text("Save stack") })
                            store.stacks.forEach { stack ->
                                val (label, ids) = stack.split('\t', limit = 2)
                                InputChip(
                                    false, { store.selected = ids.split(',') }, { Text(label, maxLines = 1) },
                                    trailingIcon = {
                                        Icon(Icons.Filled.Close, "Delete stack $label", Modifier.size(18.dp).clickable { store.stacks = store.stacks - stack })
                                    },
                                )
                            }
                        }
                    }
                }
                item(key = "skills-header") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Skills" + if (chosen.size > 1) " · hold and drag to reorder" else "", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        TextButton({ picking = !picking; focus.clearFocus() }) { Text(if (picking) "Done" else "Add") }
                    }
                }
                item(key = "chosen") { Reorderable(store, chosen) }
                val others = store.skills.filter { it.enabled && it.id !in store.selected }
                val suggested = if (picking) others.sortedWith(compareByDescending<Skill> { it.pinned }.thenBy { it.name })
                else suggestSkills(store.task.takeIf { it != SAMPLE_TASK }.orEmpty(), others)
                    .ifEmpty { if (chosen.isEmpty()) others.sortedByDescending { it.pinned }.take(5) else emptyList() }
                if (suggested.isNotEmpty()) {
                    item(key = "suggested") {
                        Column {
                            if (!picking) Text("Suggested", style = MaterialTheme.typography.labelMedium)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                suggested.forEach { s ->
                                    AssistChip({ haptic(); store.toggle(s.id) }, { Text(s.name) }, leadingIcon = { Icon(Icons.Filled.Add, null, Modifier.size(18.dp)) })
                                }
                            }
                        }
                    }
                }
                val last = store.history.firstOrNull()
                if (chosen.isEmpty() && last != null) {
                    item(key = "last") {
                        TextButton({ store.selected = last.skillIds }) { Text("Same skills as last fire: ${last.skills.joinToString()}") }
                    }
                }
            }
        }
        AnimatedVisibility(
            sent, Modifier.align(Alignment.Center),
            enter = scaleIn(spring(Spring.DampingRatioMediumBouncy)) + fadeIn(), exit = fadeOut() + scaleOut(),
        ) {
            Box(Modifier.size(120.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary), Alignment.Center) {
                Icon(Icons.Filled.Check, "Bundle ready", Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
    }
}

/** Selected skills, reordered by long-press drag (or accessibility actions). */
@Composable
private fun Reorderable(store: Store, chosen: List<Skill>) {
    val haptic = rememberHaptic(store)
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    var height by remember { mutableIntStateOf(1) }
    val spacing = 6.dp

    fun move(id: String, by: Int) {
        val ids = store.chosen().map { it.id }.toMutableList()
        val from = ids.indexOf(id)
        val to = from + by
        if (from < 0 || to !in ids.indices) return
        ids.add(to, ids.removeAt(from))
        store.selected = ids
    }

    Column(Modifier.animateContentSize(), verticalArrangement = Arrangement.spacedBy(spacing)) {
        chosen.forEachIndexed { i, s ->
            key(s.id) {
                ElevatedCard(
                    Modifier.fillMaxWidth()
                        .zIndex(if (dragging == s.id) 1f else 0f)
                        .graphicsLayer {
                            if (dragging == s.id) { translationY = offset; scaleX = 1.03f; scaleY = 1.03f }
                        }
                        .onSizeChanged { height = it.height }
                        .pointerInput(s.id) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragging = s.id; offset = 0f; haptic() },
                                onDragEnd = { dragging = null },
                                onDragCancel = { dragging = null },
                            ) { change, amount ->
                                change.consume()
                                offset += amount.y
                                val step = height + spacing.toPx()
                                val order = store.chosen().map { it.id }
                                val at = order.indexOf(s.id)
                                if (offset > step / 2 && at < order.lastIndex) { move(s.id, 1); offset -= step; haptic() }
                                if (offset < -step / 2 && at > 0) { move(s.id, -1); offset += step; haptic() }
                            }
                        }
                        .semantics {
                            customActions = listOf(
                                CustomAccessibilityAction("Move up") { move(s.id, -1); true },
                                CustomAccessibilityAction("Move down") { move(s.id, 1); true },
                            )
                        },
                ) {
                    Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.DragHandle, null)
                        Text("${i + 1}. ${s.name}", Modifier.weight(1f).padding(horizontal = 12.dp), maxLines = 1)
                        IconButton({ store.toggle(s.id) }) { Icon(Icons.Filled.Close, "Remove ${s.name}") }
                    }
                }
            }
        }
        if (chosen.isEmpty()) Text("Pick at least one skill below.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

