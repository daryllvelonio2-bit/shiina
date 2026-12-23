package com.example.shiina.core.agent

import com.example.shiina.core.model.ChatModel
import com.example.shiina.core.tool.Verb

/** The previous step's situation consulted when deciding which model the next step uses. */
data class StepContext(
    val step: Int,
    val lastOk: Boolean,
    val lastHadGuard: Boolean,
    /** Whether the screen changed after the previous step; null when reads and similar do not report it. */
    val lastChanged: Boolean?,
    /** Replay handback, batch stop, review send-back, handover, or follow-up recovery. */
    val lastWasRecovery: Boolean,
    val sameAppAsLast: Boolean,
    /** The context to send contains screenshots; a lightweight model that cannot view images cannot take it. */
    val hasImages: Boolean = false,
    /** The user spoke again after the last model reply (a steer): the goal must be re-understood, so this step goes to the main model. */
    val userSpoke: Boolean = false,
)

/**
 * The lightSteps experiment split: simple steps to the lightweight model, the rest to the main model.
 * No lightweight model configured, or it does not support tool calls: always the main model. After a step errors, draws a guard hint, or leaves the screen unchanged, the next [TROUBLE_STEPS] steps force the main model.
 * The step where the user just steered ([StepContext.userSpoke]) also goes to the main model.
 *
 * The lightweight side uses a multi-level fallback (Light Waterfall Chain): when the current lightweight model is unavailable, switch to the next in turn, falling back to the main model only when all are exhausted.
 * Both main and lightweight models may be model groups ([ModelPool]); [pick] returns the pool itself, which then picks by member and switches on failure.
 */
