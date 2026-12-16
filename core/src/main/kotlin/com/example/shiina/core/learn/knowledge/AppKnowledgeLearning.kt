package com.example.shiina.core.learn.knowledge

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.LearnGate
import com.example.shiina.core.agent.RunOutcome
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.learn.memory.SensitiveFilter
import com.example.shiina.core.model.Author
import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part
import com.example.shiina.core.model.Role
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.learn.skills.ActionDigest
import com.example.shiina.core.learn.skills.ActionLine
import com.example.shiina.core.learn.skills.Eligibility
import com.example.shiina.core.learn.skills.SkillDrafter
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Verb
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

@Serializable
enum class AppKnowledgeStage { Draft, Trial, Verified, Archived }

/**
 * One version of a self-learned knowledge supplement for an App (a short list of facts only, attached after this App's description).
 * [lesson]: learned from runs that failed or stumbled; [revises]: the supplement this App was using when drafted; this one revises it (null for the first supplement).
 */
@Serializable
data class AppKnowledgeDraft(val id: String, val appName: String, val packageName: String,
    val markdown: String, val sourceRun: String, val stage: AppKnowledgeStage, val createdAt: Long,
    val trialOutcomes: List<Boolean> = emptyList(), val lesson: Boolean = false, val revises: String? = null,
    /** App name shown to the user (e.g. 'Settings'); old records lack it, and the UI falls back to [appName]. */
    val display: String = "")

/** Self-learned supplement attached after the App description when injected; when [trial] is true it is still on trial and has not been used by a completed task. */
data class LearnedNote(val text: String, val trial: Boolean)


/**
 * Self-learned App knowledge. Each App has at most one pending draft ([AppKnowledgeStage.Draft]) and only one injected ([inUse]).
 * During the trial of an accepted revision it temporarily replaces the supplement it revises (that one is neither injected nor deleted); the old one is archived only when the revision becomes established, and if the revision is archived the old one comes back.
 */
interface AppKnowledgeDraftStore {
    fun all(): List<AppKnowledgeDraft>
    /** When the same App already has a pending draft, or [AppKnowledgeDraft.revises] is not the currently injected supplement (a stale revision), do not accept it and return false. */
    fun putPending(draft: AppKnowledgeDraft): Boolean
    /**
     * when the revision targets something other than the currently injected supplement (stale), do not accept it; archive it on the spot and return false. After accepting, archiving, or trialling changes the supplement in use,
     * stale pending revisions of the same App are archived together so they do not block later drafts.
     */
    fun approve(id: String): Boolean
    fun reject(id: String): Boolean
    /** A run that used the on-trial supplement has ended: [good] says whether it completed ([LearnGate]); follow [AppKnowledgeTrial.next] to establish, keep, or archive it. */
    fun recordTrial(appName: String, good: Boolean): AppKnowledgeDraft?
    fun notes(): Map<String, LearnedNote>

    /** The supplement currently injected for this App. */
    fun inUse(appName: String): AppKnowledgeDraft? = AppKnowledgeTrial.inUse(all(), appName)
}

/** How trial results change the stage; like personal skills: a smooth completion becomes established, lesson-learned ones are archived only after two bad results in a row, others after one bad result. */
object AppKnowledgeTrial {
    const val LESSON_BAD_STREAK = 2

    fun next(d: AppKnowledgeDraft, good: Boolean): AppKnowledgeDraft {
        val outcomes = d.trialOutcomes + good
        val stage = when {
            good -> AppKnowledgeStage.Verified
            !d.lesson -> AppKnowledgeStage.Archived
            outcomes.size >= LESSON_BAD_STREAK && outcomes.takeLast(LESSON_BAD_STREAK).none { it } -> AppKnowledgeStage.Archived
            else -> AppKnowledgeStage.Trial
        }
        return d.copy(stage = stage, trialOutcomes = outcomes)
    }

