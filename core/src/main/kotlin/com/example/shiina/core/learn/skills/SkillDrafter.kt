package com.example.shiina.core.learn.skills

import com.example.shiina.core.net.jsonObjectOrNull
import com.example.shiina.core.model.Author
import com.example.shiina.core.learn.knowledge.FrontMatter
import com.example.shiina.core.learn.knowledge.PERSONAL_KIND
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.memory.SensitiveFilter
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.PlaceKind
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.safety.verify.AnswerSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.net.UrlHost

/**
 * All inputs for drafting a skill: [events] are this run's events, [toolNames] are Shiina's current tool names,
 * [tools] looks up what a tool does by name.
 */
/** [answer] is the final answer handed to the user; [sources] are the answer's sources found in code (see [AnswerSource]). */
data class DraftInput(
    val runId: String, val goal: String, val answer: String, val sources: List<AnswerSource>, val events: List<RunEvent>,
    val toolNames: Set<String>, val tools: ToolIndex,
)

/** Doing actions (phone, web, sandbox); reading the screen, looking up skills, finishing and the like do not count as steps. */
internal val ACTION_VERBS = setOf(Verb.Tap, Verb.Scroll, Verb.Swipe, Verb.TypeText, Verb.ClearText, Verb.Back, Verb.PressKey, Verb.LaunchApp, Verb.ShareText,
    Verb.Navigate, Verb.Upload, Verb.Tabs, Verb.RunCommand, Verb.RunBundledScript, Verb.WriteFile, Verb.ShareFile)

/** When drafting is worthwhile; switches and eval mode are judged by the caller. */
object Eligibility {
    const val MIN_ACTIONS = 5

    /** null = may draft; otherwise the reason not to. [done]: this run counts as having succeeded ([com.example.shiina.core.agent.LearnGate]). */
    fun check(events: List<RunEvent>, followedPersonalSkill: String?, tools: ToolIndex, done: Boolean): String? {
        val ended = events.filterIsInstance<RunEvent.TaskEnded>().lastOrNull()
        return when {
            ended?.outcome != "succeeded" -> "not_succeeded"
            !done -> "not_done"
            // This time the user already had Shiina write the skill as they intended, so do not draft another one
            events.any { it is RunEvent.ToolResult && tools.verb(it.tool) == Verb.SkillSave && it.resultJson.contains("\"ok\":true") } -> "skill_saved"
            // Failed actions do not count as steps (results may be truncated, judged on the original text)
            events.count { it is RunEvent.ToolResult && tools.verb(it.tool) in ACTION_VERBS && !it.resultJson.contains("\"ok\":false") } < MIN_ACTIONS -> "too_few_actions"
            else -> interrupted(events) ?: "followed_personal_skill".takeIf { followedPersonalSkill != null }
        }
    }

    /** Part of this run was not walked by Shiina itself (skipped a takeover, the user finished it themselves, declined a confirmation), so nothing can be learned from it: return the reason, otherwise null. */
    fun interrupted(events: List<RunEvent>): String? = when {
        events.any { it is RunEvent.Takeover && it.outcome == "skipped" } -> "takeover_skipped"
        // The user finished that part themselves: Shiina never walked that route
        events.any { it is RunEvent.Takeover && it.outcome == "user_finished" } -> "takeover_user_finished"
        events.any { it is RunEvent.Confirmation && it.decision in DECLINED } -> "confirmation_declined"
        else -> null
    }

    private val DECLINED = setOf("declined", "declined_before")
}

/**
 * One line of the action list: only the tool, the target element's name, the app or website it was in ([where]; websites are written "Website <host>"), whether it took effect, and the error code.
 * [typed]: this step typed text.
 */
data class ActionLine(
    val step: Int, val tool: String, val target: String?, val where: String?, val changed: Boolean?, val error: String?,
    val typed: Boolean = false,
)

/** Take a slimmed-down action list from the run events. No full screen text; `type_text`'s text is not taken (rendered as `<typed content>`). */
object ActionDigest {
    private val ELEMENT = Regex("\"ref\":\"(@e\\d+)\",\"role\":\"[^\"]*\",\"name\":(\"(?:[^\"\\\\]|\\\\.)*\")")
    private val CURRENT_APP = Regex("\"currentApp\":\"([^\"]+)\"")
    private val CURRENT_SITE = Regex("\"currentSite\":\"([^\"]+)\"")
    private val READS = setOf(Verb.Observe, Verb.ListElements)

