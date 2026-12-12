// Installing from the web. Pure JVM: HTTP is injected so tests need no network.
package com.skillshelf.app

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

class FetchError(message: String) : Exception(message)

class Reply(val code: Int, val body: ByteArray, val rateLimited: Boolean = false)

fun interface Http {
    /** [limit] is the most bytes wanted; one extra is read so oversize can be detected. */
    fun get(url: String, accept: String, limit: Int): Reply
}

val realHttp = Http { url, accept, limit ->
    val c = URL(url).openConnection() as HttpURLConnection
    try {
        c.connectTimeout = 10_000
        c.readTimeout = 15_000
        c.setRequestProperty("Accept", accept)
        c.setRequestProperty("User-Agent", "SkillShelf")
        val code = c.responseCode
        val body = if (code == 200) c.inputStream.use { readUpTo(it, limit + 1) } else ByteArray(0)
        Reply(code, body, code == 429 || (code == 403 && c.getHeaderField("x-ratelimit-remaining") == "0"))
    } finally {
        c.disconnect()
    }
}

fun readUpTo(input: java.io.InputStream, max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(16 * 1024)
    while (out.size() < max) {
        val n = input.read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

data class Target(val owner: String, val repo: String, val ref: String?, val paths: List<String>, val folder: String? = null)

private val MARKDOWN = Regex("(?i).+\\.(md|markdown)")
private val SHA = Regex("[0-9a-f]{40}")
private val NAME = Regex("[A-Za-z0-9_.-]+")
private const val TREE_LIMIT = 6 * 1024 * 1024
const val MAX_BATCH = 100

/** Turns whatever was pasted or shared into a URL: "owner/repo", git@ remotes, or a link inside other text. */
fun normalizeUrl(input: String): String {
    val t = input.trim()
    Regex("git@github\\.com:(\\S+)").find(t)?.let { return "https://github.com/${it.groupValues[1].removeSuffix(".git")}" }
    var url = Regex("https?://\\S+").find(t)?.value
        ?: Regex("(?:www\\.)?(?:github\\.com|raw\\.githubusercontent\\.com)/\\S+").find(t)?.value?.let { "https://$it" }
        ?: if (t.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+"))) "https://github.com/$t" else t
    url = url.substringBefore('#').substringBefore('?').trimEnd('.', ',', ';', ':', ')', ']', '>', '"', '\'', '/')
    return url.replaceFirst("http://", "https://")
}

fun parseGitHubUrl(input: String): Target {
    val bad = FetchError("Enter a GitHub link, e.g. github.com/owner/repo")
    val uri = try { URI(normalizeUrl(input)) } catch (_: Exception) { throw bad }
    if (uri.scheme != "https") throw bad
    var parts = (uri.rawPath ?: "").split('/').filter { it.isNotEmpty() }
    if (parts.size < 2 || parts.any { it == ".." || it == "." }) throw bad
    val owner = parts[0]
    val repo = parts[1].removeSuffix(".git")
    if (!owner.matches(NAME) || !repo.matches(NAME)) throw bad
    parts = parts.drop(2)

    // shortcut: a branch name containing "/" is read as branch + folders; use a commit link if that matters.
    fun splitRef(p: List<String>) =
        if (p.size > 2 && p[0] == "refs" && p[1] in listOf("heads", "tags")) p[2] to p.drop(3) else p.first() to p.drop(1)

    fun file(p: List<String>): Target {
        if (p.size < 2) throw bad
        val (ref, path) = splitRef(p)
        if (path.isEmpty()) throw bad
        if (!path.last().matches(MARKDOWN)) throw FetchError("That link is not a markdown (.md) file.")
        return Target(owner, repo, ref, listOf(path.joinToString("/")))
    }

    return when (uri.host?.lowercase()) {
        "raw.githubusercontent.com" -> file(parts)
        "github.com", "www.github.com" -> when {
            parts.isEmpty() -> Target(
                owner, repo, null,
                listOf("SKILL.md", "skill.md", "skills/SKILL.md", "skills/$repo/SKILL.md", ".claude/skills/$repo/SKILL.md", "$repo/SKILL.md"),
                folder = "",
            )
            parts[0] == "blob" || parts[0] == "raw" -> file(parts.drop(1))
            parts[0] == "tree" && parts.size > 1 -> {
                val (ref, dir) = splitRef(parts.drop(1))
                val prefix = dir.joinToString("") { "$it/" }
                Target(owner, repo, ref, listOf("${prefix}SKILL.md", "${prefix}skill.md"), folder = prefix)
            }
            else -> throw bad
        }
        else -> throw FetchError("Only GitHub links, or direct https links to a .md file, are supported.")
    }
}

private const val RATE_LIMIT = "GitHub rate limit reached. Wait a few minutes (up to an hour) and try again."
private const val OFFLINE = "Could not reach the server. Check your connection."

fun decodeMarkdown(bytes: ByteArray): String {
    if (bytes.size > MAX_SKILL_BYTES) throw FetchError("File is too large (limit ${MAX_SKILL_BYTES / 1024} KB).")
    val notText = FetchError("That file is not markdown text.")
    val text = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
    } catch (_: CharacterCodingException) {
        throw notText
    }
    val start = text.trimStart().take(20).lowercase()
    if ('\u0000' in text || start.startsWith("<!doctype") || start.startsWith("<html")) throw notText
    if (text.isBlank()) throw FetchError("The file is empty.")
    return text
}

data class SkillFile(val path: String, val rawUrl: String, val sourceUrl: String, val fallbackName: String)

/** What a link points at. With [firstOnly], [files] are guesses to try in order rather than separate skills. */
data class Listing(
    val files: List<SkillFile>,
    val firstOnly: Boolean = false,
    val author: String = "",
    val version: String = "unpinned",
    val license: String = "",
)

fun listSkills(input: String, http: Http = realHttp): Listing {
    val url = normalizeUrl(input)
    val host = runCatching { URI(url).host?.lowercase() }.getOrNull()
    // Any other https host: a direct link to a markdown file.
    if (url.startsWith("https://") && host != null && host !in listOf("github.com", "www.github.com", "raw.githubusercontent.com") &&
        url.substringAfterLast('/').matches(MARKDOWN)
    ) {
        val name = url.substringAfterLast('/').substringBeforeLast('.')
        return Listing(listOf(SkillFile(name, url, url, name)))
    }
    val t = parseGitHubUrl(input)
    val api = "https://api.github.com/repos/${t.owner}/${t.repo}"
    try {
        // Resolve the commit first, so everything downloaded comes from exactly that commit.
        var sha = t.ref?.takeIf { it.matches(SHA) }
        if (sha == null) {
            val r = http.get("$api/commits/${t.ref ?: "HEAD"}", "application/vnd.github.sha", 100)
            when (r.code) {
                200 -> sha = String(r.body).trim().takeIf { it.matches(SHA) }
                404, 422 -> throw FetchError("Repository or branch not found (private repositories are not supported).")
                // Rate limited or API trouble: carry on unpinned, the preview says so.
            }
        }
        val at = sha ?: t.ref ?: "HEAD"
        fun file(path: String) = SkillFile(
            path,
            "https://raw.githubusercontent.com/${t.owner}/${t.repo}/$at/$path",
            "https://github.com/${t.owner}/${t.repo}/blob/${t.ref ?: "HEAD"}/$path",
            path.substringBeforeLast('/', "").substringAfterLast('/').ifEmpty { t.repo },
        )
        var found = emptyList<String>()
        if (t.folder != null && sha != null) {
            val r = http.get("$api/git/trees/$sha?recursive=1", "application/vnd.github+json", TREE_LIMIT)
            if (r.code == 200 && r.body.size <= TREE_LIMIT) {
                val tree = JSONObject(String(r.body)).optJSONArray("tree")
                found = (0 until (tree?.length() ?: 0)).map { tree!!.getJSONObject(it) }
                    .filter { it.optString("type") == "blob" }.map { it.optString("path") }
                    .filter { it.startsWith(t.folder) && it.substringAfterLast('/').equals("SKILL.md", true) }
                    .filter { p -> p.split('/').none { it == ".." || it == "." } }
                    .sortedWith(compareBy({ it.count { c -> c == '/' } }, { it }))
                    .take(MAX_BATCH)
                    // Spaces and other URL-unsafe characters in folder names.
                    .map { p -> URI(null, null, "/$p", null).rawPath.drop(1) }
            }
        }
        val license = try {
            val info = http.get(api, "application/vnd.github+json", 100_000)
            if (info.code == 200) JSONObject(String(info.body)).optJSONObject("license")?.optString("spdx_id").orEmpty() else ""
        } catch (_: Exception) {
            "" // optional metadata
        }
        return Listing(
            (found.ifEmpty { t.paths }).map(::file),
            firstOnly = found.isEmpty(),
            author = t.owner,
            version = sha ?: "unpinned (${t.ref ?: "HEAD"})",
            license = license.takeIf { it != "NOASSERTION" }.orEmpty(),
        )
    } catch (_: IOException) {
        throw FetchError(OFFLINE)
    }
}

/** Downloads one file; null if it does not exist. */
private fun download(listing: Listing, f: SkillFile, http: Http): Skill? {
    try {
        val r = http.get(f.rawUrl, "text/plain", MAX_SKILL_BYTES)
        if (r.code == 404) return null
        if (r.rateLimited || r.code == 403) throw FetchError(RATE_LIMIT)
        if (r.code != 200) throw FetchError("The server returned an error (HTTP ${r.code}).")
        return parseSkill(decodeMarkdown(r.body), f.fallbackName, f.sourceUrl, listing.version, listing.author, listing.license)
    } catch (_: IOException) {
        throw FetchError(OFFLINE)
    }
}

/** Downloads [files] from a listing; they are unsaved, the caller shows them for confirmation. */
fun downloadSkills(listing: Listing, files: List<SkillFile>, http: Http = realHttp, progress: (Int) -> Unit = {}): List<Skill> {
    if (listing.firstOnly) {
        for (f in files) return listOf(download(listing, f, http) ?: continue)
        throw FetchError(
            if (files.size > 1) "No SKILL.md found. Link to the folder or file that contains it." else "File not found. Check the link.",
        )
    }
    return files.mapIndexed { i, f ->
        progress(i)
        download(listing, f, http) ?: throw FetchError("${f.path} was not found.")
    }
}

/** The first skill a link points at. Used for update checks and single installs. */
fun fetchSkill(input: String, http: Http = realHttp): Skill {
    val l = listSkills(input, http)
    return downloadSkills(l, if (l.firstOnly) l.files else l.files.take(1), http).first()
}