class ModelRouter(
    private val main: ChatModel,
    private val light: ChatModel?,
    private val fallbacks: List<ChatModel> = emptyList(),
) {
    private val mainPool: ModelPool = main.asPool()
    /** Lightweight-side fallback chain; each level may be a single model or a model group. */
    private val lightChain: List<ChatModel> = listOfNotNull(light) + fallbacks
    private val lightPools: List<ModelPool> = lightChain.map { it.asPool() }
    private var lightIndex = 0
    private var forcedMain = 0
    private var disabled = false

    /** Currently active lightweight model (possibly a group). */
    val currentLight: ChatModel? get() = lightChain.getOrNull(lightIndex)
    private val currentPool: ModelPool? get() = lightPools.getOrNull(lightIndex)

    /** Whether the lightweight model can take phone steps; lightSteps is inert when it cannot. For a group, one tool-supporting member suffices; each step is then filtered by need. */
    val active: Boolean get() = !disabled && currentPool?.members?.any { it.model.capabilities.toolCalls } == true

    /**
     * The lightweight model hit an error retries cannot fix (Key, quota, model name, bad request):
     * when a fallback lightweight model exists, switch to the next fallback; otherwise the main model for the rest.
     */
    fun disable() {
        if (!switchToNextLight()) {
            disabled = true
        }
    }

    /** Try switching to the next lightweight fallback model; true on success, false when no fallbacks remain */
    fun switchToNextLight(): Boolean {
        if (lightIndex + 1 < lightChain.size) {
            lightIndex++
            return true
        }
        disabled = true
        return false
    }

    fun pick(ctx: StepContext): ChatModel {
        if (!ctx.lastOk || ctx.lastHadGuard || ctx.lastChanged == false) noteTrouble()
        if (forcedMain > 0) {
            forcedMain--
            return main
        }
        val l = currentLight?.takeIf { active } ?: return main
        // IMP-159: an image-carrying step never goes to a light model that
        // cannot see images (maxImages <= 0) — it would refuse the images
        // before seeing them. Falls back to main.
        if (ctx.hasImages && l.capabilities.maxImages <= 0) return main
        val simple = ctx.step > 1 && !ctx.lastWasRecovery && !ctx.userSpoke && ctx.sameAppAsLast
        return if (simple) l else main
    }

    /** Trouble occurred (including a lightweight-model call failure or its reply being reassigned to the main model): use the main model for the next [TROUBLE_STEPS] steps. */
    fun noteTrouble() { forcedMain = TROUBLE_STEPS }

    /** Whether this model is a lightweight-side (incl. fallback) member (not by identity: group member changes must still be recognised); the lightweight pool itself counts. */
    fun isLight(m: ChatModel): Boolean = lightChain.any { it === m } || lightPools.any { it.owns(m) }

    /** Which model group this member belongs to; null for a single model. A group passed in as a member itself also counts. */
    fun groupOf(m: ChatModel): String? {
        val pool = if (isLight(m)) {
            lightChain.firstOrNull { it === m }?.asPool() ?: lightPools.firstOrNull { it.owns(m) }
        } else {
            mainPool.takeIf { it === m || it.owns(m) }
        }
        return pool?.groupName
    }

    companion object {
        const val TROUBLE_STEPS = 2
        /** When the lightweight model emits these calls (plus do_steps), do not execute them; this step re-asks the main model: giving up, confirming, handover, follow-ups, sandbox commands, and root commands are all decided by the main model. */
        private val MAIN_ONLY_VERBS = setOf(Verb.EndNotDone, Verb.RequestConfirmation, Verb.HandToUser, Verb.AskUser, Verb.HandleObstacle,
            Verb.PhoneRun, Verb.Collect, Verb.PhoneFind, Verb.PhoneDialog, Verb.PhoneGesture, Verb.PhoneCommand,
            // Commands run as root are model-written, like phone_system_command only the main model may write them
            Verb.RootCommand) +
            // Commands run in the sandbox are model-written: only the main model may write them
            setOf(Verb.RunCommand, Verb.RunBundledScript, Verb.ReadFile, Verb.WriteFile, Verb.SearchFiles, Verb.ShareFile, Verb.ViewImage, Verb.ListFolderFiles,
                Verb.EditFile, Verb.ListFiles, Verb.JobStatus, Verb.JobOutput, Verb.JobStop)
        /** Calls only the main model may emit ([name] is the tool name, [verb] is the action it performs). */
        fun mainOnly(name: String, verb: Verb?): Boolean = name == DO_STEPS_TOOL || verb in MAIN_ONLY_VERBS

        /** The step after these actions counts as a recovery (waited on the user). */
        internal val RECOVERY_VERBS = setOf(Verb.HandToUser, Verb.AskUser, Verb.RequestConfirmation)
        /** These actions change the foreground app or web page (opening a URL, switching tabs); the next step is not in the same place. */
        internal val APP_SWITCH_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.ShowAlarms, Verb.AddCalendarEvent, Verb.Navigate, Verb.Tabs)
    }
}

/** For AgentLoop: record each step's situation and assemble the next step's [StepContext]. */
internal class StepTrack {
    private var ok = true
    private var guard = false
    private var changed: Boolean? = null
    private var recovery = false
    private var app: String? = null
    private var appBefore: String? = null
    private var switched = false

    fun context(step: Int, hasImages: Boolean) =
        StepContext(step, ok, guard, changed, recovery, !switched && app != null && app == appBefore, hasImages)

    /** [app] null means this step's result reported no foreground app; keep the previous one. */
    /** Just recovered from a replay handback, batch stop, or similar: the next step counts as a recovery step. Call after [after]. */
    fun markRecovery() { recovery = true }

    fun after(verb: Verb?, ok: Boolean, guard: Boolean, changed: Boolean?, recovery: Boolean, app: String?) {
        this.ok = ok
        this.guard = guard
        this.changed = changed
        this.recovery = recovery || verb in ModelRouter.RECOVERY_VERBS
        appBefore = this.app
        if (app != null) this.app = app
        switched = verb in ModelRouter.APP_SWITCH_VERBS
    }
}
