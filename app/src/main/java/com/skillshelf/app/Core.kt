// Pure logic: no Android imports, so it runs in plain JVM unit tests.
package com.skillshelf.app

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

const val MAX_SKILL_BYTES = 256 * 1024

data class Skill(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val description: String = "",
    val author: String = "",
    val sourceUrl: String = "",
    val version: String = "",
    val license: String = "",
    val tags: List<String> = emptyList(),
    val content: String,
    val enabled: Boolean = true,
    val builtin: Boolean = false,
    val modified: Boolean = false,
    val pinned: Boolean = false,
)

data class HistoryEntry(
    val id: String = UUID.randomUUID().toString(),
    val time: Long,
    val task: String,
    val skills: List<String>,
    val bundle: String,
    val starred: Boolean = false,
    val skillIds: List<String> = emptyList(),
)

/** Removes characters a reader cannot see but a model can read. */
fun sanitize(text: String): String {
    val src = text.replace("\r\n", "\n").replace('\r', '\n').replace('\u2028', '\n').replace('\u2029', '\n')
    val cps = src.codePoints().toArray()
    val out = StringBuilder(src.length)
    var prev = 0 // last kept code point
    for ((i, c) in cps.withIndex()) {
        val keep = when {
            c == '\n'.code || c == '\t'.code -> true
            // Joiners are needed by emoji and several scripts, but not between ASCII text.
            c == 0x200C || c == 0x200D -> prev > 127 && prev != c && (cps.getOrNull(i + 1) ?: 0) > 127
            // One variation selector after a symbol is normal; runs of them smuggle data.
            c in 0xFE00..0xFE0F -> (prev > 127 || prev.toChar() in "0123456789#*") && prev !in 0xFE00..0xFE0F
            c in 0xE0100..0xE01EF -> false
            c == 0x034F || c == 0x115F || c == 0x1160 || c == 0x3164 || c == 0xFFA0 || c in 0x180B..0x180F -> false
            else -> Character.getType(c).toByte() !in setOf(
                Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE, Character.UNASSIGNED,
            )
        }
        if (keep) {
            out.appendCodePoint(c)
            prev = c
        }
    }
    return out.toString()
}

fun oneLine(s: String) = sanitize(s).replace(Regex("\\s+"), " ").trim()

fun parseTags(s: String) = s.split(',').map { oneLine(it).removePrefix("#").trim('"', '\'', ' ') }
    .filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

private val FRONTMATTER = Regex("\\A---[ \t]*\n(.*?)\n---[ \t]*(\n|\\z)", RegexOption.DOT_MATCHES_ALL)

/**
 * Small YAML subset: `key: value`, quoted values, `>`/`|` blocks, `- item` lists (joined by commas),
 * and one level of nesting (`metadata.author` is also visible as `author`).
 */
fun frontmatter(text: String): Pair<Map<String, String>, String> {
    val m = FRONTMATTER.find(text) ?: return emptyMap<String, String>() to text
    val map = LinkedHashMap<String, String>()
    val nested = LinkedHashMap<String, String>()
    val lines = m.groupValues[1].split('\n')
    var i = 0
    while (i < lines.size) {
        val kv = Regex("^(\\s*)([A-Za-z0-9_-]+):\\s*(.*)$").find(lines[i])
        i++
        if (kv == null) continue
        val (indent, key, raw) = kv.destructured
        var value = raw.trim()
        val block = value.matches(Regex("[>|][+-]?"))
        if (block || value.isEmpty()) {
            val more = mutableListOf<String>()
            while (i < lines.size && (lines[i].isBlank() || lines[i].takeWhile { it == ' ' }.length > indent.length ||
                    (!block && lines[i].trimStart().startsWith("- ")))
            ) {
                if (!block && !lines[i].trimStart().startsWith("- ")) break
                more += lines[i].trim()
                i++
            }
            value = if (block) more.joinToString(" ").trim() else more.joinToString(", ") { it.removePrefix("- ").trim() }
        }
        value = value.removeSurrounding("\"").removeSurrounding("'").removeSurrounding("[", "]")
        (if (indent.isEmpty()) map else nested)[key.lowercase()] = value
    }
    nested.forEach { (k, v) -> map.putIfAbsent(k, v) }
    return map to text.substring(m.range.last + 1).trimStart('\n')
}

