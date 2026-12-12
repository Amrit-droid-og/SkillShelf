// Add, review, detail, edit and update screens.
package com.skillshelf.app

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun AddScreen(store: Store, onBack: () -> Unit) {
    fun close() { store.resetInstall(); onBack() }
    when (val state = store.install) {
        is Install.Review -> {
            BackHandler { store.resetInstall() }
            if (state.drafts.size == 1) ReviewOne(store, state.drafts[0], onBack) else ReviewMany(store, state.drafts, onBack)
        }
        is Install.Choose -> {
            BackHandler { store.resetInstall() }
            ChooseScreen(store, state.listing)
        }
        else -> AddInput(store, state, ::close)
    }
}

@Composable
private fun AddInput(store: Store, state: Install?, onClose: () -> Unit) {
    var url by rememberSaveable { mutableStateOf("") }
    var text by remember { mutableStateOf("") } // not saveable: can be large
    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(store::openFile) }
    BackHandler(onBack = onClose)
    Page("Add skill", onClose) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                url, { url = it }, Modifier.fillMaxWidth(),
                label = { Text("GitHub or .md link") }, placeholder = { Text("owner/repo") },
                singleLine = true, isError = state is Install.Failed,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { if (url.isNotBlank()) store.fetch(url) }),
                supportingText = { Text(if (state is Install.Failed) state.message else "A repo with many skills lets you pick several.") },
            )
            Button({ store.fetch(url) }, Modifier.fillMaxWidth(), enabled = url.isNotBlank() && state !is Install.Loading) { Text("Preview") }
            AssistantCard(store, busy = state is Install.Loading)
            AnimatedContent(state as? Install.Loading, label = "loading") { loading ->
                if (loading != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(loading.label)
                        Skeleton()
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        HorizontalDivider()
                        OutlinedButton({ runCatching { filePicker.launch(arrayOf("text/*", "application/octet-stream")) } }, Modifier.fillMaxWidth()) {
                            Icon(Icons.Filled.UploadFile, null)
                            Text("  Open a .md file")
                        }
                        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth(), label = { Text("Or paste markdown here") }, minLines = 4, maxLines = 10)
                        if (text.isNotBlank()) Button({ store.paste(text) }, Modifier.fillMaxWidth()) { Text("Preview pasted text") }
                    }
                }
            }
        }
    }
}

/** Only does anything with the user's own API key. */
@Composable
private fun AssistantCard(store: Store, busy: Boolean) {
    var request by rememberSaveable { mutableStateOf("") }
    var key by remember { mutableStateOf("") } // never saved into instance state
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("AI skill maker (your own key)", style = MaterialTheme.typography.titleSmall)
            if (store.hasKey) {
                OutlinedTextField(request, { request = it }, Modifier.fillMaxWidth(), label = { Text("What skill do you need?") }, maxLines = 4)
                Button({ store.askAi(request) }, Modifier.fillMaxWidth(), enabled = request.isNotBlank() && !busy) { Text("Search and create") }
                if (store.aiReply.isNotEmpty()) Text(store.aiReply, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(
                    "Paste a Claude API key to let Claude search the web and write skills for you. The key is encrypted on this phone. " +
                        "Requests go to Anthropic and are billed to your account.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    key, { key = it }, Modifier.fillMaxWidth(), label = { Text("API key") }, singleLine = true,
                    visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Password),
                )
                Button({ store.saveKey(key); key = "" }, enabled = key.isNotBlank()) { Text("Save key") }
            }
        }
    }
}

