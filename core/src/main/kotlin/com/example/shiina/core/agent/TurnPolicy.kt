package com.example.shiina.core.agent

import com.example.shiina.core.model.ToolSpec
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.tool.Verb

/** One reminder looped to the model each turn: source tag and body (wrapped into context by [ContextBuilder.notice]). */
internal data class Notice(val source: String, val text: String)

/** Snapshot TurnPolicy looks at: step number, step cap. */
internal data class TurnSnapshot(val step: Int, val maxSteps: Int)

/** Same rule as the base prompt: a needed result missing a needed feature, item or value means cannot-do; only when asked "does it exist", an app search explicitly saying none is the answer. */
internal val ANSWER_OR_FAILURE: String get() = Feedback["answer_or_failure"]

/** Why further operation is forbidden and only the last closing chance is given. */
internal enum class Closeout { StepLimit, Completed, NoNewData }

/**
 * Turn policy: whether to remind first at the start of each step (mid-task self-check), remind or end on an empty (or output-cap-truncated) reply, how to remind when checking did not match,
 * what to say on the last round after steps run out, and which tools to offer. Pure function, looks only at what is passed in.
 * A reply without a call is itself an answer and is not handled here; only empty replies get a reminder, and only once.
 */
internal object TurnPolicy {
    /** Mid-task self-check: remind once at these step-usage shares, give up honestly once everything has been searched. Tasks with too few steps get no reminder. */
    private val PROGRESS_CHECKS = listOf(0.5, 0.75)
    private const val PROGRESS_CHECK_MIN_STEPS = 10
    /** On the last round after steps run out, offer only the give-up tool; write the answer in text. */
    val FINAL_VERBS = setOf(Verb.EndNotDone)

    /** Reminder added before this step is sent to the model; null when there is none. */
    fun beforeStep(s: TurnSnapshot): Notice? {
        if (s.maxSteps < PROGRESS_CHECK_MIN_STEPS) return null
        val used = s.step - 1
        if (PROGRESS_CHECKS.none { (s.maxSteps * it).toInt() == used }) return null
        return Notice(Feedback["progress_source"],
            Feedback.format("progress_check", "used" to used, "max" to s.maxSteps, "answer_or_failure" to ANSWER_OR_FAILURE))
    }

    /**
     * The reply has neither a call nor any words ([truncated]: the words were cut by the output cap, not a complete answer). [already] true means such a reply was just reminded once:
     * do not remind again this time, return null, and the task ends there.
     */
    fun afterEmpty(already: Boolean, truncated: Boolean): Notice? =
        if (already) null else Notice(Feedback["nudge_source"], Feedback[if (truncated) "truncated_reply" else "empty_reply"])

    /**
     * The answer's checking did not match; the reminder when bounced back once: [gaps] are what could not be found in the material read, [objections] are the checker model's reasons it was not done, stated separately.
     */
    fun unconfirmed(gaps: List<String>, objections: List<String> = emptyList()): Notice {
        val findings = listOfNotNull(
            gaps.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_gaps", "items" to it.joinToString("\n") { g -> "- $g" }) },
            objections.takeIf { it.isNotEmpty() }?.let { Feedback.format("unconfirmed_objection", "reasons" to it.joinToString("\n") { o -> "- $o" }) },
        ).joinToString("\n")
        return Notice(Feedback["unconfirmed_source"], Feedback.format("unconfirmed_nudge", "findings" to findings))
    }

    /** The answer body's language is not the user's ([m] the two families, see [ReplyLanguage]): bounce back once and rewrite the whole passage in the user's language. */
    fun language(m: ReplyLanguage.Mismatch): Notice =
        Notice(Feedback["language_source"], Feedback.format("language_nudge", "answer" to m.answer.display, "user" to m.user.display))

    /** A call to [tool] leaked into the reply body (see [LeakedToolCall]): bounce back once, re-call through the tool interface, or answer in text. */
    fun leakedToolCall(tool: String): Notice =
        Notice(Feedback["leaked_call_source"], Feedback.format("leaked_call_nudge", "tool" to tool))

    /** The user approved, or answered ([what]), then did nothing and was about to hand in an answer: remind once to do as agreed, or say clearly why not. */
    fun followUp(what: String): Notice = Notice(Feedback["followup_source"], Feedback.format("followup_nudge", "what" to what))

    /** Reminder before the last round when steps are used up. */
    fun finalTurn(): Notice = Notice(Feedback["final_source"], Feedback["final_turn"])

    /** Closing after completion or consecutive no-new-data: no more operation tools, but a result may still be handed in or partial completion honestly reported. */
    fun closeout(reason: Closeout, progress: RunProgress.Task? = null): Notice {
        val confirmed = progress?.display?.takeIf { it.isNotBlank() }?.let { "\nLatest confirmed progress: $it" }.orEmpty()
        return when (reason) {
            Closeout.StepLimit -> finalTurn()
            Closeout.Completed -> Notice(Feedback["closeout_source"], Feedback.format("completed_closeout", "progress" to confirmed))
            Closeout.NoNewData -> Notice(Feedback["closeout_source"],
                Feedback.format("no_new_data_closeout", "count" to NewDataTracker.LIMIT, "progress" to confirmed))
        }
    }

    /** Tools for the last round: only give up; if done, answer directly in text. */
    fun finalTools(specs: List<ToolSpec>, verbOf: (String) -> Verb?): List<ToolSpec> = specs.filter { verbOf(it.name) in FINAL_VERBS }
}