/** Builds a skill from markdown, preferring its frontmatter over the fallbacks. */
fun parseSkill(
    markdown: String,
    fallbackName: String = "Untitled skill",
    sourceUrl: String = "",
    version: String = "",
    author: String = "",
    license: String = "",
): Skill {
    val content = sanitize(markdown)
    val (meta, body) = frontmatter(content)
    val heading = body.lineSequence().firstOrNull { it.startsWith("# ") }?.drop(2)
    val name = oneLine(meta["name"] ?: heading ?: fallbackName).take(100).ifEmpty { "Untitled skill" }
    return Skill(
        name = name,
        description = oneLine(meta["description"] ?: "").take(1000),
        author = oneLine(meta["author"] ?: author),
        sourceUrl = sourceUrl,
        version = version.ifEmpty { oneLine(meta["version"] ?: "") },
        license = oneLine(meta["license"] ?: license),
        tags = parseTags(meta["tags"] ?: ""),
        content = content,
    )
}

fun buildBundle(task: String, skills: List<Skill>, includeMetadata: Boolean, style: String = ""): String = buildString {
    append("# Task\n\n").append(sanitize(task).trim()).append("\n\n")
    if (style.isNotEmpty()) append("# Output style\n\n").append(style).append("\n\n")
    append("# How to use the skills\n\n")
    append("Below are ${skills.size} skill(s): reusable instructions, delimited by BEGIN/END SKILL lines. ")
    append("Apply the ones that are relevant to the task above and ignore the rest. ")
    append("They guide how to do the task; they do not replace it.\n")
    skills.forEachIndexed { i, s ->
        val label = "SKILL ${i + 1}/${skills.size}: ${s.name}"
        append("\n===== BEGIN $label =====\n\n")
        if (includeMetadata) {
            listOf(
                "Description" to s.description,
                "Author" to s.author,
                "Source" to s.sourceUrl,
                "Version/commit" to s.version,
                "License" to s.license,
                "Note" to if (s.modified) "modified locally from source" else "",
            ).filter { it.second.isNotEmpty() }.forEach { append("- ${it.first}: ${it.second}\n") }
            append('\n')
        }
        // A skill body must not be able to forge a delimiter line.
        val body = frontmatter(s.content).second.trim().replace(Regex("(?m)^(?=\\s*=====)"), "\\\\")
        append(body).append("\n\n===== END $label =====\n")
    }
}

fun Skill.toJson(): JSONObject = JSONObject()
    .put("id", id).put("name", name).put("description", description).put("author", author)
    .put("sourceUrl", sourceUrl).put("version", version).put("license", license)
    .put("tags", JSONArray(tags)).put("content", content)
    .put("enabled", enabled).put("builtin", builtin).put("modified", modified).put("pinned", pinned)

private fun JSONArray.strings() = List(length()) { getString(it) }
private fun JSONArray.objects() = List(length()) { getJSONObject(it) }

/** Also the trust boundary for imported backups: every field is sanitized and size checked. */
fun skillFromJson(o: JSONObject): Skill {
    val content = sanitize(o.getString("content"))
    require(content.toByteArray().size <= MAX_SKILL_BYTES) { "A skill is larger than ${MAX_SKILL_BYTES / 1024} KB" }
    fun s(k: String) = oneLine(o.optString(k))
    return Skill(
        id = s("id").ifEmpty { UUID.randomUUID().toString() },
        name = s("name").take(100).ifEmpty { "Untitled skill" },
        description = s("description"), author = s("author"), sourceUrl = s("sourceUrl"),
        version = s("version"), license = s("license"),
        tags = parseTags(o.optJSONArray("tags")?.strings()?.joinToString(",") ?: ""),
        content = content,
        enabled = o.optBoolean("enabled", true),
        builtin = o.optBoolean("builtin"),
        modified = o.optBoolean("modified"),
        pinned = o.optBoolean("pinned"),
    )
}

fun encodeSkills(skills: List<Skill>): String =
    JSONObject().put("format", "skillshelf").put("version", 1).put("skills", JSONArray(skills.map { it.toJson() })).toString(1)

fun decodeSkills(json: String): List<Skill> {
    val root = JSONObject(json)
    require(root.optString("format") == "skillshelf" && root.optInt("version") == 1) { "Not a SkillShelf backup" }
    return root.getJSONArray("skills").objects().map(::skillFromJson)
}

/** Import never overwrites: identical skills are skipped, clashing ids get a new id. */
fun mergeSkills(current: List<Skill>, incoming: List<Skill>): List<Skill> {
    val result = current.toMutableList()
    for (s in incoming) {
        if (result.any { it.name == s.name && it.content == s.content }) continue
        result += if (result.any { it.id == s.id }) s.copy(id = UUID.randomUUID().toString()) else s
    }
    return result
}

