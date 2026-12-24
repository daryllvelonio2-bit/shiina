package com.example.shiina.core.learn.skills

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipInputStream

/**
 * Turn every kind of source into a file tree ([SkillTree]) for [SkillDiscovery]:
 * GitHub (`owner/repo`, `owner/repo@tag`, `github.com/o/r`, `/tree/<ref>/<path>`, `/blob/<ref>/<path>`, raw links)
 * ask the API once for the commit, then download the whole repository as a zip from codeload in one go; any https link is recognised by content as zip (including Claude-exported `.skill`), tar.gz, or a single md;
 * a locally chosen file and pasted full text become a tree directly. Networking goes through the caller's [http] (carrying Shiina's network proxy settings).
 */
class SkillFetch(private val http: OkHttpClient) {
    data class Fetched(val tree: Map<String, ByteArray>, val focus: String, val origin: SkillOrigin)

    data class GitHubRef(val owner: String, val repo: String, val ref: String?, val path: String)

    /** [source] is a link or `owner/repo`; unrecognised throws [IllegalArgumentException], download failure throws [IOException]. */
    fun fetch(source: String, now: Long, kind: String? = null): Fetched {
        val s = source.trim()
        github(s)?.let { return fetchGitHub(it, now, kind) }
        require(s.startsWith("https://") || s.startsWith("http://")) { "unsupported source" }
        val name = s.substringBefore('?').substringBefore('#').trimEnd('/').substringAfterLast('/')
        // IMP-034: stream the body to a temp file instead of a ByteArray, then
        // unpack straight off disk. fromBytes() is kept for callers that
        // already hold bytes (SAF picker, share intents).
        val tmp = downloadToTemp(s, MAX_DOWNLOAD)
        try {
            val tree = unpackFile(tmp)
            val stored = tree ?: mapOf((name.takeIf { it.endsWith(".md", true) || it.endsWith(".mdc", true) } ?: ImportCandidate.SKILL_FILE) to tmp.readBytes())
            return Fetched(stored, "", SkillOrigin(kind = kind ?: SkillOrigin.KIND_URL, url = s, importedAt = now))
        } finally {
            tmp.delete()
        }
    }

    /** Local files, shared files, conversation attachments: recognised by content as zip or tar.gz, otherwise treated as one Markdown file. */
    fun fromBytes(name: String, bytes: ByteArray, now: Long, kind: String, url: String? = null): Fetched {
        val tree = unpack(bytes) ?: mapOf((name.takeIf { it.endsWith(".md", true) || it.endsWith(".mdc", true) } ?: ImportCandidate.SKILL_FILE) to bytes)
        return Fetched(tree, "", SkillOrigin(kind = kind, url = url ?: name, importedAt = now))
    }

    /** Pasted full text. */
    fun fromText(text: String, now: Long, kind: String = SkillOrigin.KIND_PASTE): Fetched =
        Fetched(mapOf(ImportCandidate.SKILL_FILE to text.toByteArray(Charsets.UTF_8)), "", SkillOrigin(kind = kind, importedAt = now))

    /** A local folder: relative path -> content. */
    fun fromFolder(name: String, files: Map<String, ByteArray>, now: Long): Fetched =
        Fetched(files.filterKeys(SkillTree::safe), "", SkillOrigin(kind = SkillOrigin.KIND_FOLDER, url = name, importedAt = now))

    /** The upstream commit right now (for update checks); null when not a GitHub source or unreachable. */
    fun latestCommit(origin: SkillOrigin): String? {
        val g = origin.url?.let(::github) ?: return null
        return runCatching { commitOf(g.owner, g.repo, origin.ref ?: defaultBranch(g.owner, g.repo)) }.getOrNull()
    }