    /** [rows] The injected supplement for [appName] in [rows]: on trial or verified, and not temporarily replaced by an on-trial revision. */
    fun inUse(rows: List<AppKnowledgeDraft>, appName: String): AppKnowledgeDraft? {
        val app = rows.filter { it.appName == appName }
        val shadowed = app.filter { it.stage == AppKnowledgeStage.Trial }.mapNotNull { it.revises }.toSet()
        return app.firstOrNull { (it.stage == AppKnowledgeStage.Trial || it.stage == AppKnowledgeStage.Verified) && it.id !in shadowed }
    }
}

/** One run to look at when drafting: [end] and [outcome] are its outcome and the outcome judged after handing in the answer. */
data class AppRunInput(
    val runId: String, val goal: String, val end: TaskState, val outcome: RunOutcome, val events: List<RunEvent>, val tools: ToolIndex,
)

/**
 * What kind of passage a run had in an App: [Done] completed smoothly; [Bumpy] completed but with errors, unchanged screens, or back-and-forth returns along the way;
 * [NotDone] not completed or only partly completed. The latter two are lessons for 'fewer detours next time'. [wire] is the outcome written to the model in the request.
 */
enum class AppRunKind(val wire: String) { Done("done"), Bumpy("bumpy"), NotDone("not_done") }

/**
 * Write one run's passage in an App as a revision to this App's knowledge supplement: ask the model once (no tools), giving it this App's built-in description,
 * the supplement in use, the outcome, and a concise action list (with error codes and whether the screen changed); ask for the full revised supplement text; when there is nothing worth adding (the common case) produce nothing.
 *
 * Accept the returned supplement as-is; reject the whole thing if it contains passwords, verification codes, or similar.
 */
class AppKnowledgeDrafter(private val model: ChatModel) {
    suspend fun draft(run: AppRunInput, app: KnowledgeEntry, builtIn: String?, current: AppKnowledgeDraft?, id: String, atMs: Long): AppKnowledgeDraft? {
        if (app.surface != Surface.Android || app.packages.isEmpty()) return null
        if (Eligibility.interrupted(run.events) != null || run.events.any { it is RunEvent.Replay && it.matched }) return null
        val lines = ActionDigest.of(run.events, run.tools).filter { it.where in app.packages }
        val kind = kind(run.end, run.outcome, lines, run.tools) ?: return null
        // For an already-verified supplement, one smooth completion proves little new (the model would only reply NONE): do not ask
        if (kind == AppRunKind.Done && current?.stage == AppKnowledgeStage.Verified) return null
        val said = when (val end = run.end) {
            is TaskState.Succeeded -> end.answer
            is TaskState.Failed -> end.reason
            else -> return null
        }
        val existing = current?.let { facts(it.markdown) }
        val request = Prompts.fill(INPUT, mapOf(
            "app" to app.display + " (" + app.packages.joinToString(", ") + ")",
            "outcome" to kind.wire,
            "goal" to run.goal,
            "said" to said,
            "built_in" to builtIn.orEmpty(),
            "current" to existing.orEmpty(),
            "actions" to ActionDigest.render(lines),
        ))
        val reply = try {
            model.complete(PROMPT, listOf(Message(Role.User, listOf(Part.Text(request)), Author.Shiina)), emptyList())
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return null }
        val raw = SkillDrafter.stripFence(reply.parts.filterIsInstance<Part.Text>().joinToString("") { it.text })
        if (raw.isEmpty() || raw.equals(NOTHING, ignoreCase = true)) return null
        if (!valid(raw, run.tools)) return null
        val facts = raw.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
        if (facts == existing) return null
        return AppKnowledgeDraft(id, app.name, app.packages.first(), facts, run.runId, AppKnowledgeStage.Draft, atMs,
            lesson = kind != AppRunKind.Done, revises = current?.id, display = app.display)
    }

