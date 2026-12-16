package com.example.shiina.core.learn.skills

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.LearnGate
import com.example.shiina.core.agent.RunOutcome
import com.example.shiina.core.agent.TaskState

@Suppress("EnumEntryName")
/**
 * [verified]: succeeded ([LearnGate]); trial promotes to active on this basis (the stored name carries over, old records still read);
 * [unverified]: judged done but verification did not pass; [unreviewed]: no outcome was judged, so it says nothing about whether the skill works, and does not count toward suspension.
 */
enum class SkillResult { verified, unverified, failed, verifier_rejected, unreviewed }

/**
 * A skill hint under the result card: "Shiina learned a skill: ... - take a look" ([draftId]),
 * "This skill has not been working lately, suspended for now - restore - delete" ([suspended] is the skill name);
 * "A remembered action route was disabled - restore - delete" ([route] is the route id).
 */
@kotlinx.serialization.Serializable
data class SkillNote(val text: String, val draftId: String? = null, val suspended: String? = null, val route: String? = null)

/** Recent use results of personal skills, and automatic suspension (not working during a run leads to suspension). */
object SkillOutcomes {
    const val KEEP = 5
    private const val WINDOW = 3
    private const val BAD_IN_WINDOW = 2
    /** Result-card and verification rejection: followed the skill but verification sent it back, judged as verifier_rejected. */
    const val VERIFIER_REJECTED_MARK = "verification did not pass"

    /**
     * Append one result, keeping only the most recent [KEEP]; may turn into suspension by the rules.
     * Trial and active use the same suspension threshold: suspension only on "followed it but verification sent it back" or "several failures among the recent ones".
     * One [SkillResult.failed] no longer suspends a trial skill directly -- one failure may be a problem elsewhere in the task (steps exhausted, abandoned),
     * which says nothing about the skill itself; wrongful suspension would also attach "not done" to a skill that was never even run (see #569).
     */
    fun record(s: PersonalSkill, r: SkillResult, followed: Boolean): PersonalSkill {
        val outcomes = (s.outcomes + r.name).takeLast(KEEP)
        val suspend = shouldSuspend(outcomes, followed && r == SkillResult.verifier_rejected)
        return s.copy(
            outcomes = outcomes,
            status = when {
                s.status == SkillStatus.trial && r == SkillResult.verified -> SkillStatus.active
                suspend -> SkillStatus.suspended
                else -> s.status
            },
        )
    }

    /** Among the most recent 3 (not counting unverified ones), 2 are not verified, or this time was sent back by verification after following it. */
    fun shouldSuspend(all: List<String>, lastFollowedRejected: Boolean): Boolean {
        val outcomes = all.filter { it != SkillResult.unreviewed.name }
        return lastFollowedRejected || outcomes.takeLast(WINDOW).count { it != SkillResult.verified.name } >= BAD_IN_WINDOW
    }

    /**
     * The result corresponding to a task outcome; cancelled tasks are not recorded (null). [outcome] is the outcome judged after the answer was handed over ([RunOutcome]):
     * an answer honestly saying it was not done, or only partly done, counts as failed; no outcome judged says nothing about the skill, counts as unreviewed;
     * done counts as verified by [LearnGate] (counting runs where verification never ran), and judged done but verification failed counts as unverified;
     * among failures only giving up and exhausted steps count as failed; model errors, environment problems, action-protection stops, process interruptions and exhausted token budgets count as unreviewed.
     */
    fun resultOf(end: TaskState, outcome: RunOutcome): SkillResult? = when (end) {
        is TaskState.Succeeded -> when {
            outcome == RunOutcome.Partial || outcome == RunOutcome.NotPossible -> SkillResult.failed
            // Still mismatched after one send-back: following the skill did not get it right either, same as a previous verification rejection (whether or not an outcome was judged)
            end.unconfirmed.isNotEmpty() -> SkillResult.verifier_rejected
            outcome == RunOutcome.Unknown -> SkillResult.unreviewed
            LearnGate.done(end, outcome) -> SkillResult.verified
            else -> SkillResult.unverified
        }
        is TaskState.Failed -> when {
            VERIFIER_REJECTED_MARK in end.reason -> SkillResult.verifier_rejected
            end.kind == FailKind.GaveUp || end.kind == FailKind.StepLimit -> SkillResult.failed
            // Model error, run-environment problem, action-protection stop, process interruption, token budget or scheduled-task runtime exhausted: unrelated to whether following the skill worked (#569)
            else -> SkillResult.unreviewed
        }
        else -> null
    }
}