    fun of(events: List<RunEvent>, tools: ToolIndex, maxLines: Int = 60): List<ActionLine> {
        val args = HashMap<Int, JsonObject>()
        var names = emptyMap<String, String>()
        // Which app on the phone, which site on the web; onWeb says which side it is on right now
        var app: String? = null
        var site: String? = null
        var onWeb = false
        val out = mutableListOf<ActionLine>()
        for (e in events) {
            when (e) {
                is RunEvent.ModelReply -> e.argsJson?.let(::parse)?.let { args[e.step] = it }
                is RunEvent.Observed -> if (e.kind == ObsKind.Read.wire) when (e.place?.kind) {
                    PlaceKind.Site -> { site = e.place.name; onWeb = true }
                    PlaceKind.Page -> UrlHost.of(e.place.name)?.let { site = it; onWeb = true }
                    PlaceKind.App -> { app = e.place.name; onWeb = false }
                    else -> Unit
                }
                is RunEvent.ToolResult -> {
                    // Screen-read results may be truncated into incomplete JSON; take ref -> name per element by text, used only to name targets
                    val verb = tools.verb(e.tool)
                    if (verb in READS) {
                        names = ELEMENT.findAll(e.resultJson).associate { m -> m.groupValues[1] to unquote(m.groupValues[2]) }
                        CURRENT_APP.find(e.resultJson)?.let { app = it.groupValues[1]; onWeb = false }
                        CURRENT_SITE.find(e.resultJson)?.let { site = it.groupValues[1]; onWeb = true }
                    } else {
                        // A screen carried in an action result also reports where it is
                        CURRENT_SITE.find(e.resultJson)?.let { site = it.groupValues[1]; onWeb = true }
                            ?: CURRENT_APP.find(e.resultJson)?.let { app = it.groupValues[1]; onWeb = false }
                    }
                    if (verb !in ACTION_VERBS || out.size >= maxLines) continue
                    val a = args[e.step]
                    fun arg(k: String) = (a?.get(k) as? JsonPrimitive)?.contentOrNull
                    if (verb == Verb.LaunchApp || verb == Verb.ShareText) arg("package")?.let { app = it; onWeb = false }
                    if (verb == Verb.Navigate) arg("url")?.let(UrlHost::of)?.let { site = it; onWeb = true }
                    val target = when (verb) {
                        // Record only which app it was shared to, not the text: it may carry personal information
                        Verb.LaunchApp, Verb.ShareText -> arg("package")
                        Verb.PressKey -> arg("key") ?: arg("keys")
                        // Record only the site, not the URL: the query string may carry personal information
                        Verb.Navigate -> arg("url")?.let(UrlHost::of)
                        Verb.Tabs -> arg("action")
                        // Commands, paths and uploaded files may carry personal information: not recorded
                        Verb.RunCommand, Verb.RunBundledScript, Verb.WriteFile, Verb.ShareFile, Verb.Upload -> null
                        else -> arg("ref")?.let { names[it] }?.takeIf { it.isNotBlank() }
                    }
                    val result = parse(e.resultJson)
                    val error = (result?.get("error") as? JsonPrimitive)?.contentOrNull
                    val where = if (onWeb) site?.let { "Website $it" } else app
                    out += ActionLine(e.step, e.tool, target, where, e.changed, error, typed = verb == Verb.TypeText)
                }
                else -> Unit
            }
        }
        return out
    }

    /** Actions whose target is not taken from a screen read. */

    fun render(lines: List<ActionLine>): String = lines.joinToString("\n") { l ->
        buildString {
            append(l.step).append(". ").append(l.tool)
            l.target?.let { append(" \"").append(it).append("\"") }
            if (l.typed) append(" typed <typed content>")
            l.where?.let { append(" at ").append(it) }
            when {
                l.error != null -> append(" error:").append(l.error)
                l.changed == true -> append(" took effect")
                l.changed == false -> append(" screen unchanged")
            }
        }
    }

    private fun parse(s: String): JsonObject? = try {
        Json.parseToJsonElement(s) as? JsonObject
    } catch (e: Exception) {
        null
    }

    private fun unquote(s: String) = try {
        (Json.parseToJsonElement(s) as? JsonPrimitive)?.contentOrNull ?: ""
    } catch (e: Exception) {
        ""
    }
}

sealed interface DraftResult {
    /**
     * [isUpdateOf]: the model judged this to be the same kind of task as an existing personal skill, drafted as its update;
     * [replacesPending]: judged to be the same kind of task as a draft awaiting confirmation -- that draft's id; stored back in its place to replace it, not drafted anew.
     */
    data class Draft(val skill: PersonalSkill, val isUpdateOf: String?, val replacesPending: String? = null) : DraftResult
    data class Dropped(val reason: String) : DraftResult
}

