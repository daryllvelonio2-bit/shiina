package com.example.shiina.skills

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import com.example.shiina.chat.AndroidPersonalSkills
import com.example.shiina.core.assembly.knownToolNames
import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.knowledge.PERSONAL_KIND
import com.example.shiina.core.learn.skills.ImportCandidate
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.SkillDeps
import com.example.shiina.core.learn.skills.SkillDiscovery
import com.example.shiina.core.learn.skills.SkillFetch
import com.example.shiina.core.learn.skills.SkillImport
import com.example.shiina.core.learn.skills.SkillImporter
import com.example.shiina.core.learn.skills.SkillOrigin
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.learn.skills.SkillTree
import com.example.shiina.core.tool.Verb
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * P147 import flow behind `skills/SkillImportScreen.kt`: every source ->
 * file tree ([SkillFetch]) -> find skills ([SkillDiscovery]) -> add on
 * trial ([SkillImporter]). Also per-skill upstream update check/apply and
 * standard-directory zip export (P145).
 *
 * Shiina's `skills/SkillImportFlow.kt` (Apache-2.0,
 * `daryllvelonio2-bit/shiina`): the flow logic is Shiina's; the store is Shiina's real
 * [AndroidPersonalSkills] (filesDir/skills) and the HTTP client is a plain
 * one — no proxy settings are applied here yet.
 */
