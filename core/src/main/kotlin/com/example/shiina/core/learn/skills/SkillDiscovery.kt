package com.example.shiina.core.learn.skills

import com.example.shiina.core.learn.memory.SensitiveFilter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.security.MessageDigest

/** A file tree: relative path (`/`-separated, not starting with `/`) -> content. */
object SkillTree {
    /** The cap per skill, as in `npx skills`. */
    const val MAX_BYTES = 10L shl 20
    const val MAX_FILES = 1000

    /** The fingerprint of a whole directory tree: sorted by path, each path, length and content feed into SHA-256 in turn. */
    fun hash(files: Map<String, ByteArray>): String {
        val md = MessageDigest.getInstance("SHA-256")
        for ((rel, bytes) in files.toSortedMap()) {
            md.update(rel.toByteArray(Charsets.UTF_8)); md.update(0)
            md.update(bytes.size.toString().toByteArray()); md.update(0)
            md.update(bytes)
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Path safety: relative, no `..`, no empty segments, not a hidden version-control directory. */
    fun safe(rel: String): Boolean =
        rel.isNotEmpty() && !rel.startsWith("/") && '\\' !in rel && '\u0000' !in rel &&
            rel.split('/').none { it.isEmpty() || it == "." || it == ".." } && !rel.startsWith(".git/")
}

/** A skill found at import time, used for preview and joining. [files] are the files in the skill directory other than SKILL.md (relative to the skill directory). */
data class ImportCandidate(
    /** The normalised name (also the storage directory name). */
    val name: String,
    /** The name as the original wrote it (before normalisation). */
    val originalName: String?,
    /** The skill's position in the source tree: a directory, or a single-file skill's file path; empty string for the root. */
    val path: String,
    /** The main file's original content, stored as SKILL.md. */
    val markdown: String,
    val files: Map<String, ByteArray>,
    val meta: SkillMeta,
    /** Fix codes: what the rules filled in or changed at import time (fixes that leave the original untouched are recorded too). */
    val fixes: List<String>,
    /** Hint codes: not blocking, shown to the user only (sensitive content, a very long body, needs MCP, ...). */
    val warnings: List<String>,
    /** The standard form (a directory with SKILL.md); false means adapted from a command, rule, README or similar. */
    val standard: Boolean,
    /** Too large, or no body: cannot be joined. */
    val blocked: String? = null,
    /** The display name, manual-only flag and MCP dependencies written in Codex `agents/openai.yaml`. */
    val codexDisplay: String? = null,
    val codexManualOnly: Boolean = false,
    val codexMcp: List<String> = emptyList(),
) {
    val display: String get() = meta.display ?: codexDisplay ?: originalName?.takeIf { it != name } ?: name
    val manualOnly: Boolean get() = meta.manualOnly || codexManualOnly
    val mcp: List<String> get() = (meta.mcp + codexMcp).distinct()
    val totalBytes: Long get() = markdown.toByteArray().size.toLong() + files.values.sumOf { it.size.toLong() }
    /** The fingerprint of the whole skill (SKILL.md + attachments). */
    val treeHash: String get() = SkillTree.hash(files + (SKILL_FILE to markdown.toByteArray(Charsets.UTF_8)))

    companion object { const val SKILL_FILE = "SKILL.md" }
}

/**
 * Find skills in a file tree, following the `npx skills` rules (consistent with the ecosystem):
 * 1. skill directories declared by `.claude-plugin/marketplace.json` / `plugin.json`;
 * 2. a root SKILL.md;
 * 3. convention directories (`skills/`, `.claude/skills/`, `.agents/skills/`, ...) up to 3 levels deep, shallower ones shadowing deeper ones;
 * 4. recursively find SKILL.md anywhere in the tree (case-insensitive, skipping node_modules, .git and test samples);
 * 5. failing that: adapt non-standard forms one by one (Claude commands and subagents, Cursor `.mdc` rules, flat md files with headers, repositories with only a README).
 * Each skill gets its name and description filled in by [build]; fix codes are recorded in [ImportCandidate.fixes].
 */
object SkillDiscovery {
    private val CONVENTIONAL = listOf(
        "skills", "skills/.curated", "skills/.experimental", "skills/.system", ".claude/skills", ".agents/skills", ".codex/skills",
        ".github/skills", ".cursor/skills", ".opencode/skills", ".gemini/skills", ".windsurf/skills", ".roo/skills", ".cline/skills",
        ".goose/skills", ".kiro/skills", ".trae/skills", ".qwen/skills", ".continue/skills", ".augment/skills", ".amp/skills",
        "agent-skills", "claude-skills", "plugins", "src/skills", "public/skills", "examples/skills", "document-skills",
    )
    private val SKIP_DIRS = setOf("node_modules", ".git", "__pycache__", ".venv", "venv", "dist", "build", "target", "test-fixtures", "fixtures", "__tests__")
    private val NOT_SKILL_MD = setOf("readme.md", "license.md", "changelog.md", "contributing.md", "code_of_conduct.md", "security.md", "claude.md", "agents.md", "gemini.md")
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /**
     * [focus] is the subpath the source pointed at (GitHub `/tree/<ref>/<path>`, `/blob/.../SKILL.md`); search only under it;
     * pointing at a file means just that one skill.
     */
    fun discover(tree: Map<String, ByteArray>, focus: String = ""): List<ImportCandidate> {
        val all = tree.filterKeys(SkillTree::safe)
        val f = focus.trim('/')
        if (f.isNotEmpty() && f in all) {
            val dir = f.substringBeforeLast('/', "")
            return if (f.substringAfterLast('/').equals(ImportCandidate.SKILL_FILE, true)) listOf(build(all, dir, f, standard = true, taken = emptySet()))
            else listOf(build(all, f, f, standard = false, taken = emptySet()))
        }
        val scoped = if (f.isEmpty()) all else all.filterKeys { it.startsWith("$f/") }.mapKeys { it.key.removePrefix("$f/") }
        val dirs = declared(scoped) ?: rootSkill(scoped) ?: conventional(scoped) ?: recursive(scoped)
        val candidates = if (dirs.isNotEmpty()) {
            dirs.map { d -> d to skillFileIn(scoped, d)!! }.let { found ->
                val taken = found.map { it.first }.toSet()
                found.map { (d, file) -> build(scoped, d, file, standard = true, taken = taken, rootName = f.substringAfterLast('/')) }
            }
        } else nonStandard(scoped)
        val prefix = if (f.isEmpty()) "" else "$f/"
        return unique(candidates.map { it.copy(path = (prefix + it.path).trimEnd('/')) })
    }

    /** Duplicate names within one import get numbered suffixes. */
    private fun unique(list: List<ImportCandidate>): List<ImportCandidate> {
        val seen = HashMap<String, Int>()
        return list.map { c ->
            val n = seen.merge(c.name, 1, Int::plus)!!
            if (n == 1) c else c.copy(name = "${c.name.take(60)}-$n", fixes = c.fixes + "name_deduplicated")
        }
    }

    private fun skillFileIn(tree: Map<String, ByteArray>, dir: String): String? {
        val p = if (dir.isEmpty()) "" else "$dir/"
        return tree.keys.firstOrNull { it.startsWith(p) && it.removePrefix(p).equals(ImportCandidate.SKILL_FILE, true) }
    }

    private fun hasSkill(tree: Map<String, ByteArray>, dir: String) = skillFileIn(tree, dir) != null

    private fun declared(tree: Map<String, ByteArray>): List<String>? {
        val dirs = linkedSetOf<String>()
        // Drop empty and `.` segments: `./` and `.` are the root, `./plugins/x/` is `plugins/x`
        fun norm(p: String) = p.split('/').filter { it.isNotEmpty() && it != "." }.joinToString("/")
        fun addSkillsOf(root: String, skills: kotlinx.serialization.json.JsonElement?) {
            val base = norm(root)
            val listed = when (skills) {
                is JsonPrimitive -> listOfNotNull(skills.contentOrNull)
                is JsonArray -> skills.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                else -> emptyList()
            }
            val roots = listed.ifEmpty { listOf("skills") }.map { s -> listOf(base, norm(s)).filter { it.isNotEmpty() }.joinToString("/") }
            for (r in roots) {
                if (hasSkill(tree, r)) dirs += r else dirs += within(tree, r, 2)
            }
        }
        tree[".claude-plugin/marketplace.json"]?.let { bytes ->
            val doc = runCatching { json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()
            (doc?.get("plugins") as? JsonArray)?.forEach { p ->
                val o = p as? JsonObject ?: return@forEach
                val src = when (val s = o["source"]) {
                    is JsonPrimitive -> s.contentOrNull
                    is JsonObject -> (s["path"] as? JsonPrimitive)?.contentOrNull
                    else -> null
                } ?: ""
                if (src.startsWith("http") || src.contains("github.com")) return@forEach
                addSkillsOf(src, o["skills"])
            }
        }
        tree[".claude-plugin/plugin.json"]?.let { bytes ->
            val doc = runCatching { json.parseToJsonElement(bytes.decodeToString()) as? JsonObject }.getOrNull()
            addSkillsOf("", doc?.get("skills"))
        }
        return dirs.filter { hasSkill(tree, it) }.takeIf { it.isNotEmpty() }
    }

    private fun rootSkill(tree: Map<String, ByteArray>): List<String>? = if (hasSkill(tree, "")) listOf("") else null

    private fun conventional(tree: Map<String, ByteArray>): List<String>? =
        CONVENTIONAL.flatMap { within(tree, it, 3) }.distinct().let(::shadow).takeIf { it.isNotEmpty() }

    private fun recursive(tree: Map<String, ByteArray>): List<String> =
        tree.keys.filter { it.substringAfterLast('/').equals(ImportCandidate.SKILL_FILE, true) }
            .map { it.substringBeforeLast('/', "") }
            .filter { d -> d.split('/').none { it in SKIP_DIRS } }
            .let(::shadow)

    /** Directories under [root] within [depth] levels that contain SKILL.md. */
    private fun within(tree: Map<String, ByteArray>, root: String, depth: Int): List<String> {
        val p = if (root.isEmpty()) "" else "$root/"
        return tree.keys.filter { it.startsWith(p) && it.substringAfterLast('/').equals(ImportCandidate.SKILL_FILE, true) }
            .map { it.substringBeforeLast('/', "") }
            .filter { d -> d.removePrefix(p).split('/').size <= depth && d != root && d.split('/').none { it in SKIP_DIRS } }
            .let(::shadow)
    }

    /** Shallower shadows deeper: a SKILL.md nested inside a skill directory counts as its attachment. */
    private fun shadow(dirs: List<String>): List<String> = dirs.sortedBy { it.count { c -> c == '/' } }.fold(mutableListOf()) { acc, d ->
        if (acc.none { a -> a.isEmpty() || d.startsWith("$a/") }) acc += d
        acc
    }

    /** With no SKILL.md: md/mdc files carrying a header (with description or name) each count as one; when there are none, fall back to the README. */
    private fun nonStandard(tree: Map<String, ByteArray>): List<ImportCandidate> {
        val mds = tree.keys.filter { k ->
            val n = k.substringAfterLast('/').lowercase()
            (n.endsWith(".md") || n.endsWith(".mdc") || n.endsWith(".markdown")) && n !in NOT_SKILL_MD &&
                k.split('/').dropLast(1).none { it in SKIP_DIRS }
        }
        val withHeader = mds.filter { k ->
            val meta = SkillYaml.parse(tree[k]!!.decodeToString())
            meta.hadHeader && (meta.fields.containsKey("description") || meta.fields.containsKey("name"))
        }
        val picked = withHeader.ifEmpty {
            val readme = tree.keys.filter { it.substringAfterLast('/').equals("README.md", true) }.minByOrNull { it.count { c -> c == '/' } }
            listOfNotNull(readme ?: mds.singleOrNull())
        }
        return picked.map { file -> build(tree, file, file, standard = false, taken = emptySet()) }
    }

    /**
     * One skill: [dir] is the skill directory (for a single-file skill, the file path itself, with no attachments), [file] is the main file.
     * [taken] are the other skill directories found in the same pass: ones nested inside this directory do not count as this skill's attachments.
     * [rootName] is the directory name when [dir] is empty (the directory the source pointed at; the whole source root has no name, so it is the empty string).
     */
    private fun build(tree: Map<String, ByteArray>, dir: String, file: String, standard: Boolean, taken: Set<String>, rootName: String = ""): ImportCandidate {
        val fixes = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        val single = dir == file
        val text = tree[file]!!.decodeToString().removePrefix("﻿")
        if (text.contains('\r')) fixes += "line_endings"
        val markdown = text.replace("\r\n", "\n").replace('\r', '\n')
        val meta = SkillMeta.of(markdown)
        val p = if (dir.isEmpty()) "" else "$dir/"
        val others = taken.filter { it != dir && (dir.isEmpty() || it.startsWith(p)) }
        val files = if (single) emptyMap() else tree.filterKeys { k ->
            k.startsWith(p) && k != file && others.none { o -> k.startsWith("$o/") }
        }.mapKeys { it.key.removePrefix(p) }
        if (!single && file.substringAfterLast('/') != ImportCandidate.SKILL_FILE) fixes += "skill_file_renamed"
        // Name: the original name -> directory name (file name for single-file skills) -> skill-<short fingerprint>
        val base = (if (single) file.substringAfterLast('/').substringBeforeLast('.') else dir.ifEmpty { rootName }.substringAfterLast('/'))
        val original = meta.name
        val fromName = original?.let(::normalizeName)?.takeIf { it.isNotEmpty() }
        val name = fromName ?: normalizeName(base).takeIf { it.isNotEmpty() && !it.equals("readme", true) }
            ?: "skill-" + SkillTree.hash(mapOf("" to markdown.toByteArray())).take(8)
        when {
            original == null -> fixes += "name_from_path"
            fromName == null -> fixes += "name_from_path"
            fromName != original -> fixes += "name_normalized"
        }
        if (!meta.hadHeader) fixes += "no_header"
        if (meta.lenient) fixes += "yaml_lenient"
        if (SkillYaml.text(meta.fields, "description") == null) fixes += if (SkillYaml.text(meta.fields, "summary", "desc") != null) "field_alias" else "description_from_body"
        if (SkillYaml.text(meta.fields, "title", "display_name", "displayName") != null) fixes += "field_alias"
        if (meta.whenToUse != null) fixes += "when_to_use_joined"
        val kind = sourceKind(file, single)
        kind?.let { fixes += it }
        if (meta.description.length > 1024) warnings += "description_long"
        if (meta.body.lines().size > 500) warnings += "body_long"
        if (SensitiveFilter.hit(markdown) != null) warnings += "sensitive"
        if (meta.mcp.isNotEmpty()) warnings += "needs_mcp"
        // Codex: the display name, whether automatic invocation is allowed, and MCP dependencies from agents/openai.yaml
        val openai = files["agents/openai.yaml"]?.decodeToString()?.let { SkillYaml.parse("---\n$it\n---\n").fields }.orEmpty()
        val iface = SkillYaml.map(openai, "interface")
        val policy = SkillYaml.map(openai, "policy")
        val deps = (SkillYaml.map(openai, "dependencies")["tools"] as? List<*>).orEmpty().mapNotNull { t ->
            @Suppress("UNCHECKED_CAST") (t as? Map<String, Any?>)?.let { m -> if (SkillYaml.text(m, "type") == "mcp") SkillYaml.text(m, "value", "name") else null }
        }
        if (openai.isNotEmpty()) fixes += "codex_metadata"
        val bytes = markdown.toByteArray().size.toLong() + files.values.sumOf { it.size.toLong() }
        val blocked = when {
            meta.body.isBlank() && meta.description.isBlank() -> "empty"
            bytes > SkillTree.MAX_BYTES -> "too_large"
            files.size + 1 > SkillTree.MAX_FILES -> "too_many_files"
            else -> null
        }
        return ImportCandidate(
            name = name, originalName = original, path = if (single) file else dir, markdown = markdown, files = files, meta = meta,
            fixes = fixes.distinct(), warnings = warnings.distinct(), standard = standard, blocked = blocked,
            codexDisplay = SkillYaml.text(iface, "display_name"),
            codexManualOnly = SkillYaml.flag(policy, "allow_implicit_invocation") == false,
            codexMcp = deps,
        )
    }

    /** The kind of non-standard source (fix code). */
    private fun sourceKind(file: String, single: Boolean): String? {
        if (!single) return null
        val lower = file.lowercase()
        return when {
            lower.endsWith(".mdc") -> "cursor_rule"
            "/commands/" in "/$lower" -> "claude_command"
            "/agents/" in "/$lower" -> "claude_agent"
            lower.substringAfterLast('/') == "readme.md" -> "readme_main"
            lower.substringAfterLast('/') == "skill.md" -> null
            else -> "single_markdown"
        }
    }

    /** Lowercase letters, digits and hyphens; a name with no ASCII letters or digits (e.g. a Chinese name) yields the empty string, and the caller falls back to the directory name. */
    fun normalizeName(raw: String): String =
        raw.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(64).trim('-')
}

/**
 * IMP-100: plain-language copy for the import warnings/fixes/blocked codes
 * [SkillDiscovery] records on an [ImportCandidate], plus the sensitive
 * check the import screen surfaces. Pure/JVM: the UI maps these results
 * onto `stringResource`/`stringResource`-formatted copy; the raw codes
 * stay in `:core` ([warnings]/[fixes]/[blocked] values above).
 */
object ImportCandidateNotes {

    /** The warning code carried for leaked secrets/passwords (see [com.example.shiina.core.learn.memory.SensitiveFilter]). */
    const val WARNING_SENSITIVE = "sensitive"

    /** Whether [warnings] contains the sensitive-content code. */
    fun isSensitive(warnings: List<String>): Boolean = WARNING_SENSITIVE in warnings

    /** Whether any candidate in [candidates] carries the sensitive-content code. */
    fun hasSensitive(candidates: List<ImportCandidate>): Boolean =
        candidates.any { isSensitive(it.warnings) }

    /** Short badge shown on the candidate row, e.g. `Sensitive`. Unknown codes fall back to a readable form of the code itself. */
    fun warningLabel(code: String): String = when (code) {
        "sensitive" -> "Sensitive content"
        "description_long" -> "Long description"
        "body_long" -> "Long body"
        "needs_mcp" -> "Needs MCP"
        else -> code.replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
    }

    /** One-line explanation shown under the badge. Unknown codes fall back to the readable code, so a future core code still reads plainly. */
    fun warningDetail(code: String): String = when (code) {
        "sensitive" -> "This skill contains what looks like a secret — an API key, password or similar. Check it before adding; adding saves it as-is."
        "description_long" -> "The description is very long and may be trimmed when shown."
        "body_long" -> "The skill body is very long (over 500 lines)."
        "needs_mcp" -> "This skill needs an MCP server configured before it can fully run."
        else -> code.replace('_', ' ')
    }

    /** One-line fix note for the codes [SkillDiscovery] records in [ImportCandidate.fixes]. Unknown codes fall back to the readable code. */
    fun fixLabel(code: String): String = when (code) {
        "line_endings" -> "Line endings were normalised to Unix style."
        "skill_file_renamed" -> "The main file was renamed to SKILL.md."
        "name_from_path" -> "The name was taken from the folder or file name."
        "name_normalized" -> "The name was normalised (lowercase, hyphens only)."
        "name_deduplicated" -> "The name clashed with another skill in this import and was numbered."
        "no_header" -> "No header was found; one was added from the text."
        "yaml_lenient" -> "The header had minor format quirks that were read leniently."
        "field_alias" -> "A field alias (e.g. summary/title) was mapped to the standard field name."
        "description_from_body" -> "No description was found; one was taken from the first paragraph."
        "when_to_use_joined" -> "The when-to-use text was joined into a single line."
        "codex_metadata" -> "Extra display/MCP metadata from agents/openai.yaml was applied."
        "cursor_rule" -> "Adapted from a Cursor rule file."
        "claude_command" -> "Adapted from a Claude command file."
        "claude_agent" -> "Adapted from a Claude agent file."
        "readme_main" -> "Adapted from the repository README."
        "single_markdown" -> "Adapted from a single markdown file."
        else -> code.replace('_', ' ')
    }

    /**
     * Plain-English reason a candidate cannot be imported ([ImportCandidate.blocked]),
     * including the numeric limit for `too_many_files`/`too_large` so the user knows
     * what to trim. Unknown codes fall back to the readable code.
     */
    fun blockedCopy(code: String, maxFiles: Int, maxBytes: Long): String = when (code) {
        "too_many_files" -> "This skill has too many files (limit $maxFiles, including SKILL.md). Remove some attachments and try again."
        "too_large" -> "This skill is too large (limit ${maxBytes / (1024L * 1024L)} MB). Remove large attachments and try again."
        "empty" -> "There is no usable skill text in it."
        else -> code.replace('_', ' ')
    }
}