    companion object {
        /** On a smooth completion, at least this many effective actions in this App are worth writing about (the same threshold as personal-skill drafting). */
        const val MIN_DONE_ACTIONS = Eligibility.MIN_ACTIONS
        /** A lesson needs at least this many steps actually taken in this App: stopping after one or two steps usually means stuck at the start (not signed in, app would not open), which says nothing about the UI. */
        const val MIN_LESSON_ACTIONS = 3
        /** This many errored or screen-unchanging actions counts as stumbling: one missed tap is common, two suggest the entry point or screen differs from expectations. */
        const val BUMPY_MISSES = 2
        /** This many returns counts as a detour: going back once after viewing details is normal, twice usually means entering wrongly and coming back. */
        const val BUMPY_BACKS = 2
        /** At most this many entries and characters in a supplement: it is attached after the description when injected and should not be longer than the description itself. */
        const val MAX_FACTS = 12
        const val MAX_CHARS = 1500
        /** The only word the model replies when it says 'nothing worth adding'. */
        const val NOTHING = "NONE"

        val PROMPT: String by lazy { Prompts.role("app_knowledge") }
        private val INPUT: String by lazy { Prompts.role("app_knowledge_input") }

        private val TOOL_MENTION = Regex("`([a-z][a-z0-9_]*)`")
        /**
         * Fact lines of a supplement: drop headers, titles, and blank lines, and add '- ' where missing. Older versions drafted the whole APP.md,
         * so it can still be revised and compared line by line.
         */
        fun facts(markdown: String): String = FrontMatter.parse(markdown).second.lines().map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .joinToString("\n") { if (it.startsWith("- ")) it else "- " + it.removePrefix("-").removePrefix("*").trim() }

        /** What kind this run's passage in [app] counts as; null when not worth learning from (cancelled, unjudged, failed verification, too few actions). */
        fun kind(end: TaskState, outcome: RunOutcome, lines: List<ActionLine>, tools: ToolIndex): AppRunKind? {
            val misses = lines.count { it.error != null || it.changed == false }
            val backs = lines.count { tools.verb(it.tool) == Verb.Back }
            val bumpy = lines.size >= MIN_LESSON_ACTIONS && (misses >= BUMPY_MISSES || backs >= BUMPY_BACKS)
            val notDone = (end is TaskState.Succeeded && (outcome == RunOutcome.Partial || outcome == RunOutcome.NotPossible)) ||
                (end is TaskState.Failed && (end.kind == FailKind.GaveUp || end.kind == FailKind.StepLimit || end.kind == FailKind.TokenLimit))
            return when {
                LearnGate.done(end, outcome) -> when {
                    bumpy -> AppRunKind.Bumpy
                    lines.count { it.error == null } >= MIN_DONE_ACTIONS -> AppRunKind.Done
                    else -> null
                }
                notDone && lines.size >= MIN_LESSON_ACTIONS -> AppRunKind.NotDone
                else -> null
            }
        }

        /** Apps actually touched on the phone in this run that have knowledge entries (in order, each once). Apps without entries have nowhere to attach a supplement, so they are not learned. */
        fun touched(events: List<RunEvent>, tools: ToolIndex, knowledge: KnowledgeStore): List<KnowledgeEntry> =
            ActionDigest.of(events, tools).mapNotNull { it.where }.distinct()
                .mapNotNull { knowledge.byPackage(it)?.takeIf { e -> e.surface == Surface.Android } }.distinctBy { it.name }

        /** Only fact lines starting with '- ', entry and character counts within limits, no unregistered tool names mentioned, and no sensitive-filter hit. */
        private fun valid(facts: String, tools: ToolIndex): Boolean {
            val lines = facts.lines().filter { it.isNotBlank() }
            return lines.isNotEmpty() && lines.size <= MAX_FACTS && facts.length <= MAX_CHARS &&
                lines.all { it.startsWith("- ") && it.length > 4 } &&
                TOOL_MENTION.findAll(facts).all { it.groupValues[1] in tools.names } &&
                SensitiveFilter.hit(facts) == null
        }
    }
}