    private fun fetchGitHub(g: GitHubRef, now: Long, kind: String?): Fetched {
        val ref = g.ref ?: runCatching { defaultBranch(g.owner, g.repo) }.getOrNull()
        val commit = runCatching { commitOf(g.owner, g.repo, ref ?: "HEAD") }.getOrNull()
        // IMP-034: a >50 MB repo zip must not sit in the heap (nor be copied
        // again by unpack). Stream to a temp file, unpack off disk, delete.
        val tmp = downloadToTemp("https://codeload.github.com/${g.owner}/${g.repo}/zip/${commit ?: ref ?: "HEAD"}", MAX_DOWNLOAD)
        try {
            val tree = unpackFile(tmp) ?: throw IOException("not a zip archive")
            val root = stripRoot(tree)
            // When raw/blob points at SKILL.md, take its directory (with attachments); when it points at another file, just that file
            val focus = g.path.trim('/').let { p -> if (p.substringAfterLast('/').equals(ImportCandidate.SKILL_FILE, true)) p.substringBeforeLast('/', "") else p }
            return Fetched(root, focus, SkillOrigin(
                kind = kind ?: SkillOrigin.KIND_GITHUB, url = "https://github.com/${g.owner}/${g.repo}", ref = ref, commit = commit, importedAt = now,
            ))
        } finally {
            tmp.delete()
        }
    }

    private fun defaultBranch(owner: String, repo: String): String {
        val doc = Json.parseToJsonElement(get("https://api.github.com/repos/$owner/$repo", "application/vnd.github+json", 256 * 1024).decodeToString()) as JsonObject
        return (doc["default_branch"] as? JsonPrimitive)?.contentOrNull ?: throw IOException("no default branch")
    }

    private fun commitOf(owner: String, repo: String, ref: String): String =
        get("https://api.github.com/repos/$owner/$repo/commits/$ref", "application/vnd.github.sha", 1024).decodeToString().trim()
            .takeIf { SHA.matches(it) } ?: throw IOException("no commit")

    // IMP-034: the ByteArray download path is retained for the small GitHub
    // API JSON calls in get() (256 KiB / 1 KiB caps); archive bodies go
    // through downloadToTemp() above.
    private fun download(url: String, limit: Long): ByteArray = get(url, null, limit)

