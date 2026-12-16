package com.example.shiina.core.miniapp

import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.RunSpec
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext

/** Miniapp capability (design doc section 10.1): a fixed set of tools that does not vary with the number of miniapps; not installed when there is no port. */
const val MINIAPP = "miniapp"

/**
 * A task's miniapp capability. Tools go only through [port]; [spec] gives the run id, conversation, read-only flag and [RunSpec.miniappScope].
 * [mentioned] decides whether this message mentions some miniapp's name (whether to expand this set at the start).
 */
internal class MiniAppCapability(
    val port: MiniAppPort,
    val spec: RunSpec,
    private val mentioned: (String) -> Boolean,
) : Capability {
    // Miniapp id -> improvement signals seen in this task (design doc section 11.5), handed to the port when the task ends
    private val signals = LinkedHashMap<String, MutableSet<String>>()

    /** Tools record an improvement signal here: `rejected_params` (parameters rejected), `raw_sql` (read-only SQL was used). */
    @Synchronized fun note(id: String, signal: String) {
        signals.getOrPut(id) { linkedSetOf() } += signal
    }

    @Synchronized private fun drain(): Map<String, Set<String>> = signals.mapValues { it.value.toSet() }.also { signals.clear() }

    // After a data-deleting save was rejected (miniapp_needs_confirm), whether the user has answered since (design doc section 11.3: only when the model asked the user with ask_user does
    // confirmDestructive count on re-save). Rejected, then the user answered: this time's confirmDestructive counts; counted once it is cleared, and the next data deletion asks again
    private var lossRefused = false
    private var answeredSinceRefusal = false

    /** A data-deleting save was rejected once: confirmDestructive counts only after the user has answered since. */
    @Synchronized fun lossRefused() {
        lossRefused = true
        answeredSinceRefusal = false
    }

    /** Whether this confirmDestructive counts: since the last data-deleting save was rejected, the user has answered. */
    @Synchronized fun lossAgreed(): Boolean = lossRefused && answeredSinceRefusal

    /** The user-consented data-deleting save succeeded: consent is single-use; the next data deletion asks again. */
    @Synchronized fun lossSaved() {
        lossRefused = false
        answeredSinceRefusal = false
    }

    /**
     * Under whose name rows written to miniapps in this task are recorded (`_source`): for a feed Run, `feed:<feed id>`, the same as a notification feed writing directly,
     * shown in lists as "recorded automatically"; everything else is `shiina:<run id>`.
     */
    val writer: String get() = spec.miniappFeed?.takeIf { spec.miniappScope != null }?.let { "feed:$it" } ?: "shiina:${spec.id.value}"

    /**
     * A feed Run: the fixed tail in the goal (in English, with the miniapp id) is not the user's words, so the reply language is decided only by the feed's own goal.
     * Values filled into the goal of a page-dispatched task (ask_shiina) are stripped uniformly by [com.example.shiina.core.agent.UserWords]; nothing to do here.
     */
    override fun userWords(text: String): String = if (spec.miniappScope != null) Feeds.ownGoal(text) else text

    /** The user has answered (answered a follow-up such as ask_user). */
    override fun onUserAnswered(ctx: ToolContext) {
        synchronized(this) { if (lossRefused) answeredSinceRefusal = true }
    }

    // Miniapp id -> name, and whether someone else wrote it: write results must say which miniapp was written to, and someone else's must get the untrusted marking;
    // no need to list everything every time (a list counts each table's rows anyway)
    private val known = HashMap<String, IndexApp>()

    /** Noted in passing when a list has been made. */
    @Synchronized fun remember(apps: List<IndexApp>) {
        apps.forEach { known[it.id] = it }
    }

    /** Re-list when this task has not seen a miniapp yet. */
    @Synchronized private fun known(id: String): IndexApp? = known[id] ?: run {
        remember(port.list())
        known[id]
    }

    /** The miniapp's name; its id when there is none yet. */
    fun nameOf(id: String): String = known(id)?.name ?: id

    /**
     * Miniapps that came from import or a directory: their description, forShiina and files are all written by someone else (design doc section 4).
     * When origin still cannot be found after re-listing, treat it as someone else's: prefer an extra layer of marking over taking someone else's words as one's own.
     */
    fun foreign(id: String): Boolean = known(id)?.foreign ?: true

    /** After saving, the name may have changed: note the new one; origin is taken from the stored entry ([foreign]) and never guessed. */
    @Synchronized fun named(id: String, name: String, foreign: Boolean) {
        known[id] = known[id]?.copy(name = name, foreign = foreign) ?: IndexApp(id, name, "", emptyMap(), 0, 0, foreign)
    }

    override val id = MINIAPP
    override val folds = true

    override fun status(): CapabilityStatus = CapabilityStatus.Available

    override fun tools(): List<AgentTool> = MiniAppGroup.tools

    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && tools().any { it.name in env.offered }) listOf(env.gate(Prompts.capability(MINIAPP))) else emptyList()

    /** Expanded from the start: a feed Run, a conversation bound to a miniapp, or this message mentions some miniapp's name (design doc section 10.1). */
    override fun preload(task: String): Boolean =
        spec.miniappScope != null || runCatching { port.boundTo(spec.threadId) != null || port.list().also(::remember).any { mentioned(it.name) } }.getOrDefault(false)

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
    }

    /** Only tasks with the user present (UI, channels, MCP) draft improvement suggestions (design doc sections 11.5, 10.2). */
    override fun onTaskEnd(ctx: ToolContext) {
        val found = drain()
        if (spec.provenance.origin !in USER_PRESENT) return
        found.forEach { (app, s) -> runCatching { port.signals(app, s) } }
    }

    companion object {
        val KEY = CapabilityKey<MiniAppCapability>(MINIAPP)

        /** Sources with the user present (design doc section 10.2): triggers (feeds, schedules) and subtasks do not count. */
        val USER_PRESENT = setOf(RunOrigin.Ui, RunOrigin.Channel, RunOrigin.Mcp)
    }
}