/**
 * One separate model call (no tools) writes a completed task into a skill draft, then code validates it; failing that, it is discarded without disturbing the user.
 * What goes to the model is the goal, the final answer, the answer's sources (which step read it where) and the action list; values in the goal and typed text are replaced with placeholders, and no read raw text is included.
 * Existing personal skills (including drafts awaiting confirmation) are also listed: whether this task is the same kind as one of them is stated by the model as `updates: <name>` in the header, and code only checks that the name really exists.
 */
class SkillDrafter(private val model: ChatModel) {
    suspend fun draft(input: DraftInput, existing: PersonalSkills, catalog: GuideCatalog): DraftResult {
        // This run's values (quoted text in the goal, this run's typed text, numbers) are replaced with placeholders, so the skill works for a different target next time;
        // the answer and on-screen words are given and taken back verbatim: the page and button names inside them are the procedure itself
        val literals = SkillRedactor.literals(input.goal, emptyList()) + SkillRedactor.textLiterals(typedTexts(input.events, input.tools))
        val keepDigits = catalogDigits(catalog)
        // Existing skill names are given verbatim (digits replaced would no longer match); they are the user's own skills, not this run's values
        val request = SkillRedactor.scrubNumbers(SkillRedactor.redact(request(input), literals), keepDigits) + "\n" + existingSkills(existing)
        val reply = try {
            model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(request)), Author.Shiina)), emptyList())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return DraftResult.Dropped("model_error")
        }
        val redacted = SkillRedactor.redact(stripFence(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }), literals)
        // Check verbatim first: if the draft contains passwords, card numbers and the like, drafting went astray, and it is rejected even with digits replaced
        if (SensitiveFilter.hit(redacted) != null) return DraftResult.Dropped("sensitive")
        // Which skill to update is taken before digit replacement: digits in a skill name are part of the name
        val updates = (FrontMatter.parse(redacted).first["updates"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        val md = PersonalSkills.withoutField(SkillRedactor.scrubNumbers(redacted, keepDigits), "updates")

        validate(md, input.toolNames, input.tools.nameOf(Verb.RunBundledScript), catalog.runnableScripts())?.let { return DraftResult.Dropped(it) }
        val meta = FrontMatter.parse(md).first
        val name = meta["name"] as String

        // The model pointed at a draft awaiting confirmation: replace that draft (if it was itself an update of an existing skill, the new draft continues updating that one);
        // pointed at an accepted skill (in use, trial or suspended): as its update. A name that matches nothing (no such skill, a built-in skill) does not count, and it is treated as a new skill
        val pending = updates?.let { u -> existing.drafts().entries.firstOrNull { it.value.name == u } }
        // Imported foreign skills are stored as-is; no update drafts are drafted for them (what is learned becomes its own draft)
        val updateOf = if (pending != null) pending.value.replacesDraftOf else updates?.takeIf { existing.get(it)?.let { s -> !s.standardImport } == true }
        // A newly drafted skill must not displace a built-in skill, an existing personal skill or a draft; update drafts always use the updated one's name (acceptance overwrites it, and the header name must match)
        if (pending == null && updateOf == null &&
            (existing.get(name) != null || existing.pending().any { it.name == name } || catalog.items.any { it.name == name }))
            return DraftResult.Dropped("name_taken")
        val finalName = pending?.value?.name ?: updateOf ?: name
        // Which run it came from is written by code: digits in the request were all replaced with placeholders, so the model cannot copy a real run id
        val finalMd = PersonalSkills.withField(PersonalSkills.withName(md, finalName), "learned_from", input.runId)

        val skill = PersonalSkill(
            name = finalName, markdown = finalMd, status = SkillStatus.pending, learnedFrom = input.runId, replacesDraftOf = updateOf,
            createdAt = input.events.lastOrNull()?.atMs ?: 0L, outcomes = emptyList(),
            baseHash = updateOf?.let { name -> existing.get(name)?.markdown?.let { PersonalSkills.fingerprint(it) } },
        )
        return DraftResult.Draft(skill, updateOf, pending?.key)
    }

    /** Existing personal skills (accepted first, drafts awaiting confirmation after, each sorted by name), one line each: name, display name, description. */
    private fun existingSkills(existing: PersonalSkills): String {
        val lines = (existing.list().sortedBy { it.name } + existing.pending().sortedBy { it.name }).map { s ->
            val meta = FrontMatter.parse(s.markdown).first
            "- ${s.name}(${meta["display"] as? String ?: s.name}):${meta["description"] as? String ?: ""}"
        }
        return "Existing personal skills (including drafts awaiting the user's confirmation):" + if (lines.isEmpty()) "None" else "\n" + lines.joinToString("\n")
    }


    /** Text typed by type_text this run (password-box text has already been replaced with *** in the record). */
    private fun typedTexts(events: List<RunEvent>, tools: ToolIndex): List<String> = events.filterIsInstance<RunEvent.ModelReply>()
        .filter { tools.verb(it.tool) == Verb.TypeText }
        .mapNotNull { e ->
            val o = Json.jsonObjectOrNull(e.argsJson ?: return@mapNotNull null)
            (o?.get("text") as? JsonPrimitive)?.contentOrNull?.takeIf { it != "***" }
        }

    /** Digits intrinsic to built-in skill names, display names and aliases (such as a railway app's name) are kept in the draft. */
    private fun catalogDigits(catalog: GuideCatalog): Set<String> =
        catalog.items.filter { it.kind != PERSONAL_KIND }.flatMap { listOf(it.name, it.display) + it.aliases }
            .flatMap { Regex("\\d{2,}").findAll(SkillRedactor.norm(it)).map { m -> m.value }.toList() }.toSet()

    private fun request(input: DraftInput): String = buildString {
        appendLine("Run id: ${input.runId}")
        appendLine("Goal: ${input.goal}")
        appendLine("Final answer: ${input.answer}")
        if (input.sources.isNotEmpty()) {
            appendLine("Answer sources:")
            input.sources.forEach { s -> appendLine("- step ${s.step} ${s.kind} ${s.place.orEmpty()}" + s.title?.let { " \"$it\"" }.orEmpty()) }
        }
        appendLine("Action list:")
        appendLine(ActionDigest.render(ActionDigest.of(input.events, input.tools)))
        append("Available tools: ").append(input.toolNames.sorted().joinToString(", "))
    }

    companion object {
        /** Strip the code fence wrapping the model's reply. */
        fun stripFence(text: String): String {
            val t = text.trim()
            if (!t.startsWith("```")) return t
            return t.substringAfter('\n').removeSuffix("```").trim()
        }

        const val MAX_CHARS = 4000

        /**
         * Format and safety validation of skill documents (drafts drafted here, and full texts edited by the user before acceptance, both pass this gate); returns null when valid, otherwise the reason:
         * legal name, has a description, all five sections present, at most [MAX_CHARS] characters, backticked tool names all in [toolNames], sensitive-filter clean;
         * when the skill-script tool ([scriptTool]) is mentioned, the document's script paths must include at least one, and all must be among the [runnableScripts] (those marked runnable in the list).
         */
        fun validate(md: String, toolNames: Set<String>, scriptTool: String?, runnableScripts: Set<String> = emptySet(), userAsked: Boolean = false): String? {
            val (meta, body) = FrontMatter.parse(md)
            val name = meta["name"] as? String
            if (name == null || !PersonalSkills.NAME.matches(name)) return "invalid_name"
            if ((meta["description"] as? String).isNullOrBlank()) return "missing_description"
            val headings = body.lines().filter { it.startsWith("## ") }
            if (SECTIONS.any { s -> headings.none { it.removePrefix("## ").trim().startsWith(s) } }) return "missing_section"
            if (md.length > MAX_CHARS) return "too_long"
            if (TOOL_MENTION.findAll(md).any { it.groupValues[1] !in toolNames }) return "unknown_tool"
            if (scriptTool != null && TOOL_MENTION.findAll(md).any { it.groupValues[1] == scriptTool }) {
                val scripts = SCRIPT_PATH.findAll(md).map { it.value }.toList()
                fun runnable(path: String) = runnableScripts.any { it == path || it.endsWith("/$path") }
                if (scripts.isEmpty() || !scripts.all(::runnable)) return "unrunnable_script"
            }
            // What the user wrote, edited and personally asked to store ([userAsked]) is not checked: the user's request is itself the basis; self-learned and imported drafts are checked
            if (!userAsked && SensitiveFilter.hit(md) != null) return "sensitive"
            return null
        }
        val SECTIONS = listOf("Entry", "Steps", "Common pitfalls", "What counts as done", "When to stop and hand over to the user")
        /** Identifiers in backticks that look like tool names. */
        private val TOOL_MENTION = Regex("`([a-z][a-z0-9_]*)`")
        /** Skill script paths in the document, such as `scripts/extract_pdf.py` or `skills/documents/scripts/extract_pdf.py`. */
        private val SCRIPT_PATH = Regex("[A-Za-z0-9_./-]*scripts/[A-Za-z0-9_./-]+\\.(?:py|mjs|js|sh)(?![A-Za-z0-9_])")

        val PROMPT: String by lazy { Prompts.role("skill_draft") }
    }
}
