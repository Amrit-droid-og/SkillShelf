@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.skillshelf.app

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun LibraryScreen(store: Store, go: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var tag by rememberSaveable { mutableStateOf("") }
    var menuFor by rememberSaveable { mutableStateOf<String?>(null) }
    val haptic = rememberHaptic(store)
    val listState = rememberLazyListState()

    val tags = store.skills.flatMap { it.tags }.distinctBy { it.lowercase() }.sortedBy { it.lowercase() }
    val activeTag = tag.takeIf { t -> tags.any { it.equals(t, true) } }
    val shown = store.skills
        .filter { s -> activeTag == null || s.tags.any { it.equals(activeTag, true) } }
        .mapNotNull { s -> searchScore(s, query)?.let { s to it } }
        .sortedWith(compareByDescending<Pair<Skill, Int>> { it.second }.thenByDescending { it.first.pinned }.thenBy { it.first.name.lowercase() })
        .map { it.first }
    val count = store.chosen().size

    Scaffold(
        contentWindowInsets = WindowInsets.statusBars,
        floatingActionButton = {
            // One button that morphs between "add" and "fire the ticked skills".
            val turn by animateFloatAsState(if (count > 0) 360f else 0f, label = "fab")
            ExtendedFloatingActionButton(
                onClick = { haptic(); if (count > 0) go("compose") else { store.resetInstall(); go("add") } },
                // The FAB hides its text from screen readers, so the icon carries the label.
                icon = {
                    Icon(
                        if (count > 0) Icons.Filled.Bolt else Icons.Filled.Add,
                        if (count > 0) "Fire $count selected" else "Add skill",
                        Modifier.rotate(turn),
                    )
                },
                text = { AnimatedContent(count, label = "fabText") { Text(if (it > 0) "Fire $it" else "Add skill") } },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            OutlinedTextField(
                query, { query = it },
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text("Search skills and #tags") },
                leadingIcon = { Icon(Icons.Filled.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Icon(Icons.Filled.Close, "Clear search") } },
                singleLine = true,
                shape = CircleShape,
            )
            if (tags.isNotEmpty()) {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tags.forEach { t ->
                        FilterChip(t.equals(activeTag, true), { tag = if (t.equals(activeTag, true)) "" else t }, { Text(t) })
                    }
                }
            }
            if (count > 0) {
                Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("$count selected", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    TextButton({ store.selected = emptyList() }) { Text("Clear") }
                }
            }
            AnimatedVisibility(store.clipboardUrl != null) {
                val url = store.clipboardUrl.orEmpty()
                Card(Modifier.fillMaxWidth().padding(16.dp, 4.dp)) {
                    Row(Modifier.padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text("Link on your clipboard", style = MaterialTheme.typography.labelLarge)
                            Text(url.removePrefix("https://"), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton({ store.dismissClipboard(); store.fetch(url); go("add") }) { Text("Install") }
                        IconButton(store::dismissClipboard) { Icon(Icons.Filled.Close, "Dismiss") }
                    }
                }
            }
            when {
                store.skills.isEmpty() -> Teach(Icons.Filled.AutoStories, "Your library is empty", "A skill tells an AI how to do something well. Add one from a GitHub link or paste your own.")
                shown.isEmpty() -> Teach(Icons.Filled.SearchOff, "No matches", "Try part of a name, a #tag or an author.")
                else -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(12.dp, 8.dp, 12.dp, 96.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!store.tipSeen) {
                        item(key = "tip") {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "Tap ⚡ to fire. Tap the circle to combine skills. Hold for more.",
                                    Modifier.weight(1f).padding(start = 4.dp), style = MaterialTheme.typography.bodySmall,
                                )
                                TextButton({ store.tipSeen = true }) { Text("Got it") }
                            }
                        }
                    }
                    items(shown, key = { it.id }) { s ->
                        val selected = s.enabled && s.id in store.selected
                        Card(
                            Modifier.animateItem().fillMaxWidth().shared("skill-${s.id}"),
                            colors = CardDefaults.cardColors(
                                if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest,
                            ),
                        ) {
                            Row(
                                Modifier.combinedClickable(
                                    onClick = { go("skill:${s.id}") },
                                    onLongClick = { haptic(); menuFor = s.id },
                                    onLongClickLabel = "Quick actions",
                                ).padding(vertical = 8.dp).alpha(if (s.enabled) 1f else 0.5f),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    Modifier.padding(start = 8.dp).size(48.dp).clip(CircleShape)
                                        .toggleable(selected, enabled = s.enabled, role = Role.Checkbox) { haptic(); store.toggle(s.id) },
                                    Alignment.Center,
                                ) {
                                    AnimatedContent(selected, label = "tick", transitionSpec = { scaleIn() togetherWith scaleOut() }) { on ->
                                        Box(
                                            Modifier.size(40.dp).clip(CircleShape)
                                                .background(if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface),
                                            Alignment.Center,
                                        ) {
                                            if (on) Icon(Icons.Filled.Check, "Selected: ${s.name}", tint = MaterialTheme.colorScheme.onPrimary)
                                            else Text(s.name.take(1).uppercase(), style = MaterialTheme.typography.titleMedium)
                                        }
                                    }
                                }
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (s.pinned) Icon(Icons.Filled.PushPin, "Pinned", Modifier.padding(end = 4.dp).size(14.dp))
                                        Text(s.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Text(
                                        if (s.enabled) s.description else "Disabled",
                                        maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                                if (s.enabled) {
                                    FilledTonalIconButton(
                                        { haptic(); store.selected = listOf(s.id); go("compose") },
                                        Modifier.padding(end = 8.dp),
                                    ) { Icon(Icons.Filled.Bolt, "Fire ${s.name}") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    store.skills.firstOrNull { it.id == menuFor }?.let { s ->
        ModalBottomSheet({ menuFor = null }) {
            fun done(action: () -> Unit) { menuFor = null; action() }
            Text(s.name, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.titleLarge)
            @Composable
            fun row(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, action: () -> Unit) = ListItem(
                headlineContent = { Text(label) },
                leadingContent = { Icon(icon, null) },
                modifier = Modifier.clickable { done(action) },
                colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
            )
            if (s.enabled) row(Icons.Filled.Bolt, "Fire") { store.selected = listOf(s.id); go("compose") }
            row(Icons.Filled.PushPin, if (s.pinned) "Unpin" else "Pin to top") {
                store.put(s.copy(pinned = !s.pinned))
                // Otherwise the list stays anchored on the old first card and the pinned one lands off screen.
                listState.requestScrollToItem(0)
            }
            row(Icons.Filled.Edit, "Edit") { go("edit:${s.id}") }
            row(if (s.enabled) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (s.enabled) "Disable" else "Enable") {
                store.put(s.copy(enabled = !s.enabled))
            }
            row(Icons.Filled.Delete, "Delete") { store.delete(s.id) }
            Spacer(Modifier.height(24.dp))
        }
    }
}