@Composable
private fun ChooseScreen(store: Store, listing: Listing) {
    val installed = remember(listing) { listing.files.filter { f -> store.skills.any { it.sourceUrl == f.sourceUrl } }.map { it.path }.toSet() }
    var picked by rememberSaveable(listing.version) { mutableStateOf(ArrayList(listing.files.map { it.path } - installed)) }
    Page(
        "${listing.files.size} skills found", { store.resetInstall() },
        actions = {
            TextButton({ picked = ArrayList(if (picked.size == listing.files.size) emptyList() else listing.files.map { it.path }) }) {
                Text(if (picked.size == listing.files.size) "None" else "All")
            }
        },
        bottom = {
            Button(
                { store.download(listing, listing.files.filter { it.path in picked }) },
                Modifier.fillMaxWidth().padding(16.dp, 8.dp), enabled = picked.isNotEmpty(),
            ) { Text("Preview ${picked.size}") }
        },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize()) {
            items(listing.files, key = { it.path }) { f ->
                val on = f.path in picked
                ListItem(
                    modifier = Modifier.toggleable(on, role = Role.Checkbox) { picked = ArrayList(if (it) picked + f.path else picked - f.path) },
                    leadingContent = { Checkbox(on, null) },
                    headlineContent = { Text(f.fallbackName) },
                    supportingContent = { Text(f.path + if (f.path in installed) " · installed" else "") },
                )
            }
        }
    }
}

/** Source, license and warnings: what to check before trusting a skill. */
@Composable
private fun Trust(skill: Skill) {
    val uri = LocalUriHandler.current
    val warnings = remember(skill.content) { injectionWarnings(skill.content) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (skill.description.isNotEmpty()) Text(skill.description)
            val small = MaterialTheme.typography.bodySmall
            if (skill.author.isNotEmpty()) Text("Author: ${skill.author}", style = small)
            Text("License: ${skill.license.ifEmpty { "none stated" }}", style = small)
            if (skill.version.isNotEmpty()) Text("Version: ${skill.version.take(40)}", style = small)
            Text("Source: ${skill.sourceUrl.ifEmpty { if (skill.builtin) "built in" else "added by you" }}", style = small)
            if (skill.modified) Text("Modified from source", color = MaterialTheme.colorScheme.tertiary, style = small)
            if (skill.sourceUrl.startsWith("https://")) TextButton({ runCatching { uri.openUri(skill.sourceUrl) } }) { Text("Open source") }
        }
    }
    if (warnings.isNotEmpty()) {
        Card(colors = CardDefaults.cardColors(MaterialTheme.colorScheme.errorContainer)) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Text("Read this one carefully. It:", style = MaterialTheme.typography.titleSmall)
                warnings.forEach { Text("• $it") }
            }
        }
    }
}

