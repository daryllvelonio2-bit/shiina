package com.example.shiina.core.run

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.tool.Verb

@JvmInline value class RunId(val value: String) {
    init { require(value.isNotBlank()) }
    override fun toString(): String = value
}

/** Immutable opening information for one run. Later steps add capabilities, resource budgets, and approval snapshots. */
data class RunSpec(
    val id: RunId,
    val goal: String,
    val threadId: String,
    val priorTurns: List<Turn> = emptyList(),
    val provenance: RunProvenance = RunProvenance(),
    /** null Null means the default capabilities; a child Run may give a strict subset. */
    val capabilities: Set<String>? = null,
    /** A condition-check Run may only read; web navigation is excepted as a preparatory action to obtain the read target. */
    val readOnly: Boolean = false,
    val parent: RunId? = null,
    val stepBudget: Int? = null,
    /** Reported-token budget shared by the main loop, side calls, and child tasks; null means unlimited. */
    val tokenBudget: Long? = null,
    /**
     * IMP-187: per-run cost cap in the run tariff's currency (currently only
     * DeepSeek official, CNY), compared against the high end of the run cost
     * estimate. Null = no cost cap. Meaningless without a tariffed model:
     * uncounted (unpriced) usage never trips it.
     */
    val costBudget: String? = null,
    /** IMP-187: monthly token cap (all purposes) enforced before calls; null = no monthly cap. */
    val monthlyTokenBudget: Long? = null,
    /** IMP-187: monthly tokens already booked before this run (seeded into the run tally). */
    val monthlyTokensBefore: Long = 0,
    /** Child tasks dispatched in parallel by the same batch; the host allocates separate stateful resources for them. */
    val parallelChild: Boolean = false,
    val preauthorizedCallNumber: String? = null,
    /** A data-feed Run manages only this one miniapp: miniapp tools recognize only this id and miniapp_save is not given; null means unlimited. */
    val miniappScope: String? = null,
    /** Which data feed in [miniappScope] this data-feed Run runs for: rows written carry source `feed:<id>` (design draft section 6), the same as rows written directly by notification-class feeds. */
    val miniappFeed: String? = null,
    /**
     * The speaker is not the owner (someone else in a group @ Shiina, the owner did not ask them to use the phone): this turn only chats. No capabilities are installed (phone, browser, sandbox,
     * external services...); of the general tools only those in [GUEST_VERBS] remain; nothing that touches the owner's data (memory, profile card, skills, knowledge, earlier records,
     * notifications, settings, schedules) is given. The host likewise puts none of the owner's memory or profile into the prompt and learns nothing from this turn.
     */
    val guest: Boolean = false,
    /**
     * Persistent-session run (a worker conversation): [priorTurns] is the
     * session's WHOLE transcript and reaches the model untrimmed — no
     * turn-count/token window in the opening, and the prior-turns context
     * piece is exempt from the opening budget. Everything else (memory,
     * knowledge, in-run compaction) behaves as usual. Hosts pass every
     * stored turn; core only guarantees not to cut them. Default false
     * keeps every other run byte-identical.
     */
    val fullHistory: Boolean = false,
    /**
     * IMP-135: optional per-child trace sink. When set, the child's
     * AgentLoop records spans into this [com.example.shiina.core.run.trace.RunTrace]
     * (started by the host under the child's own run id) instead of running
     * untraced. Null = untraced (the default for every non-child run).
     */
    val childTrace: com.example.shiina.core.run.trace.RunTrace? = null,
    /**
     * IMP-187 verify: currency [costBudget] is denominated in (Settings
     * passes "CNY"). The cap only compares against a same-currency
     * estimate; null = legacy any-currency behavior.
     */
    val costBudgetCurrency: String? = null,
) {
    init {
        require(goal.isNotBlank() && threadId.isNotBlank())
        require(tokenBudget == null || tokenBudget > 0)
        require(monthlyTokenBudget == null || monthlyTokenBudget > 0)
        require(costBudget == null || costBudget.toBigDecimalOrNull()?.signum()?.let { it > 0 } == true)
        require(costBudget == null || costBudgetCurrency == null || costBudgetCurrency.isNotBlank())
        require(monthlyTokensBefore >= 0)
    }
}

/** [RunSpec.guest] The general tools still given in a [RunSpec.guest] turn: wait, end unfinished, search the web, read web pages. None touches the owner's data. */
val GUEST_VERBS: Set<Verb> = setOf(
    Verb.Wait, Verb.EndNotDone,
    Verb.WebSearch, Verb.WebFetch,
)

/** Input to the run from this conversation. Cancellation travels the control channel and never waits in the steer queue. */
sealed interface RunInput {
    /**
     * A steer is a supplement: withdraw the pending model request, re-ask appended after existing history (everything done is kept); a tool already executing finishes as usual with its result recorded,
     * and waits that lose nothing when withdrawn end early (see [waitOrSteer]).
     */
    data class Steer(val messageId: String, val text: String) : RunInput
    /** Walks the same path as [Steer] (the old entry point's name). */
    data class Redirect(val messageId: String, val text: String) : RunInput
    data class Answer(val text: String, val askId: String? = null) : RunInput
    data class Confirm(val choice: ConfirmChoice, val askId: String? = null) : RunInput
    data class HandBack(val result: com.example.shiina.core.tool.HandBack, val askId: String? = null) : RunInput
    data object Cancel : RunInput
}

enum class InputReceipt { Accepted, NoPendingInteraction, NextTask, Closed }

sealed interface RunPhase {
    data object Queued : RunPhase
    data object Preparing : RunPhase
    data object Running : RunPhase
    data class WaitingUser(val askId: String? = null) : RunPhase
    data class Parked(val askId: String) : RunPhase
    data class Paused(val reason: String) : RunPhase
    data object Finishing : RunPhase
    data object Aftercare : RunPhase
    data object Ended : RunPhase
    data object Interrupted : RunPhase
}
