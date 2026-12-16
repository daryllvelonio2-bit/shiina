package com.example.shiina.core.learn.skills

/** pending drafts; trial accepted but not yet used to get anything done; active has got something done with it (see LearnGate); suspended has not worked recently. */
@Suppress("EnumEntryName")
enum class SkillStatus { active, pending, suspended, trial }

/**
 * The user's own skills: distilled from completed tasks and accepted by the user (or drafts awaiting acceptance).
 * [markdown] is the whole SKILL.md (including the header); [replacesDraftOf] is the existing skill name an "update" draft points at;
 * [outcomes] are the most recent use results (for the suspension rule).
 */
data class PersonalSkill(
    val name: String,
    val markdown: String,
    val status: SkillStatus,
    val learnedFrom: String?,
    val replacesDraftOf: String?,
    val createdAt: Long,
    val outcomes: List<String>,
    /** The fingerprint of the original text read when an update draft was drafted; it must be re-read and checked before acceptance. */
    val baseHash: String? = null,
    /**
     * Where it came from: [SOURCE_USER] means the user asked for it to be written in a task (`skill_save`); [SOURCE_IMPORTED] means imported from someone else's shared SKILL.md
     * (see [SkillImport]); null means distilled from a completed task.
     */
    val source: String? = null,
    /** Where an imported skill came from (see [SkillOrigin]); another family's standard format ([SkillOrigin.standard]) saves the whole directory as-is and gets a note added at read time. */
    val origin: SkillOrigin? = null,
) {
    /** An imported skill in another family's standard format, saved as-is: not validated against Shiina's five sections, and self-learning does not draft updates to it. */
    val standardImport: Boolean get() = origin?.standard == true

    val createdByUser: Boolean get() = source == SOURCE_USER
    val imported: Boolean get() = source == SOURCE_IMPORTED

    /** The tier to return to on re-enabling after suspension: never-yet-successful ones (distilled, or user-requested) go back to trial, successful ones go back to active. */
    fun restoredStatus(): SkillStatus =
        if ((learnedFrom != null || createdByUser || imported) && SkillResult.verified.name !in outcomes) SkillStatus.trial else SkillStatus.active

    companion object {
        const val SOURCE_USER = "user"
        const val SOURCE_IMPORTED = "imported"
    }
}

data class SkillRevision(val id: String, val operation: String, val atMs: Long)

/** Storage of personal skills and drafts awaiting acceptance; persistence is implemented in the app layer. */
interface PersonalSkills {
    /** Accepted ones (in use and suspended), excluding drafts. */
    fun list(): List<PersonalSkill>
    fun get(name: String): PersonalSkill?
    fun put(s: PersonalSkill)
    fun remove(name: String)
    /** Read-modify-write one skill, mutually exclusive with other writes (parallel tasks recording results do not lose data); [transform] returning null means no change. Returns the changed skill. */
    fun update(name: String, transform: (PersonalSkill) -> PersonalSkill?): PersonalSkill?

    fun pending(): List<PersonalSkill>
    /** Drafts awaiting acceptance, by draft id (used when the UI accepts or discards them). */
    fun drafts(): Map<String, PersonalSkill>
    fun putPending(id: String, s: PersonalSkill)
    /** Accept a draft: it becomes an in-use personal skill (an update draft overwrites [PersonalSkill.replacesDraftOf]); [editedMarkdown] is the full text the user edited. Draft does not exist -> null. */
    fun approve(id: String, editedMarkdown: String? = null): PersonalSkill?
    fun reject(id: String)
    fun revisions(name: String): List<SkillRevision> = emptyList()
    fun restore(revision: String): Boolean = false

    /** Files in the skill directory other than SKILL.md and meta.json (relative paths, sorted); only imported standard skills have these. */
    fun files(name: String): List<String> = emptyList()
    fun readFile(name: String, rel: String): ByteArray? = null
    /** Attachments carried by a pending draft [id] (for preview and acceptance). */
    fun draftFiles(id: String): Map<String, ByteArray> = emptyMap()

    /**
     * Import: store the whole skill (SKILL.md as-is + [files]). When [pendingId] is null it becomes an in-use skill directly (a same-named one is archived first and wholly replaced),
     * otherwise it goes into awaiting-confirmation.
     */
    fun putImported(s: PersonalSkill, files: Map<String, ByteArray>, pendingId: String? = null) {
        if (pendingId == null) put(s) else putPending(pendingId, s)
    }

    companion object {
        /** The version number shown to the model: the first 12 characters of the original-text fingerprint (read, then edit carrying it along; a mismatch means it changed in between). */
        fun version(markdown: String): String = fingerprint(markdown).take(12)
        fun fingerprint(markdown: String): String = java.security.MessageDigest.getInstance("SHA-256")
            .digest(markdown.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        /** The skill name: lowercase letters, digits, hyphens; also the directory name. */
        val NAME = Regex("[a-z0-9]+(?:-[a-z0-9]+)*")

        /** Change the header's `name:` line to [name] (when accepting an update draft or an edited full text, the header name must match the stored name); returned unchanged when there is no header. */
        fun withName(markdown: String, name: String): String = withField(markdown, "name", name)

        /** Replace the header's [key] line with [value] (adding one when absent); duplicate fields keep only one; returned unchanged when there is no header. */
        fun withField(markdown: String, key: String, value: String): String {
            val lines = markdown.replace("\r\n", "\n").split("\n").toMutableList()
            if (lines.firstOrNull()?.trimEnd() != "---") return markdown
            val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" } ?: return markdown
            val matches = (1 until end).filter { isField(lines[it], key) }
            if (matches.isEmpty()) lines.add(end, "$key: $value") else {
                lines[matches.first()] = "$key: $value"
                matches.drop(1).asReversed().forEach(lines::removeAt)
            }
            return lines.joinToString("\n")
        }

        /** Remove all of the header's [key] lines; returned unchanged when there is no header or no such line. */
        fun withoutField(markdown: String, key: String): String {
            val lines = markdown.replace("\r\n", "\n").split("\n").toMutableList()
            if (lines.firstOrNull()?.trimEnd() != "---") return markdown
            val end = (1 until lines.size).firstOrNull { lines[it].trimEnd() == "---" } ?: return markdown
            val matches = (1 until end).filter { isField(lines[it], key) }
            if (matches.isEmpty()) return markdown
            matches.asReversed().forEach(lines::removeAt)
            return lines.joinToString("\n")
        }

        /** Like FrontMatter, accepts whitespace around the key name. */
        private fun isField(line: String, key: String): Boolean {
            val colon = line.indexOf(':')
            return colon > 0 && line.substring(0, colon).trim() == key
        }
    }
}
