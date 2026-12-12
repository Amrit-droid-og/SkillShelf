package com.skillshelf.app

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.util.concurrent.Executors
import kotlin.reflect.KProperty

class App : Application() {
    val store by lazy { Store(this) }
}

/** A snackbar, optionally with one action (undo). */
class Snack(val text: String, val action: String? = null, val run: () -> Unit = {})

/** Where the install flow is. Null means waiting for input. */
sealed interface Install {
    data class Loading(val label: String) : Install
    data class Choose(val listing: Listing) : Install
    data class Review(val drafts: List<Skill>) : Install
    data class Failed(val message: String) : Install
}

private const val MAX_HISTORY = 200
private const val MAX_BACKUP_BYTES = 20 * 1024 * 1024
const val SAMPLE_TASK = "Use these skills on the text I paste next."

/** A setting that is Compose state and persists itself. */
private class Pref<T>(initial: T, private val write: (T) -> Unit) {
    private val state: MutableState<T> = mutableStateOf(initial)
    operator fun getValue(owner: Any?, p: KProperty<*>): T = state.value
    operator fun setValue(owner: Any?, p: KProperty<*>, v: T) {
        state.value = v
        write(v)
    }
}

/** All app state. Lives as long as the process, so it survives rotation. */
class Store(private val context: Context) {
    private val io = Executors.newSingleThreadExecutor() // keeps writes in order
    private val scope = MainScope()
    private val libraryFile = AtomicFile(File(context.filesDir, "library.json"))
    private val historyFile = AtomicFile(File(context.filesDir, "history.json"))
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private fun bool(key: String, default: Boolean) = Pref(prefs.getBoolean(key, default)) { prefs.edit().putBoolean(key, it).apply() }
    private fun int(key: String, default: Int) = Pref(prefs.getInt(key, default)) { prefs.edit().putInt(key, it).apply() }
    private fun string(key: String) = Pref(prefs.getString(key, "") ?: "") { prefs.edit().putString(key, it).apply() }
    private fun list(key: String) = Pref(
        JSONArray(prefs.getString(key, "[]")).let { a -> List(a.length()) { a.getString(it) } },
    ) { prefs.edit().putString(key, JSONArray(it).toString()).apply() }

