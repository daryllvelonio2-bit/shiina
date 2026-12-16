package com.example.shiina.core.agent

import com.example.shiina.core.screen.user.UserScreenMessage

/**
 * Whether one run may be learned from as "done": drafting personal skills and app knowledge, recording experience routes with success counting,
 * and promoting trial skills and app knowledge to formal all ask only here.
 *
 * It looks at the outcome judged after delivering the answer ([OutcomeJudge]), not the final review: an answer was delivered ([TaskState.Succeeded]), the outcome is [RunOutcome.Done],
 * and no values remained mismatched after one send-back; when review ran ([TaskState.Succeeded.reviewed]) it must also have verified - ran-but-failed still blocks, never-ran does not.
 */
object LearnGate {
    fun done(end: TaskState, outcome: RunOutcome): Boolean =
        end is TaskState.Succeeded && outcome == RunOutcome.Done && end.unconfirmed.isEmpty() && !end.doubtful

    /**
     * Whether to record this run as an experience route: routes on, succeeded ([done]), and has a run id (routes come from persisted events).
     * Goals carrying a user screen are not recorded: the meaning is on the screen, and a text-based route would not match next time.
     */
    fun shouldSaveRoute(routesOn: Boolean, end: TaskState, outcome: RunOutcome, runId: String?, goal: String): Boolean =
        routesOn && done(end, outcome) && runId != null && !UserScreenMessage.has(goal)
}
