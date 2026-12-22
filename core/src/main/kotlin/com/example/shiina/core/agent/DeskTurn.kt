package com.example.shiina.core.agent

/**
 * Turns the foreground writes into the session (chat and calls via the foreground): what the foreground itself replied, not results produced by background tasks.
 * - [STATUS]: the user said something and the foreground replied (it may also have dispatched a task, recorded in [Turn.deskTasks]);
 * - [REPORT_STATUS]: a background task changed and the foreground gives a one-line report (no user words).
 * Both are normal replies, not "unfinished"; when given to the model they are presented as foreground replies (see [Conversation.context]).
 */
object DeskTurn {
    const val STATUS = "desk"
    const val REPORT_STATUS = "desk_report"
    /** Cross-workspace branch notice (owner card record); UI-only, never model context. */
    const val BRANCH_STATUS = "branch_notice"
    const val BRANCH_PREFIX = "branch:"

    /** Prefix of [Turn.runId] for a foreground turn on the chat page: only used to recognise this turn (matching UI and stored copies), with no corresponding run record. */
    const val RUN_PREFIX = "desk:"

    fun isDesk(t: Turn): Boolean = t.status == STATUS || t.status == REPORT_STATUS

    /** Reason recorded when this foreground turn neither replied nor dispatched ([Turn.note]); null when it replied normally. */
    fun failure(t: Turn): String? = t.note?.takeIf { t.status == STATUS }
}
