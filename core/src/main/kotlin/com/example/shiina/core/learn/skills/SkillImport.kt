package com.example.shiina.core.learn.skills

import com.example.shiina.core.learn.knowledge.FrontMatter

/**
 * Turn someone else's shared SKILL.md into a draft awaiting acceptance (#165). No model involved, and it does not enter trial directly: the user must see and accept it under "awaiting confirmation" before it is used.
 * Provenance is written by code as imported ([PersonalSkill.SOURCE_IMPORTED]), the few self-learning lines are removed; format, size and sensitive content pass the same validation as self-learned drafts
 * ([SkillDrafter.validate]). A built-in skill's name cannot be used; when a same-named personal skill already exists it becomes its update draft, so the changed lines can be seen before acceptance.
 */
object SkillImport {
    sealed interface Result {
        /** The id and draft to use when placing it into awaiting-acceptance. */
        data class Ready(val id: String, val skill: PersonalSkill) : Result
        /** Not accepted: [problem] is a [SkillDrafter.validate] code, or `builtin_name`, `draft_pending`. */
        data class Rejected(val problem: String) : Result
    }

    /** The few lines that only make sense locally (provenance, learned-from run, update target); removed when sharing out, rewritten by code on import. */
    private val LOCAL_FIELDS = listOf("updates", "learned_from", "source")

    /** The full text to share out: [LOCAL_FIELDS] removed, everything else as-is. */
    fun shareable(markdown: String): String =
        LOCAL_FIELDS.fold(markdown.replace("\r\n", "\n")) { m, k -> PersonalSkills.withoutField(m, k) }

    /** Fields recognised in a standard SKILL.md header; Shiina's extra ones (display, aliases, ...) are moved into `metadata` on export. */
    private val STANDARD_FIELDS = setOf("name", "description", "license", "compatibility", "allowed-tools", "metadata")

    /** The full text exported for other families: Shiina's own header fields moved into `metadata`, body as-is. */
    fun standardMarkdown(markdown: String): String {
        val p = SkillYaml.parse(markdown)
        if (!p.hadHeader) return markdown
        val extra = p.fields.filterKeys { it !in STANDARD_FIELDS }
        if (extra.isEmpty()) return markdown
        val metadata = LinkedHashMap(SkillYaml.map(p.fields, "metadata")).apply { putAll(extra) }
        val fields = LinkedHashMap(p.fields.filterKeys { it in STANDARD_FIELDS }).apply { put("metadata", metadata) }
        return SkillYaml.render(fields, p.body)
    }

    fun prepare(
        raw: String, store: PersonalSkills, builtinNames: Set<String>,
        toolNames: Set<String>, scriptTool: String?, runnableScripts: Set<String> = emptySet(),
        id: String, now: Long,
    ): Result {
        if (raw.length > SkillDrafter.MAX_CHARS * 2) return Result.Rejected("too_long")
        val md = PersonalSkills.withField(shareable(SkillDrafter.stripFence(raw)), "source", PersonalSkill.SOURCE_IMPORTED)
        SkillDrafter.validate(md, toolNames, scriptTool, runnableScripts)?.let { return Result.Rejected(it) }
        val name = FrontMatter.parse(md).first["name"] as String
        if (name in builtinNames) return Result.Rejected("builtin_name")
        if (store.pending().any { it.name == name || it.replacesDraftOf == name }) return Result.Rejected("draft_pending")
        val existing = store.get(name)
        return Result.Ready(id, PersonalSkill(
            name = name, markdown = md, status = SkillStatus.pending,
            learnedFrom = null, replacesDraftOf = existing?.name,
            createdAt = now, outcomes = emptyList(),
            baseHash = existing?.let { PersonalSkills.fingerprint(it.markdown) },
            source = PersonalSkill.SOURCE_IMPORTED,
        ))
    }
}

/**
 * Turn an imported-found skill ([SkillDiscovery]) into a personal skill to store: another family's standard format stores the whole directory as-is (SKILL.md not changed by one character),
 * with source and import-time fixes written into [SkillOrigin]; one already in Shiina format (passes [SkillDrafter.validate], no attachments) is stored as a Shiina skill as before.
 */
object SkillImporter {
    /** The name to use when joining, and its relation to existing skills. */
    data class Placement(val name: String, val replaces: Boolean, val renamed: Boolean)