@Composable
private fun SkillBody(skill: Skill, modifier: Modifier, header: @Composable ColumnScope.() -> Unit) {
    var raw by rememberSaveable { mutableStateOf(false) }
    Column(modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        header()
        Trust(skill)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(!raw, { raw = false }, { Text("Preview") })
            FilterChip(raw, { raw = true }, { Text("Raw") })
        }
        if (raw) SelectionContainer { Text(skill.content, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        else Markdown(skill.content)
    }
}

@Composable
private fun ReviewOne(store: Store, draft: Skill, onDone: () -> Unit) {
    val existing = remember(draft.id) { store.existing(draft) }
    val same = existing?.content == draft.content
    var name by rememberSaveable(draft.id) { mutableStateOf(draft.name) }
    var tags by rememberSaveable(draft.id) { mutableStateOf(draft.tags.joinToString(", ")) }
    val haptic = rememberHaptic(store)
    fun edited() = draft.copy(name = oneLine(name).ifEmpty { draft.name }, tags = parseTags(tags))
    fun save(skill: Skill) {
        haptic()
        if (!store.put(skill)) return // library full: stay here so nothing is lost
        store.say("Saved “${skill.name}”")
        onDone()
    }
    Page(
        "Preview", { store.resetInstall() },
        bottom = {
            Row(Modifier.padding(16.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    same -> Button(onDone, Modifier.fillMaxWidth()) { Text("Already installed — done") }
                    existing != null -> {
                        OutlinedButton({ save(edited()) }, Modifier.weight(1f)) { Text("Keep both") }
                        Button({ save(store.updated(existing, edited())) }, Modifier.weight(1f)) { Text("Update") }
                    }
                    else -> Button({ save(edited()) }, Modifier.fillMaxWidth()) { Text("Save") }
                }
            }
        },
    ) { pad ->
        SkillBody(draft, Modifier.padding(pad)) {
            if (existing != null && !same) {
                Text(
                    "“${existing.name}” from this source is already saved." + if (existing.modified) " Update discards your edits." else "",
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (draft.version.startsWith("unpinned") && draft.sourceUrl.isNotEmpty()) {
                Text("Not pinned to a commit: the source can change.", color = MaterialTheme.colorScheme.error)
            }
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            OutlinedTextField(tags, { tags = it }, Modifier.fillMaxWidth(), label = { Text("Tags (comma separated)") }, singleLine = true)
        }
    }
}

@Composable
private fun ReviewMany(store: Store, drafts: List<Skill>, onDone: () -> Unit) {
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val haptic = rememberHaptic(store)
    Page(
        "Preview ${drafts.size} skills", { store.resetInstall() },
        bottom = { Button({ haptic(); store.saveAll(drafts); onDone() }, Modifier.fillMaxWidth().padding(16.dp, 8.dp)) { Text("Save ${drafts.size}") } },
    ) { pad ->
        LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(drafts, key = { it.id }) { d ->
                val warnings = remember(d.content) { injectionWarnings(d.content) }
                val old = remember(d.id) { store.existing(d) }
                Card(onClick = { open = if (open == d.id) null else d.id }, modifier = Modifier.fillMaxWidth().animateContentSize()) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(d.name, style = MaterialTheme.typography.titleMedium)
                        Text("License: ${d.license.ifEmpty { "none stated" }}", style = MaterialTheme.typography.bodySmall)
                        if (old != null) Text(if (old.content == d.content) "Already installed, will be skipped" else "Will update the installed one" + if (old.modified) " and discard your edits" else "", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        if (warnings.isNotEmpty()) Text("Warning: " + warnings.joinToString("; "), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        if (open == d.id) {
                            Trust(d)
                            Markdown(d.content)
                        } else {
                            Text(d.description, maxLines = 2, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DetailScreen(store: Store, id: String, onBack: () -> Unit, go: (String) -> Unit) {
    val skill = store.skill(id)
    if (skill == null) {
        LaunchedEffect(id) { onBack() }
        return
    }
    val haptic = rememberHaptic(store)
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.shared("skill-$id")) {
        Page(
            skill.name, onBack,
            actions = {
                IconButton({ store.put(skill.copy(pinned = !skill.pinned)); haptic() }) {
                    Icon(if (skill.pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin, if (skill.pinned) "Unpin" else "Pin")
                }
                IconButton({ go("edit:$id") }) { Icon(Icons.Filled.Edit, "Edit") }
                IconButton({ menu = true }) { Icon(Icons.Filled.MoreVert, "More") }
                DropdownMenu(menu, { menu = false }) {
                    if (skill.sourceUrl.startsWith("https://")) DropdownMenuItem({ Text("Check for update") }, { menu = false; go("update:$id") })
                    DropdownMenuItem({ Text("Delete") }, { menu = false; onBack(); store.delete(id) })
                }
            },
            bottom = {
                if (skill.enabled) {
                    Button({ haptic(); store.selected = listOf(id); go("compose") }, Modifier.fillMaxWidth().padding(16.dp, 8.dp).height(52.dp)) {
                        Icon(Icons.Filled.Bolt, null)
                        Text("  Fire", style = MaterialTheme.typography.titleMedium)
                    }
                }
            },
        ) { pad ->
            SkillBody(skill, Modifier.padding(pad)) {
                Row(
                    Modifier.fillMaxWidth().toggleable(skill.enabled, role = Role.Switch) { store.put(skill.copy(enabled = it)) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Enabled", Modifier.weight(1f))
                    Switch(skill.enabled, null)
                }
                if (skill.tags.isNotEmpty()) Text(skill.tags.joinToString("  ") { "#$it" }, style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
fun EditScreen(store: Store, id: String, onBack: () -> Unit) {
    val skill = store.skill(id)
    if (skill == null) {
        LaunchedEffect(id) { onBack() }
        return
    }
    var name by rememberSaveable { mutableStateOf(skill.name) }
    var description by rememberSaveable { mutableStateOf(skill.description) }
    var tags by rememberSaveable { mutableStateOf(skill.tags.joinToString(", ")) }
    var content by remember { mutableStateOf(skill.content) } // not saveable: can exceed the state size limit
    var discarding by rememberSaveable { mutableStateOf(false) }
    val dirty = content != skill.content || name != skill.name || description != skill.description || tags != skill.tags.joinToString(", ")
    fun leave() { if (dirty) discarding = true else onBack() }
    BackHandler(onBack = ::leave)
    if (discarding) {
        AlertDialog(
            onDismissRequest = { discarding = false },
            title = { Text("Discard changes?") },
            confirmButton = { TextButton({ discarding = false; onBack() }) { Text("Discard") } },
            dismissButton = { TextButton({ discarding = false }) { Text("Keep editing") } },
        )
    }
    fun save() {
        val clean = sanitize(content)
        if (clean.toByteArray().size > MAX_SKILL_BYTES) {
            store.say("Too large (limit ${MAX_SKILL_BYTES / 1024} KB)")
            return
        }
        val changed = clean != skill.content || oneLine(name) != skill.name || oneLine(description) != skill.description
        store.put(
            skill.copy(
                name = oneLine(name), description = oneLine(description), tags = parseTags(tags), content = clean,
                modified = skill.modified || (changed && (skill.builtin || skill.sourceUrl.isNotEmpty())),
            ),
        )
        onBack()
    }
    Page("Edit skill", ::leave, actions = { TextButton(::save, enabled = name.isNotBlank() && content.isNotBlank()) { Text("Save") } }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
            OutlinedTextField(description, { description = it }, Modifier.fillMaxWidth(), label = { Text("Description") }, maxLines = 2)
            OutlinedTextField(tags, { tags = it }, Modifier.fillMaxWidth(), label = { Text("Tags (comma separated)") }, singleLine = true)
            OutlinedTextField(
                content, { content = it }, Modifier.fillMaxWidth().weight(1f).padding(bottom = 8.dp),
                label = { Text("Markdown") }, textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            )
        }
    }
}

/** Fetches the latest version and shows what changed before anything is replaced. */
@Composable
fun UpdateScreen(store: Store, id: String, onBack: () -> Unit) {
    val skill = store.skill(id)
    if (skill == null) {
        LaunchedEffect(id) { onBack() }
        return
    }
    var latest by remember { mutableStateOf<Skill?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(attempt) {
        error = null
        try {
            latest = withContext(Dispatchers.IO) { fetchSkill(skill.sourceUrl) }
        } catch (e: FetchError) {
            error = e.message
        }
    }
    val new = latest
    val changed = new != null && new.content != skill.content
    val diff = remember(new?.content) { if (new != null && changed) lineDiff(skill.content, new.content) else emptyList() }
    Page(
        "Update", onBack,
        bottom = {
            if (changed) {
                Button({ store.put(store.updated(skill, new!!)); store.say("Updated"); onBack() }, Modifier.fillMaxWidth().padding(16.dp, 8.dp)) {
                    Text(if (skill.modified) "Replace my edits with this" else "Update")
                }
            }
        },
    ) { pad ->
        when {
            error != null -> Teach(Icons.Filled.CloudOff, "Could not check", error!!, Modifier.padding(pad)) { Button({ attempt++ }) { Text("Retry") } }
            new == null -> Skeleton(Modifier.padding(pad).padding(16.dp))
            !changed -> Teach(Icons.Filled.CheckCircle, "Up to date", "The source matches your copy.", Modifier.padding(pad))
            else -> LazyColumn(Modifier.padding(pad).fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
                item {
                    Text("${diff.count { it.first == '+' }} lines added, ${diff.count { it.first == '-' }} removed · ${new.version.take(12)}")
                    injectionWarnings(new.content).forEach { Text("Warning: $it", color = MaterialTheme.colorScheme.error) }
                }
                items(diff) { (kind, line) ->
                    val background = when (kind) {
                        '+' -> MaterialTheme.colorScheme.tertiaryContainer
                        '-' -> MaterialTheme.colorScheme.errorContainer
                        else -> androidx.compose.ui.graphics.Color.Transparent
                    }
                    Text("$kind $line", Modifier.fillMaxWidth().background(background), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