class SkillImportFlow(
    private val store: PersonalSkills,
    private val builtinNames: Set<String>,
    private val toolNames: Set<String>,
    private val scriptTool: String?,
    private val runnableScripts: Set<String>,
    private val fetch: SkillFetch,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    data class Loaded(val origin: SkillOrigin, val candidates: List<ImportCandidate>)

    /** Upstream comparison for one imported skill: [changed] = SKILL.md lines, [files] = added/removed/changed attachments. */
    data class Update(val candidate: ImportCandidate, val origin: SkillOrigin, val changed: List<String>, val files: List<String>)

    /** Input box text: a single link (or owner/repo) downloads; anything else is pasted skill text. */
    fun load(input: String, kind: String? = null): Loaded {
        val s = input.trim()
        val link = s.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList().singleOrNull()
            ?.takeIf { SkillFetch.github(it) != null || it.startsWith("https://") || it.startsWith("http://") }
        val fetched = if (link != null) fetch.fetch(link, clock(), kind) else fetch.fromText(s, clock())
        return Loaded(fetched.origin, SkillDiscovery.discover(fetched.tree, fetched.focus))
    }

    fun loadBytes(name: String, bytes: ByteArray, kind: String): Loaded {
        val fetched = fetch.fromBytes(name, bytes, clock(), kind)
        return Loaded(fetched.origin, SkillDiscovery.discover(fetched.tree, fetched.focus))
    }

    fun loadFolder(name: String, files: Map<String, ByteArray>): Loaded {
        val fetched = fetch.fromFolder(name, files, clock())
        return Loaded(fetched.origin, SkillDiscovery.discover(fetched.tree, fetched.focus))
    }

    /** Add on trial; returns the stored names (collisions renamed, same source+path counts as an update). */
    fun add(candidates: List<ImportCandidate>, origin: SkillOrigin): List<String> {
        val reserved = mutableSetOf<String>()
        return candidates.filter { it.blocked == null }.map { c ->
            val place = SkillImporter.place(c, origin, store, builtinNames, reserved)
            reserved += place.name
            val shiina = SkillImporter.isShiinaFormat(c, toolNames, scriptTool, runnableScripts)
            val (skill, files) = SkillImporter.build(c, origin, place.name, SkillStatus.trial, clock(), shiina)
            store.putImported(skill, files)
            place.name
        }
    }

    /** Needs ids (`py:…`/`npm:…`/`apk:…`) to install on first run, as shown to the user. */
    fun installs(c: ImportCandidate): List<String> =
        SkillDeps.manifest(c.markdown, c.files).flatMap { it.needs }.distinct()

    /** Only link-imported skills can be checked; null upstream fingerprint = unchanged. */
    fun checkUpdate(skill: PersonalSkill): Update? {
        val origin = skill.origin ?: throw IllegalArgumentException("not imported")
        val url = origin.url?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: throw IllegalArgumentException("no link")
        val source = if (origin.kind == SkillOrigin.KIND_GITHUB || SkillFetch.github(url) != null) {
            SkillFetch.github(url)!!.let { g -> "${g.owner}/${g.repo}" + (origin.ref?.let { "@$it" } ?: "") }
        } else url
        val fetched = fetch.fetch(source, clock(), origin.kind)
        val found = SkillDiscovery.discover(fetched.tree, fetched.focus)
        val path = origin.path
        val c = if (path == null) {
            found.singleOrNull()
        } else {
            found.firstOrNull { it.path == path } ?: path.takeIf(String::isNotEmpty)?.let {
                SkillDiscovery.discover(fetched.tree, it).firstOrNull { candidate -> candidate.path == path }
            }
        } ?: throw IOException("skill not found upstream")
        val mine = store.files(skill.name).associateWith { store.readFile(skill.name, it) ?: ByteArray(0) }
        val current = SkillTree.hash(mine + (ImportCandidate.SKILL_FILE to skill.markdown.toByteArray(Charsets.UTF_8)))
        if (c.treeHash == origin.treeHash && c.treeHash == current) return null
        val files = (c.files.keys + mine.keys).filter { k -> !(c.files[k]?.contentEquals(mine[k]) ?: false) }.sorted()
        return Update(c, fetched.origin.copy(kind = origin.kind), changedLines(skill.markdown, c.markdown), files)
    }

    /** Replace wholesale with the upstream copy (old version archived by putImported; status/outcomes kept). */
    fun applyUpdate(skill: PersonalSkill, u: Update) {
        val (next, files) = SkillImporter.build(
            u.candidate, u.origin, skill.name, skill.status, clock(),
            shiinaFormat = skill.origin?.standard == false,
        )
        store.putImported(next.copy(createdAt = skill.createdAt, outcomes = skill.outcomes), files)
    }

    /** Shareable zip: a directory named after the skill holding SKILL.md + attachments. */
    fun exportZip(skill: PersonalSkill): ByteArray {
        val md = if (skill.standardImport) skill.markdown else SkillImport.standardMarkdown(SkillImport.shareable(skill.markdown))
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            fun put(rel: String, bytes: ByteArray) {
                z.putNextEntry(ZipEntry("${skill.name}/$rel")); z.write(bytes); z.closeEntry()
            }
            put(ImportCandidate.SKILL_FILE, md.toByteArray(Charsets.UTF_8))
            for (rel in store.files(skill.name)) store.readFile(skill.name, rel)?.let { put(rel, it) }
        }
        return out.toByteArray()
    }

    companion object {
        fun changedLines(old: String, new: String): List<String> {
            val before = old.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            val after = new.lines().map { it.trimEnd() }.filter { it.isNotBlank() }
            return after.filter { it !in before }.map { "+ $it" } + before.filter { it !in after }.map { "- $it" }
        }

        /** Single picked file (name, bytes). */
        fun readUri(context: Context, uri: Uri): Pair<String, ByteArray> {
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "SKILL.md"
            val bytes = context.contentResolver.openInputStream(uri)?.use { input ->
                val buf = ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(chunk)
                    if (n < 0) break
                    buf.write(chunk, 0, n)
                    if (buf.size() > SkillFetch.MAX_DOWNLOAD) throw IOException("too large")
                }
                buf.toByteArray()
            } ?: throw IOException("cannot read")
            return name to bytes
        }

        /** Picked folder: relative path -> bytes (node_modules/.git skipped), wrapped in the folder name when needed. */
        fun readTree(context: Context, tree: Uri): Pair<String, Map<String, ByteArray>> {
            val resolver = context.contentResolver
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            val out = LinkedHashMap<String, ByteArray>()
            var total = 0L
            var rootName = "skill"
            fun walk(docId: String, prefix: String) {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
                resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0); val name = c.getString(1); val mime = c.getString(2)
                        if (name in setOf("node_modules", ".git", "__pycache__", ".venv")) continue
                        val rel = prefix + name
                        if (mime == DocumentsContract.Document.MIME_TYPE_DIR) walk(id, "$rel/")
                        else {
                            val bytes = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))?.use { it.readBytes() } ?: continue
                            total += bytes.size
                            if (total > SkillFetch.MAX_UNPACKED || out.size > SkillFetch.MAX_ENTRIES) throw IOException("too large")
                            out[rel] = bytes
                        }
                    }
                }
            }
            resolver.query(DocumentsContract.buildDocumentUriUsingTree(tree, rootId), arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) rootName = c.getString(0) }
            walk(rootId, "")
            return rootName to (if (out.keys.any { it.equals(ImportCandidate.SKILL_FILE, true) }) out.mapKeys { "$rootName/${it.key}" } else out)
        }

        /** Shared-in file that looks like a skill: SKILL.md, `.skill`, or a zip holding SKILL.md. */
        fun looksLikeSkill(name: String, bytes: ByteArray): Boolean {
            val lower = name.lowercase()
            if (lower == "skill.md" || lower.endsWith(".skill")) return true
            if (!lower.endsWith(".zip")) return false
            return runCatching { SkillFetch.unpack(bytes)?.keys?.any { it.substringAfterLast('/').equals(ImportCandidate.SKILL_FILE, true) } }.getOrNull() == true
        }
    }
}

/**
 * Builds the flow over the real on-device stores: [AndroidPersonalSkills]
 * plus the bundled catalog's builtin names and runnable scripts, and the
 * known tool index used to validate Shiina-format bodies. Callers keep one
 * instance per composition (`remember`); construction reads the bundled
 * catalog index, so call it off the main thread.
 */
fun skillImportFlow(context: Context, store: PersonalSkills): SkillImportFlow {
    val bundled = runCatching { GuideCatalog.loadBundled() }.getOrNull()
    val builtinNames = bundled?.items?.filter { it.kind != PERSONAL_KIND }?.map { it.name }?.toSet().orEmpty()
    val runnable = bundled?.runnableScripts().orEmpty()
    val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()
    return SkillImportFlow(
        store = store,
        builtinNames = builtinNames,
        toolNames = knownToolNames(),
        scriptTool = knownTools().nameOf(Verb.RunBundledScript),
        runnableScripts = runnable,
        fetch = SkillFetch(http),
    )
}

/** The real personal-skills store for [context] (same files the chat tools write). */
fun personalSkillsStore(context: Context): PersonalSkills = AndroidPersonalSkills(context)
