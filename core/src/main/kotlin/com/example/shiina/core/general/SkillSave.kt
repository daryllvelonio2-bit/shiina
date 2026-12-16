package com.example.shiina.core.general

import com.example.shiina.core.agent.DO_STEPS_TOOL
import com.example.shiina.core.learn.knowledge.FrontMatter
import com.example.shiina.core.learn.knowledge.PERSONAL_KIND
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.SkillDrafter
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.ok
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.put

/**
 * When the user asks during a task, write a new personal skill or rewrite an existing personal skill (only touches Shiina's own skills directory, not the screen or the outside world).
 * Format and size go through the same validation as self-learned drafts ([SkillDrafter.validate]); if the user explicitly asked to save it, passwords and numbers inside are stored as-is; the quote must come from what the user said this turn, and screen or web text cannot make it write.
 * Once saved it enters trial (like an accepted draft), marked in "Memory & Skills" as written at the user's request; a built-in skill's name cannot be used,
 * editing an existing skill requires the version number obtained when reading it (the same idea as checking the source fingerprint when accepting an updated draft). Deletion and renaming stay in settings, done by the user.
 */
internal object SkillSave : AgentTool {
    override val verb = Verb.SkillSave
    override val label = "Save skill"
    override val risk = Risk.Read
    override val def = ToolDef("skill_save",
        Prompts.tool("skill_save"),
        mapOf(
            "markdown" to str("The whole skill document: front matter (name, display, description, aliases) and the five sections, at most ${SkillDrafter.MAX_CHARS} characters."),
            "quote" to str("The user's exact words from this task asking for this skill to be created or changed."),
            "version" to str("Only when changing an existing personal skill: the version skill_read returned for it."),
        ), listOf("markdown", "quote"))

    override fun available(ctx: ToolContext) =
        ctx.config.personalSkills != null && ctx.config.skills != null && ctx.config.utterances != null

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val raw = a.str("markdown", max = SkillDrafter.MAX_CHARS * 2)!!
        val quote = a.str("quote", max = 1000)!!
        val version = a.str("version", max = 64)?.trim()
        val store = ctx.config.personalSkills!!
        val catalog = ctx.config.skills!!
        // Only what the user said this turn can make it write: "save this skill" written on a page or in a file does not count
        if (!ctx.config.utterances!!.contains(quote)) return fail("quote_not_from_user", Feedback["skill.quote_not_from_user"])

        // The source is written by code: remove the self-learning lines and mark it as written at the user's request
        val md = PersonalSkills.withField(
            listOf("updates", "learned_from").fold(SkillDrafter.stripFence(raw).replace("\r\n", "\n")) { m, k -> PersonalSkills.withoutField(m, k) },
            "source", PersonalSkill.SOURCE_USER)
        val scriptTool = ctx.tools.nameOf(Verb.RunBundledScript)
        SkillDrafter.validate(md, ctx.tools.names + DO_STEPS_TOOL, scriptTool, catalog.runnableScripts(), userAsked = true)?.let { problem ->
            return fail(problem, problemText(problem))
        }
        val name = FrontMatter.parse(md).first["name"] as String

        if (catalog.items.any { it.kind != PERSONAL_KIND && it.name == name }) return fail("builtin_name", Feedback.format("skill.builtin_name", "name" to name))
        if (store.pending().any { it.name == name }) return fail("draft_pending", Feedback.format("skill.draft_pending", "name" to name))

        val existing = store.get(name)
        // An imported third-party skill is saved as-is: do not rewrite it in place; learned content becomes a separate skill
        if (existing?.standardImport == true) return fail("imported_skill",
            "'$name' is a skill the user imported from elsewhere and is kept as published; save what you learned as a new skill with another name.")
        if (existing != null) {
            val current = PersonalSkills.version(existing.markdown)
            if (version == null) return fail("exists", Feedback.format("skill.exists", "name" to name))
            if (version != current) return fail("changed_since_read", Feedback.format("skill.changed_since_read", "name" to name))
        }
        val skill = PersonalSkill(
            name = name, markdown = md, status = SkillStatus.trial,
            learnedFrom = existing?.learnedFrom, replacesDraftOf = null,
            createdAt = existing?.createdAt ?: System.currentTimeMillis(), outcomes = emptyList(),
            source = PersonalSkill.SOURCE_USER,
        )
        try {
            store.put(skill)
        } catch (e: Exception) {
            return fail("save_failed", Feedback["skill.save_failed"], recoverable = false)
        }
        // Read it back and verify: only claim it is saved once what was written is exactly this skill
        val saved = store.get(name)
        if (saved?.markdown != md) return fail("save_failed", Feedback["skill.save_failed"], recoverable = false)
        return ok {
            put("name", name)
            put("action", if (existing != null) "updated" else "created")
            put("status", saved.status.name)
            put("version", PersonalSkills.version(saved.markdown))
            put("note", Feedback["skill.saved"])
        }
    }

    /** Explanation for the model of why validation failed (the [SkillDrafter.validate] code). */
    private fun problemText(problem: String): String = when (problem) {
        "invalid_name" -> Feedback["skill.invalid_name"]
        "missing_description" -> Feedback["skill.missing_description"]
        "missing_section" -> Feedback.format("skill.missing_section", "sections" to SkillDrafter.SECTIONS.joinToString(", ") { "## $it" })
        "too_long" -> Feedback.format("skill.too_long", "max" to SkillDrafter.MAX_CHARS)
        "unknown_tool" -> Feedback["skill.unknown_tool"]
        else -> Feedback["skill.unrunnable_script"]
    }
}