    /**
     * IMP-034: stream the response body to a temp file in bounded chunks
     * (64 KiB) instead of [get]'s `readByteArray()`. The caller owns the file
     * and must delete it. Size cap is identical to [get] (via Content-Length
     * pre-check when known, plus a running byte count while streaming).
     */
    private fun downloadToTemp(url: String, limit: Long): File {
        val req = Request.Builder().url(url).header("User-Agent", "Shiina").build()
        return http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val body = r.body ?: throw IOException("empty response")
            body.contentLength().takeIf { it > limit }?.let { throw IOException("too large") }
            val tmp = Files.createTempFile("shiina-skillfetch-", ".bin").toFile()
            try {
                body.byteStream().use { input ->
                    FileOutputStream(tmp).use { out ->
                        val chunk = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            val n = input.read(chunk)
                            if (n < 0) break
                            total += n
                            if (total > limit) throw IOException("too large")
                            out.write(chunk, 0, n)
                        }
                    }
                }
                tmp
            } catch (e: Exception) {
                tmp.delete()
                throw e
            }
        }
    }

    private fun get(url: String, accept: String?, limit: Long): ByteArray {
        val req = Request.Builder().url(url).header("User-Agent", "Shiina").apply { accept?.let { header("Accept", it) } }.build()
        return http.newCall(req).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
            val src = r.body?.source() ?: throw IOException("empty response")
            if (src.request(limit + 1)) throw IOException("too large")
            src.readByteArray()
        }
    }

    companion object {
        const val MAX_DOWNLOAD = 64L shl 20
        /** The cap for the whole unpacked tree (a repository may hold hundreds of skills, each also bounded by [SkillTree.MAX_BYTES]). */
        const val MAX_UNPACKED = 200L shl 20
        /** IMP-034: per-entry cap while unpacking. SkillTree.MAX_BYTES is the per-skill storage cap enforced at discovery; entries larger than this can never become a stored skill, so they are skipped (not read into RAM) instead of being buffered and discarded later. */
        const val MAX_ENTRY = 10L shl 20
        const val MAX_ENTRIES = 20_000
        private val SHA = Regex("[0-9a-f]{40}")
        private val OWNER_REPO = Regex("([A-Za-z0-9][A-Za-z0-9-]{0,38})/([A-Za-z0-9_.-]{1,100}?)(?:\\.git)?(?:@(\\S+))?")
        private val SKIP = setOf("node_modules", ".git", "__pycache__", ".venv", "venv")

        /**
         * Recognise GitHub sources; null when not one. Archive downloads (`/archive/<ref>.zip`, `/archive/refs/tags/<tag>.tar.gz`) are recognised by repository, carrying that ref;
         * release attachments with http(s):// (`/releases/download/<tag>/<file>`, `/releases/latest/download/<file>`) are null and downloaded as ordinary links.
         */
        fun github(source: String): GitHubRef? {
            val s = source.trim().removeSuffix("/")
            OWNER_REPO.matchEntire(s)?.let { m -> return GitHubRef(m.groupValues[1], m.groupValues[2], m.groupValues[3].ifEmpty { null }, "") }
            val u = s.removePrefix("https://").removePrefix("http://").removePrefix("www.")
            val parts = u.substringBefore('?').substringBefore('#').split('/')
            return when (parts.firstOrNull()) {
                "github.com" -> {
                    if (parts.size < 3) return null
                    val repo = parts[2].removeSuffix(".git")
                    val mode = parts.getOrNull(3)
                    val link = s.startsWith("https://") || s.startsWith("http://")
                    val sub = parts.drop(4)
                    if (mode == "tree" || mode == "blob") GitHubRef(parts[1], repo, parts.getOrNull(4), parts.drop(5).joinToString("/"))
                    else if (mode == "archive") GitHubRef(parts[1], repo, sub.drop(if (sub.firstOrNull() == "refs") 2 else 0).joinToString("/")
                        .removeSuffix(".zip").removeSuffix(".tar.gz").ifEmpty { null }, "")
                    else if (link && mode == "releases" && (sub.firstOrNull() == "download" || sub.take(2) == listOf("latest", "download"))) null
                    else GitHubRef(parts[1], repo, null, "")
                }
                "raw.githubusercontent.com" -> if (parts.size < 5) null
                    else GitHubRef(parts[1], parts[2], parts[3].takeIf { it != "refs" } ?: parts.getOrNull(5), parts.drop(if (parts[3] == "refs") 6 else 4).joinToString("/"))
                else -> null
            }
        }

        /** Unpack a zip or tar.gz into a tree; null when neither. Only ordinary files are taken, skipping node_modules and .git, and unsafe paths are dropped. */
        fun unpack(bytes: ByteArray): Map<String, ByteArray>? = when {
            bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte() -> unzip(ByteArrayInputStream(bytes))
            bytes.size > 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte() -> untar(GzipCompressorInputStream(ByteArrayInputStream(bytes)))
            else -> null
        }

        /**
         * IMP-034: disk-backed twin of [unpack] for network downloads. The
         * magic-byte sniff reads the first 4 bytes of [file]; the archive is
         * then streamed off disk (never fully materialized as a ByteArray).
         * Entry bodies still return as ByteArray values (the [Fetched] tree
         * contract), but the compressed archive itself never occupies the heap.
         * The caller owns [file] and must delete it.
         */
        fun unpackFile(file: File): Map<String, ByteArray>? {
            // IMP-034: sniff two bytes per format (zip "PK", gzip 1f 8b) in a
            // single bounded read — no temp ByteArray-sized header buffer.
            val head = ByteArray(2)
            val n = FileInputStream(file).use { var read = 0; while (read < 2) { val r = it.read(head, read, 2 - read); if (r < 0) break; read += r }; read }
            if (n < 2) return null
            return when {
                head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> unzip(FileInputStream(file))
                head[0] == 0x1f.toByte() && head[1] == 0x8b.toByte() -> untar(GzipCompressorInputStream(FileInputStream(file)))
                else -> null
            }
        }

        private fun unzip(input: InputStream): Map<String, ByteArray> {
            val out = LinkedHashMap<String, ByteArray>()
            var total = 0L
            ZipInputStream(input).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val name = e.name.replace('\\', '/').removePrefix("./")
                    if (!SkillTree.safe(name) || name.split('/').any { it in SKIP } || name.startsWith("__MACOSX/")) continue
                    // IMP-034: a declared size over the per-entry cap can never
                    // be stored (SkillTree.MAX_BYTES at discovery) — skip
                    // without buffering it. ZipInputStream.skip() still
                    // advances past the entry; an unknown size (-1) falls
                    // through to the bounded streaming read below.
                    if (e.size > MAX_ENTRY) { z.skip(Long.MAX_VALUE); continue }
                    val data = readLimited(z, minOf(MAX_ENTRY, MAX_UNPACKED - total))
                    if (data.size > minOf(MAX_ENTRY, MAX_UNPACKED - total)) { z.skip(Long.MAX_VALUE); continue }
                    total += data.size
                    out[name] = data
                    if (out.size > MAX_ENTRIES) throw IOException("too many files")
                }
            }
            return out
        }

        private fun untar(input: InputStream): Map<String, ByteArray> {
            val out = LinkedHashMap<String, ByteArray>()
            var total = 0L
            TarArchiveInputStream(input).use { t ->
                while (true) {
                    val e = t.nextEntry ?: break
                    if (!e.isFile) continue
                    val name = e.name.removePrefix("./")
                    if (!SkillTree.safe(name) || name.split('/').any { it in SKIP }) continue
                    // IMP-034: same per-entry stream-skip as unzip(): declared
                    // oversize entries are skipped, never buffered.
                    if (e.size > MAX_ENTRY) { t.skip(Long.MAX_VALUE); continue }
                    val data = readLimited(t, minOf(MAX_ENTRY, MAX_UNPACKED - total))
                    if (data.size > minOf(MAX_ENTRY, MAX_UNPACKED - total)) { t.skip(Long.MAX_VALUE); continue }
                    total += data.size
                    out[name] = data
                    if (out.size > MAX_ENTRIES) throw IOException("too many files")
                }
            }
            return out
        }

        private fun readLimited(input: InputStream, left: Long): ByteArray {
            // IMP-034: read at most left+1 bytes (one sentinel past the cap)
            // so the caller can tell an exactly-at-cap entry (kept) from an
            // over-cap one (skipped) without buffering the rest; the caller
            // then skips any remainder. A left below zero can never happen
            // (callers pass minOf(MAX_ENTRY, MAX_UNPACKED-total), total is
            // only advanced by kept entries) — coerced defensively anyway.
            val cap = left.coerceAtLeast(0L)
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var n = 0L
            while (n <= cap) {
                val r = input.read(chunk, 0, minOf(chunk.size.toLong(), cap + 1 - n).toInt())
                if (r < 0) break
                val before = n
                n += r
                // Write only up to the cap: a chunk straddling it contributes
                // a partial write, never a silently truncated "complete" entry.
                val writable = minOf(r.toLong(), (cap - before).coerceAtLeast(0L))
                if (writable > 0) buf.write(chunk, 0, writable.toInt())
            }
            // Over-cap sentinel: one extra byte so size == cap+1 signals
            // "skip this entry" to the caller (which discards the bytes).
            if (n > cap) buf.write(0)
            return buf.toByteArray()
        }

        /** Strip the outer `repo-<sha>/` wrapper layer of a GitHub zip. */
        fun stripRoot(tree: Map<String, ByteArray>): Map<String, ByteArray> {
            val first = tree.keys.firstOrNull()?.substringBefore('/', "") ?: return tree
            if (first.isEmpty() || tree.keys.any { !it.startsWith("$first/") }) return tree
            return tree.mapKeys { it.key.removePrefix("$first/") }
        }
    }
}