    var guided by bool("guided", false)
    var theme by int("theme", 0) // 0 system, 1 light, 2 dark
    var dynamicColor by bool("dynamic", true)
    var useTxt by bool("txt", false)
    var includeMetadata by bool("metadata", true)
    var warnKb by int("warnKb", 100)
    var haptics by bool("haptics", true)
    var autoCopy by bool("autoCopy", false)
    var clipboardPrompt by bool("clipboard", true)
    var clearDays by int("clearDays", 0)
    var backupUri by string("backupUri")
    var tipSeen by bool("tipSeen", false)
    var autoUpdate by bool("autoUpdate", true)
    private var lastCheck by string("lastCheck")
    /** Identifies this phone to the seller. Survives reinstalls, differs on every phone. */
    @android.annotation.SuppressLint("HardwareIds") // only ever leaves the phone when the buyer sends it
    val deviceCode: String = java.security.MessageDigest.getInstance("SHA-256")
        .digest(android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID).orEmpty().toByteArray())
        .take(6).joinToString("") { "%02X".format(it) }
    private var license by string("license")
    // Checked every start. Updates keep both, so Premium never has to be entered again.
    var premium by mutableStateOf(
        validLicense(prefs.getString("license", "") ?: "", deviceCode) || prefs.getBoolean("premium", false), // 3.0 buyers
    )
        private set
    private var styleName by string("style")
    var style: String
        get() = if (premium) styleName else ""
        set(v) { styleName = v }
    /** Saved skill combinations, each "label\tid,id". */
    var stacks by list("stacks")
    private var seenClip by string("seenClip")

    var offerSeen by bool("offerSeen", false)
    var wantPremium by mutableStateOf(false)
    private fun upsell(text: String) { snack = Snack(text, "Upgrade") { wantPremium = true } }

    private val secrets = Secrets(context)
    var hasKey by mutableStateOf(secrets.has())
        private set
    var aiReply by mutableStateOf("")

    /** The composer is its own autosaved draft. */
    var task by string("task")
    var selected by list("selected")
    var templates by list("templates")

    var snack by mutableStateOf<Snack?>(null)
    fun say(text: String) { snack = Snack(text) }

    var skills by mutableStateOf(emptyList<Skill>())
        private set
    var history by mutableStateOf(emptyList<HistoryEntry>())
        private set
    var install by mutableStateOf<Install?>(null)
    var clipboardUrl by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    init {
        // Read synchronously: a few small files, and no screen can act on a half-loaded library.
        skills = load(libraryFile, ::decodeSkills) ?: builtins().also { write(libraryFile, encodeSkills(it)) }
        val loaded = load(historyFile, ::decodeHistory) ?: emptyList()
        history = pruneHistory(loaded, clearDays, System.currentTimeMillis())
    }

    /** Null if the file does not exist or is unreadable; an unreadable file is kept aside, never overwritten. */
    private fun <T> load(file: AtomicFile, decode: (String) -> T): T? {
        if (!file.baseFile.exists() && !File(file.baseFile.path + ".new").exists()) return null
        return try {
            decode(String(file.readFully()))
        } catch (e: Exception) {
            val kept = File(file.baseFile.path + ".damaged-" + System.currentTimeMillis())
            file.baseFile.renameTo(kept)
            say("Could not read ${file.baseFile.name}. It was kept as ${kept.name}.")
            null
        }
    }

    private fun write(file: AtomicFile, text: String) {
        io.execute {
            var out: java.io.FileOutputStream? = null
            try {
                out = file.startWrite()
                out.write(text.toByteArray())
                file.finishWrite(out)
            } catch (e: Exception) {
                out?.let(file::failWrite)
                scope.launch { say("Could not save: ${e.message}") }
            }
        }
    }

    private fun builtins(): List<Skill> = context.assets.list("skills").orEmpty().sorted().map { slug ->
        val text = context.assets.open("skills/$slug/SKILL.md").bufferedReader().use { it.readText() }
        parseSkill(text, slug).copy(id = "builtin:$slug", builtin = true)
    }

    // ---- library ----

    private fun updateSkills(list: List<Skill>) {
        skills = list
        val json = encodeSkills(list)
        write(libraryFile, json)
        if (backupUri.isNotEmpty()) backup(Uri.parse(backupUri), json, quiet = true)
        updateWidgets(context)
    }

    fun skill(id: String) = skills.firstOrNull { it.id == id }
    private fun libraryFull() = upsell("Free plan holds $FREE_LIMIT skills. Delete one or go Premium.")

    /** False if a new skill does not fit the plan. */
    fun put(skill: Skill): Boolean {
        val exists = skills.any { it.id == skill.id }
        if (!exists && roomFor(skills.size, premium) == 0) {
            libraryFull()
            return false
        }
        updateSkills(if (exists) skills.map { if (it.id == skill.id) skill else it } else skills + skill)
        return true
    }

    fun delete(id: String) {
        val index = skills.indexOfFirst { it.id == id }
        if (index < 0) return
        val gone = skills[index]
        updateSkills(skills - gone)
        snack = Snack("Deleted “${gone.name}”", "Undo") {
            // Otherwise delete, add, undo would slip past the limit.
            if (roomFor(skills.size, premium) == 0) libraryFull()
            else updateSkills(skills.toMutableList().apply { add(index.coerceAtMost(size), gone) })
        }
    }

    // ---- composer ----

    /** Selected, existing, enabled skills in the user's order. */
    fun chosen() = selected.mapNotNull { skill(it) }.filter { it.enabled }.take(if (premium) Int.MAX_VALUE else 1)

    fun toggle(id: String) {
        selected = when {
            id in selected -> selected - id
            premium || chosen().isEmpty() -> selected.filter { skill(it) != null } + id
            else -> listOf(id).also { upsell("Several skills in one prompt is Premium") }
        }
    }

    fun bundle(task: String = this.task) =
        buildBundle(task, chosen(), includeMetadata, STYLES.firstOrNull { it.first == style }?.second.orEmpty())

    fun saveStack() {
        val used = chosen()
        val stack = used.joinToString(" + ") { it.name } + "\t" + used.joinToString(",") { it.id }
        stacks = listOf(stack) + (stacks - stack)
        say("Stack saved")
    }

    // ---- premium ----

    private var payRef by string("payRef")
    var claiming by mutableStateOf(false)
        private set

    /** Asks the key service for this phone's licence until the payment email has arrived (10 minutes). */
    fun claim(ref: String) {
        if (claiming || premium) return
        payRef = ref
        claiming = true
        scope.launch {
            repeat(40) {
                val json = withContext(Dispatchers.IO) {
                    runCatching {
                        val r = realHttp.get("$KEY_SERVICE_URL?code=$deviceCode&ref=$ref", "application/json", 4096)
                        org.json.JSONObject(String(r.body))
                    }.getOrNull()
                }
                when (json?.optString("status")) {
                    "ok" -> { unlock(json.optString("key")); claiming = false; return@launch }
                    "error" -> { payRef = ""; claiming = false; say(json.optString("message")); return@launch }
                }
                delay(15_000)
            }
            claiming = false
            say("Payment not found yet. Tap Unlock Premium again later.")
        }
    }

    /** A payment that was still unconfirmed when the app closed. */
    fun resumeClaim() {
        if (KEY_SERVICE_URL.isNotEmpty() && payRef.isNotEmpty() && !premium) claim(payRef)
    }

    fun unlock(code: String) {
        if (!validLicense(code, deviceCode)) return say("That licence is not valid for this phone")
        license = code.filterNot { it.isWhitespace() }
        premium = true
        val pro = context.assets.list("pro").orEmpty().sorted().map { slug ->
            val text = context.assets.open("pro/$slug/SKILL.md").bufferedReader().use { it.readText() }
            parseSkill(text, slug).copy(id = "pro:$slug", builtin = true)
        }
        updateSkills(mergeSkills(skills, pro))
        say("Premium unlocked")
    }

    // ---- updates ----

    /** Checks GitHub and installs a newer release. Automatic checks run at most every 6 hours. */
    fun checkUpdate(manual: Boolean) {
        val now = System.currentTimeMillis()
        if (!manual && (!autoUpdate || now - (lastCheck.toLongOrNull() ?: 0) < 6 * 3_600_000)) return
        lastCheck = now.toString()
        scope.launch {
            try {
                val release = withContext(Dispatchers.IO) { latestRelease(BuildConfig.VERSION_NAME) }
                if (release == null) {
                    if (manual) say("You have the latest version (${BuildConfig.VERSION_NAME})")
                } else {
                    say("Downloading update ${release.version}…")
                    withContext(Dispatchers.IO) { installRelease(context, release) }
                }
            } catch (e: Exception) {
                if (manual) say("Update check failed: ${e.message}")
            }
        }
    }

    // ---- sharing ----

    private fun bundleFile(bundle: String, txt: Boolean): Uri {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        // Keep recent files: the receiving app may still be reading them.
        dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 86_400_000 }?.forEach { it.delete() }
        val file = File(dir, "skill-bundle-${System.currentTimeMillis()}.${if (txt) "txt" else "md"}")
        file.writeText(bundle)
        return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    }

    private fun sendIntent(uri: Uri, txt: Boolean) = Intent(Intent.ACTION_SEND)
        .setType(if (txt) "text/plain" else "text/markdown")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .apply { clipData = ClipData.newRawUri("Skill bundle", uri) }

    /** Installed AI apps that accept a file, as (label, package). */
    fun aiApps(): List<Pair<String, String>> {
        val pm = context.packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_SEND).setType("text/plain"), 0)
            .map { it.activityInfo.packageName }.distinct()
            .filter { p -> AI_PACKAGES.any { p.startsWith(it) } }
            .map { p -> pm.getApplicationLabel(pm.getApplicationInfo(p, 0)).toString() to p }
    }

    /** Opens the share sheet, or [target] directly. True if it opened. */
    fun share(activity: Context, bundle: String, txt: Boolean, target: String? = null): Boolean = try {
        val send = sendIntent(bundleFile(bundle, txt), txt)
        if (autoCopy) toClipboard(bundle)
        val intent = if (target != null) {
            send.setPackage(target)
        } else {
            Intent.createChooser(send, "Send to AI")
                // Sharing a bundle back into this app is never what was meant.
                .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ComponentName(context, MainActivity::class.java)))
        }
        activity.startActivity(intent)
        true
    } catch (e: Exception) {
        say("Could not share: ${e.message}")
        false
    }

    private fun toClipboard(text: String): Boolean = try {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Skill bundle", text))
        true
    } catch (e: RuntimeException) { // TransactionTooLargeException arrives wrapped
        say("Too large to copy. Share it as a file instead.")
        false
    }

    fun copy(bundle: String): Boolean = toClipboard(bundle).also { if (it) say("Copied to clipboard") }

    // ---- history ----

    private fun updateHistory(list: List<HistoryEntry>) {
        var plain = 0
        history = list.filter { it.starred || ++plain <= MAX_HISTORY }
        write(historyFile, encodeHistory(history))
        updateWidgets(context) // most-fired order
    }

    /** Records the composer's current content as fired. */
    fun record(bundle: String) {
        val used = chosen()
        val now = System.currentTimeMillis()
        val last = history.firstOrNull()
        // Copy then share of the same bundle is one fire.
        if (last != null && last.bundle == bundle && now - last.time < 5 * 60_000) return
        updateHistory(listOf(HistoryEntry(time = now, task = task.trim(), skills = used.map { it.name }, bundle = bundle, skillIds = used.map { it.id })) + history)
    }

    fun entry(id: String) = history.firstOrNull { it.id == id }
    fun star(id: String) = updateHistory(history.map { if (it.id == id) it.copy(starred = !it.starred) else it })

    fun deleteHistory(id: String) {
        val gone = entry(id) ?: return
        updateHistory(history - gone)
        snack = Snack("Removed from history", "Undo") { updateHistory((history + gone).sortedByDescending { it.time }) }
    }

    fun clearHistory() = updateHistory(history.filter { it.starred })

    /** How many entries setting auto-clear to [days] would delete right now. */
    fun wouldClear(days: Int) = history.size - pruneHistory(history, days, System.currentTimeMillis()).size

    fun setAutoClear(days: Int) {
        clearDays = days
        updateHistory(pruneHistory(history, days, System.currentTimeMillis()))
    }

    /** Puts a past fire back in the composer. */
    fun reEdit(entry: HistoryEntry) {
        task = entry.task
        selected = entry.skillIds.ifEmpty { skills.filter { it.name in entry.skills }.map { it.id } }
    }

    // ---- install ----

    fun resetInstall() {
        job?.cancel()
        install = null
    }

    private fun run(label: String, block: suspend () -> Install) {
        job?.cancel()
        install = Install.Loading(label)
        job = scope.launch {
            install = try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Install.Failed(e.message ?: "Install failed")
            }
        }
    }

    fun fetch(url: String) = run("Looking at the link…") {
        val listing = withContext(Dispatchers.IO) { listSkills(url) }
        if (!listing.firstOnly && listing.files.size > 1) {
            Install.Choose(listing)
        } else {
            Install.Review(withContext(Dispatchers.IO) { downloadSkills(listing, listing.files) })
        }
    }

    fun download(listing: Listing, files: List<SkillFile>) = run("Downloading 1 of ${files.size}…") {
        val drafts = withContext(Dispatchers.IO) {
            downloadSkills(listing, files) { i ->
                scope.launch { if (install is Install.Loading) install = Install.Loading("Downloading ${i + 1} of ${files.size}…") }
            }
        }
        Install.Review(drafts)
    }

    fun paste(markdown: String, name: String = "Untitled skill") {
        install = if (markdown.toByteArray().size > MAX_SKILL_BYTES) {
            Install.Failed("Too large (limit ${MAX_SKILL_BYTES / 1024} KB).")
        } else {
            Install.Review(listOf(parseSkill(markdown, name)))
        }
    }

    /** A .md file picked or shared into the app. */
    fun openFile(uri: Uri) {
        // Other apps choose this URI: never let it point back into our own files.
        if (uri.scheme != "content" || uri.authority == "${context.packageName}.files") {
            install = Install.Failed("That file cannot be opened.")
            return
        }
        run("Reading file…") {
            val (text, name) = withContext(Dispatchers.IO) {
                val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "Untitled skill"
                val bytes = context.contentResolver.openInputStream(uri)!!.use { readUpTo(it, MAX_SKILL_BYTES + 1) }
                decodeMarkdown(bytes) to name.substringBeforeLast('.')
            }
            Install.Review(listOf(parseSkill(text, name)))
        }
    }

    fun existing(draft: Skill) = skills.firstOrNull { draft.sourceUrl.isNotEmpty() && it.sourceUrl == draft.sourceUrl }
        ?: skills.firstOrNull { it.content == draft.content }

    /** New version of [old] from [draft], keeping what the user organised. */
    fun updated(old: Skill, draft: Skill) =
        draft.copy(id = old.id, tags = (old.tags + draft.tags).distinct(), enabled = old.enabled, pinned = old.pinned)

    /** Adds new skills, replaces ones from the same source, skips identical ones. */
    fun saveAll(drafts: List<Skill>) {
        var list = skills
        var saved = 0
        var full = false
        for (d in drafts) {
            val old = existing(d)
            if (old?.content == d.content) continue
            if (old == null && roomFor(list.size, premium) == 0) { full = true; continue }
            list = if (old == null) list + d else list.map { if (it.id == old.id) updated(old, d) else it }
            saved++
        }
        updateSkills(list)
        when {
            full -> upsell("Saved $saved. The free plan holds $FREE_LIMIT skills.")
            saved == drafts.size -> say("Saved $saved skill(s)")
            else -> say("Saved $saved, skipped ${drafts.size - saved} already installed")
        }
    }

    // ---- AI assistant (bring your own key) ----

    fun saveKey(key: String) {
        runCatching { secrets.save(key.trim()) }.onFailure { return say("Could not store the key: ${it.message}") }
        hasKey = true
    }

    fun removeKey() {
        secrets.clear()
        hasKey = false
    }

    fun askAi(request: String) {
        val key = secrets.load() ?: return say("Add your API key again").also { removeKey() }
        aiReply = ""
        run("Searching and writing… this can take a minute") {
            val result = withContext(Dispatchers.IO) { runAgent(request, anthropicPost(key)) }
            aiReply = result.reply
            if (result.drafts.isEmpty()) Install.Failed("No skill was created.") else Install.Review(result.drafts)
        }
    }

    // ---- clipboard ----

    /** Offers to install a GitHub link found on the clipboard, once per link. */
    fun checkClipboard() {
        if (!clipboardPrompt || !guided) return
        val cm = context.getSystemService(ClipboardManager::class.java)
        val description = cm.primaryClipDescription ?: return
        if (!description.hasMimeType("text/*")) return
        // Read each clip only once: Android shows a notice every time an app reads it.
        val stamp = if (android.os.Build.VERSION.SDK_INT >= 26) description.timestamp.toString() else ""
        if (stamp == seenClip) return
        seenClip = stamp
        val text = cm.primaryClip?.getItemAt(0)?.text?.toString()?.trim() ?: return
        if (text.length > 500 || !text.contains("github")) return
        val url = normalizeUrl(text)
        clipboardUrl = url.takeIf { runCatching { parseGitHubUrl(it) }.isSuccess && skills.none { s -> s.sourceUrl == url } }
    }

    fun dismissClipboard() { clipboardUrl = null }

    // ---- backup ----

    private fun backup(uri: Uri, json: String, quiet: Boolean) {
        io.execute {
            val error = try {
                context.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(json.toByteArray()) }
                null
            } catch (e: Exception) {
                e.message ?: "unknown error"
            }
            scope.launch {
                if (error != null) say("Backup failed: $error") else if (!quiet) say("Library exported")
            }
        }
    }

    fun export(uri: Uri) = backup(uri, encodeSkills(skills), quiet = false)

    fun autoBackup(uri: Uri) {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        backupUri = uri.toString()
        export(uri)
    }

    fun exportHistory(uri: Uri) = backup(uri, encodeHistory(history), quiet = true).also { say("History exported") }

    fun import(uri: Uri) {
        scope.launch {
            try {
                val incoming = withContext(Dispatchers.IO) {
                    val bytes = context.contentResolver.openInputStream(uri)!!.use { readUpTo(it, MAX_BACKUP_BYTES + 1) }
                    require(bytes.size <= MAX_BACKUP_BYTES) { "Backup is larger than 20 MB" }
                    decodeSkills(String(bytes))
                }
                val before = skills.size
                val merged = mergeSkills(skills, incoming)
                val fresh = merged.drop(before)
                val kept = fresh.take(roomFor(before, premium))
                updateSkills(skills + kept)
                if (kept.size < fresh.size) upsell("Imported ${kept.size}. The free plan holds $FREE_LIMIT skills.")
                else say("Imported ${kept.size} of ${incoming.size} skills (duplicates skipped)")
            } catch (e: Exception) {
                say("Import failed: ${e.message}")
            }
        }
    }
}

private val AI_PACKAGES = listOf(
    "com.openai.chatgpt", "com.anthropic.claude", "com.google.android.apps.bard", "ai.perplexity", "com.microsoft.copilot",
    "com.deepseek", "ai.x.grok", "ai.mistral", "com.poe.android", "com.meta.ai", "com.moonshot", "com.qwen",
)