    /**
     * Name: `-imported` is added to clash with a built-in skill; clashing with an existing personal skill counts as an update when it is the same source and path (whole replacement, old version archived),
     * otherwise a numbered suffix is added. [reserved] are names already taken in the same batch.
     */
    fun place(c: ImportCandidate, origin: SkillOrigin, store: PersonalSkills, builtinNames: Set<String>, reserved: Set<String> = emptySet()): Placement {
        var base = c.name
        var renamed = false
        if (base in builtinNames) { base = "${base.take(55)}-imported"; renamed = true }
        val existing = store.get(base)
        if (existing != null && base !in reserved && existing.origin?.url != null &&
            existing.origin.url == origin.url && existing.origin.path == c.path) return Placement(base, replaces = true, renamed = renamed)
        if (existing == null && base !in reserved && store.pending().none { it.name == base }) return Placement(base, replaces = false, renamed = renamed)
        var i = 2
        while (true) {
            val n = "${base.take(60)}-$i"
            if (store.get(n) == null && n !in reserved && n !in builtinNames && store.pending().none { it.name == n }) return Placement(n, replaces = false, renamed = true)
            i++
        }
    }

    /** Already in Shiina format: no attachments, passes Shiina's own validation. */
    fun isShiinaFormat(c: ImportCandidate, toolNames: Set<String>, scriptTool: String?, runnableScripts: Set<String>): Boolean =
        c.files.isEmpty() && SkillDrafter.validate(c.markdown, toolNames, scriptTool, runnableScripts) == null

    /** One placed-and-stored import: the candidate from the source, its stored name, and whether placement renamed it. */
    data class Added(val candidate: ImportCandidate, val name: String, val renamed: Boolean)

    /**
     * The one import save path, shared by the Skills import page and the
     * chat `skill_import` tool: place each unblocked candidate (builtin /
     * existing-name handling in [place]), decide Shiina-vs-standard format,
     * [build] it on trial, and store it whole via `putImported` (same
     * source+path counts as an update; the previous version is archived by
     * the store). Caller-specific gates stay at the call sites — the UI
     * preview/picks and the chat tool's quote check — this only owns
     * placement + build + store, so nothing here can approve on its own:
     * trial installs are still only *used* after a verified run, and the
     * pending-draft flow (`SkillImport.prepare` / `approve`) is untouched.
     */
    fun addTrial(
        candidates: List<ImportCandidate>, origin: SkillOrigin, store: PersonalSkills,
        builtinNames: Set<String>, toolNames: Set<String>, scriptTool: String?,
        runnableScripts: Set<String>, now: Long,
    ): List<Added> {
        val reserved = mutableSetOf<String>()
        return candidates.filter { it.blocked == null }.map { c ->
            val place = place(c, origin, store, builtinNames, reserved)
            reserved += place.name
            val shiina = isShiinaFormat(c, toolNames, scriptTool, runnableScripts)
            val (skill, files) = build(c, origin, place.name, SkillStatus.trial, now, shiina)
            store.putImported(skill, files)
            Added(c, place.name, place.renamed)
        }
    }

    /** The skill to store, and its attachments. [status] is usually trial (added from the preview page); imports from conversation go to awaiting-confirmation. */
    fun build(c: ImportCandidate, origin: SkillOrigin, name: String, status: SkillStatus, now: Long, shiinaFormat: Boolean): Pair<PersonalSkill, Map<String, ByteArray>> {
        val o = origin.copy(
            path = c.path, treeHash = c.treeHash, license = c.meta.license, adapters = c.fixes,
            format = if (shiinaFormat) SkillOrigin.FORMAT_SHIINA else SkillOrigin.FORMAT_STANDARD,
            display = c.codexDisplay, manualOnly = c.manualOnly, mcp = c.mcp, importedAt = now,
        )
        val md = if (shiinaFormat) PersonalSkills.withName(PersonalSkills.withField(SkillImport.shareable(c.markdown), "source", PersonalSkill.SOURCE_IMPORTED), name)
            else c.markdown
        return PersonalSkill(
            name = name, markdown = md, status = status, learnedFrom = null, replacesDraftOf = null,
            createdAt = now, outcomes = emptyList(), source = PersonalSkill.SOURCE_IMPORTED, origin = o,
        ) to (if (shiinaFormat) emptyMap() else c.files)
    }
}