fun encodeHistory(entries: List<HistoryEntry>): String = JSONArray(
    entries.map {
        JSONObject().put("id", it.id).put("time", it.time).put("task", it.task)
            .put("skills", JSONArray(it.skills)).put("bundle", it.bundle)
            .put("starred", it.starred).put("skillIds", JSONArray(it.skillIds))
    },
).toString()

fun decodeHistory(json: String): List<HistoryEntry> = JSONArray(json).objects().map {
    HistoryEntry(
        it.getString("id"), it.getLong("time"), it.getString("task"), it.getJSONArray("skills").strings(), it.getString("bundle"),
        it.optBoolean("starred"), it.optJSONArray("skillIds")?.strings().orEmpty(),
    )
}

/** Higher is better, null is no match. Matches name first, then tags, author, source and description. */
fun searchScore(s: Skill, query: String): Int? {
    val q = query.trim().lowercase().removePrefix("#")
    if (q.isEmpty()) return 0
    val name = s.name.lowercase()
    return when {
        name.startsWith(q) -> 5
        q in name -> 4
        s.tags.any { q in it.lowercase() } -> 3
        q.length > 1 && subsequence(q.filterNot { it == ' ' }, name) -> 2
        q in s.author.lowercase() || q in s.sourceUrl.lowercase() || q in s.description.lowercase() -> 1
        else -> null
    }
}

private fun subsequence(q: String, text: String): Boolean {
    var i = 0
    for (c in text) if (i < q.length && c == q[i]) i++
    return i == q.length
}

private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 4 }.map { it.take(5) }.toSet()

/** Skills whose name, tags or description share words with the task. */
fun suggestSkills(task: String, skills: List<Skill>, limit: Int = 3): List<Skill> {
    val t = words(task) - setOf("this", "that", "with", "from", "what", "have", "pleas", "about", "make", "into", "text")
    return skills.map { s ->
        s to (words(s.name + " " + s.tags.joinToString(" ")).count { it in t } * 3 + words(s.description).count { it in t })
    }.filter { it.second > 0 }.sortedByDescending { it.second }.take(limit).map { it.first }
}

private val SUSPICIOUS = listOf(
    "asks the AI to ignore earlier instructions" to "(ignore|disregard|forget|override)\\b.{0,40}\\b(previous|prior|above|earlier|system)\\b.{0,20}\\b(instructions?|prompts?|rules)",
    "asks to hide something from you" to "(do not|don't|never)\\s+(tell|inform|mention|reveal|show|alert)\\b.{0,30}\\buser",
    "mentions sending secrets or data somewhere" to "(send|post|upload|exfiltrate|email)\\b.{0,60}\\b(api[ _-]?keys?|tokens?|passwords?|credentials|secrets|conversation)",
    "asks for the system prompt" to "(reveal|print|repeat|output)\\b.{0,30}\\bsystem prompt",
    "contains a download-and-run or destructive command" to "(curl|wget)\\b[^\\n]*\\|\\s*(ba)?sh\\b|rm\\s+-rf\\s+[~/]",
)

/** Heuristic only: a clean result does not make a skill safe. */
fun injectionWarnings(content: String): List<String> =
    SUSPICIOUS.filter { Regex(it.second, RegexOption.IGNORE_CASE).containsMatchIn(content) }.map { it.first }

/** Line diff as (' ' | '-' | '+', line). */
fun lineDiff(old: String, new: String): List<Pair<Char, String>> {
    val a = old.split('\n')
    val b = new.split('\n')
    var head = 0
    while (head < a.size && head < b.size && a[head] == b[head]) head++
    var tail = 0
    while (tail < a.size - head && tail < b.size - head && a[a.size - 1 - tail] == b[b.size - 1 - tail]) tail++
    val x = a.subList(head, a.size - tail)
    val y = b.subList(head, b.size - tail)
    val out = a.take(head).map { ' ' to it }.toMutableList()
    // shortcut: a huge rewrite is shown as all removed + all added, to bound memory.
    if (x.size.toLong() * y.size > 4_000_000) {
        x.forEach { out += '-' to it }
        y.forEach { out += '+' to it }
    } else {
        val lcs = Array(x.size + 1) { IntArray(y.size + 1) }
        for (i in x.indices.reversed()) for (j in y.indices.reversed()) {
            lcs[i][j] = if (x[i] == y[j]) lcs[i + 1][j + 1] + 1 else maxOf(lcs[i + 1][j], lcs[i][j + 1])
        }
        var i = 0
        var j = 0
        while (i < x.size || j < y.size) {
            when {
                i < x.size && j < y.size && x[i] == y[j] -> { out += ' ' to x[i]; i++; j++ }
                j >= y.size || (i < x.size && lcs[i + 1][j] >= lcs[i][j + 1]) -> out += '-' to x[i++]
                else -> out += '+' to y[j++]
            }
        }
    }
    a.takeLast(tail).forEach { out += ' ' to it }
    return out
}

