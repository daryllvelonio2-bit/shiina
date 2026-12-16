package com.example.shiina.core.run

import com.example.shiina.core.cap.phone.OperatingPace

/**
 * The relock obligation a task leaves after unlocking the phone. On unlock, record the main-screen accessibility interaction count as baseline;
 * the obligation stays pending until the system confirms it is locked again, and a refused or ineffective relock can be retried.
 * Relock only once all tasks have ended and main-screen interactions return to baseline (the user did not keep using it); new interaction during the wait first waits out an idle stretch,
 * and at idle end the then-current count becomes the new baseline before judging. P32 (pure core; host feeds interaction counts).
 */
class TaskRelock {
    private var baseline: Long? = null

    @Synchronized fun hasPending() = baseline != null

    /** One task-driven unlock completed: [interactions] is the current main-screen interaction count. With an obligation already pending, the baseline does not move. */
    @Synchronized fun unlocked(interactions: Long) { if (baseline == null) baseline = interactions }

    /** System confirmed locked: obligation settled. */
    @Synchronized fun confirmed() { baseline = null }

    /** Idle wait ended: only when no new interaction occurred ([start] == [current]) is the current count taken as the new baseline; if it changed, it is not taken. */
    @Synchronized fun acceptIdle(start: Long, current: Long): Boolean {
        if (baseline == null || start != current) return false
        baseline = current
        return true
    }

    @Synchronized fun decide(runsRemain: Boolean, locked: Boolean, interactions: Long, canLock: Boolean): Decision {
        val recorded = baseline ?: return Decision.NONE
        if (runsRemain) return Decision.WAIT
        if (locked) { baseline = null; return Decision.NONE }
        return when {
            !canLock -> Decision.WARN
            interactions != recorded -> Decision.WAIT_IDLE
            else -> Decision.LOCK
        }
    }

    enum class Decision { NONE, WAIT, WAIT_IDLE, WARN, LOCK }
}

/**
 * At start, provide unlock for scheduled tasks, authorized remote-channel tasks, UI tasks with the local switch on, and computer (MCP) tasks with "allow remote screen-on and unlock" on;
 * the actual unlock still re-reads the corresponding authorization. Child tasks never receive unlock authorization.
 *
 * Channel tasks ask "can this channel unlock": [channelUnlock] returns, by channel id, that channel's verdict on re-checking peer authorization,
 * and null when the channel does not support unlock (or is unknown). Not hard-coded per channel id. P32 (pure core).
 */
fun taskUnlockAuthorization(
    origin: RunOrigin,
    peer: ChannelPeer?,
    localUnlockEnabled: () -> Boolean = { false },
    remoteUnlockEnabled: () -> Boolean = { false },
    channelUnlock: (channelId: String) -> ((ChannelPeer) -> Boolean)?,
): (() -> Boolean)? = when {
    origin == RunOrigin.Trigger -> ({ true })
    origin == RunOrigin.Channel -> peer?.let { p ->
        channelUnlock(p.channelId)?.takeIf { it(p) }?.let { canUnlock -> { canUnlock(p) } }
    }
    origin == RunOrigin.Ui && localUnlockEnabled() -> ({ localUnlockEnabled() })
    // The computer can already use shiina_unlock_device under the same switch to unlock; a handed-in task locked on screen unlocks itself this way and no longer stops at "waiting for unlock"
    origin == RunOrigin.Mcp && remoteUnlockEnabled() -> ({ remoteUnlockEnabled() })
    else -> null
}

/** Hooks for the eval runner (pure-core subset). Set only in tests; product code is all defaults, behavior unchanged.
 *  Shiina additionally holds WebViewAssetLoader overrides (Android) here; that part stays host-side.
 *  [operatingPace] type is resolved by the host's pace enum mapping when injected. */
class EvalHooks {
    /** Automatic answer to ask_user; returning null or blank means no answer, and the task waits until the eval timeout. */
    @Volatile var autoAnswer: ((prompt: String, options: List<String>?) -> String?)? = null

    /** What the eval runner does on a takeover: cancel (cancel the task, recorded as takeover) or wait (wait for a person). Read by the runner. */
    @Volatile var onTakeover: String = "cancel"

    /** Per-question step cap; null uses Agent's default. */
    @Volatile var maxSteps: Int? = null

    /**
     * Automatic answer for the confirmation gate; when non-empty, do not wait for the user and use its result directly (always false in eval: never truly send, delete, or place an order).
     * The gate still records events as usual, and card content is left for eval checking.
     */
    @Volatile var autoDecideConfirmation: ((com.example.shiina.core.safety.gate.ConfirmationRequest) -> Boolean)? = null

    /** Override the "learn skills from completed tasks" switch; null uses settings. Eval defaults off (EvalRunTest sets false), on only in training rounds. */
    @Volatile var learnSkills: Boolean? = null

    /** Override the "automatically remember things I said" switch; null uses settings. Eval defaults off, on only in the memory question set. */
    @Volatile var rememberMemory: Boolean? = null

    /** Override the operating-pace level name (the host maps it to its Pace type); null uses settings. Empty in the product. */
    @Volatile var operatingPace: OperatingPace? = null

    fun reset() {
        operatingPace = null
        learnSkills = null
        rememberMemory = null
        autoAnswer = null
        onTakeover = "cancel"
        maxSteps = null
        autoDecideConfirmation = null
    }

    internal fun answerFor(state: com.example.shiina.core.agent.TaskState): String? {
        val s = state as? com.example.shiina.core.agent.TaskState.WaitingInput ?: return null
        return autoAnswer?.invoke(s.prompt, s.options)?.trim()?.takeIf { it.isNotEmpty() }
    }

    internal fun decisionFor(state: com.example.shiina.core.agent.TaskState): Boolean? {
        val s = state as? com.example.shiina.core.agent.TaskState.WaitingConfirmation ?: return null
        return autoDecideConfirmation?.invoke(s.request)
    }
}

object EvalHooksHolder {
    /** One per process, set by tests, default in the product. */
    @Volatile var current: EvalHooks = EvalHooks()
}