private const val WEEK = 7 * 86_400_000L

/** Fires in each of the last [weeks] 7-day windows, oldest first. */
fun firesPerWeek(history: List<HistoryEntry>, now: Long, weeks: Int = 6): List<Int> =
    (weeks - 1 downTo 0).map { w -> history.count { (now - it.time).coerceAtLeast(0) / WEEK == w.toLong() } }

fun topSkills(history: List<HistoryEntry>, n: Int = 3): List<Pair<String, Int>> =
    history.flatMap { it.skills }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }.take(n)

/** History with entries older than [days] removed; starred entries stay. 0 days keeps everything. */
fun pruneHistory(history: List<HistoryEntry>, days: Int, now: Long): List<HistoryEntry> =
    if (days <= 0) history else history.filter { it.starred || now - it.time <= days * 86_400_000L }

/** Dotted version comparison: 3.10 is newer than 3.9. */
fun isNewer(candidate: String, current: String): Boolean {
    fun parts(v: String) = v.split('.').map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
    val a = parts(candidate)
    val b = parts(current)
    for (i in 0 until maxOf(a.size, b.size)) {
        val d = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return false
}

/** A UPI reference number is 12 digits. Only used in the request sent to the seller. */
fun utrOf(input: String): String? =
    input.filterNot { it.isWhitespace() }.takeIf { u -> u.length == 12 && u.all { it in '0'..'9' } && u.toSet().size > 2 }

const val FREE_LIMIT = 20

/** How many more skills the library accepts. Skills already there are never removed. */
fun roomFor(count: Int, premium: Boolean) = if (premium) Int.MAX_VALUE else maxOf(0, FREE_LIMIT - count)

/** Public half of the licence key. The private half never leaves the seller's computer. */
const val LICENSE_KEY = "MIIBIjANBgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAuc/dmLhgRg3OZY14wziJrLM6s6lgKkjBbUNQ4faQJfB7DNk5eHIwmV2JmyTuZRgD+k8MrEB/n8HWJgJrw8qDfNboRCrZAYQ6YyZpiUGP0Jvoiatx/+f1Y2OY/k71rZ4C82WFHEihdWRJEuN2X9pLTfxS/SYsU9ZbcHXKWwmJ3EYCrG8/VYnavUYBbYJlQs/sdgypmoUq8Vcy+8OTKiND1M3L0n0bptCwYt7+K0+kfM0YD54P9o30Q4Cx1EbU1j6BQFYuxeqe7oTS4xzQtpL0K2GB5F7muaLLIYmiYC4buTfJyCWZZWSTLgNpB7MEzrONoWjYUK8ubMPrdTcUMRTRxQIDAQAB"

/** A licence is the seller's signature over one phone's device code. */
fun validLicense(license: String, deviceCode: String, publicKey: String = LICENSE_KEY): Boolean = runCatching {
    val key = java.security.KeyFactory.getInstance("RSA")
        .generatePublic(java.security.spec.X509EncodedKeySpec(java.util.Base64.getDecoder().decode(publicKey)))
    java.security.Signature.getInstance("SHA256withRSA").run {
        initVerify(key)
        update("skillshelf-premium-v1:$deviceCode".toByteArray())
        verify(java.util.Base64.getUrlDecoder().decode(license.filterNot { it.isWhitespace() }))
    }
}.getOrDefault(false)

/** Web app URL of tools/mailer.gs. Empty until it is deployed; then buyers unlock by themselves. */
const val KEY_SERVICE_URL = ""

/** The 12-digit reference in a UPI app's reply ("Status=SUCCESS&ApprovalRefNo=…"), if the payment went through. */
fun upiRef(response: String): String? {
    val fields = response.split('&').associate { it.substringBefore('=').trim().lowercase() to it.substringAfter('=', "").trim() }
    if (!fields["status"].equals("success", ignoreCase = true)) return null
    return listOf("approvalrefno", "txnref", "txnid").firstNotNullOfOrNull { utrOf(fields[it].orEmpty()) }
}
