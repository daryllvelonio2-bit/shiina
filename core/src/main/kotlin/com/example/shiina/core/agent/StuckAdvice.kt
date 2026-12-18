package com.example.shiina.core.agent

import com.example.shiina.core.safety.guard.GuardCode
import com.example.shiina.core.safety.guard.GuardVerdict
import com.example.shiina.core.safety.guard.Severity
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.tool.Verb
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Bookkeeping for stuck warnings: how many "stuck" warnings the guard has issued; how many times each piece of text was successfully typed in each place (app or website). */
internal data class StuckState(val warnings: Int = 0, val typed: Map<String, Int> = emptyMap())

/**
 * Facts an action (a single step, or one sub-step of a batch) hands to the stuck advice: the guard's verdict (repeated action + target, screen unchanged after acting, repeated reads of an unchanged page),
 * the plaintext successfully typed this time ([StuckAdvice.typedText]; null when not typing or it is a password field), and where it happened.
 */
internal data class StuckInput(val verdicts: List<GuardVerdict>, val typed: String?, val place: String?, val progressed: Boolean = false)

/**
 * Advice to the model when stuck (goes in the tool result's advice field): from the second stuck warning on, suggest giving up honestly once everything has been searched;
 * when the same text is typed again in the same place (reworded repeated searches the guard's window cannot see), say how many times it was already typed.
 * Single steps and batch sub-steps share one path. Pure function.
 */
internal object StuckAdvice {
    private val STUCK_CODES = setOf(GuardCode.NoProgress, GuardCode.NoNewState, GuardCode.ReadLoop)

    /** Bookkeeping after the fact and the advice to give (null when there is none). */
    fun next(s: StuckState, input: StuckInput): Pair<StuckState, String?> {
        val warnings = (if (input.progressed) 0 else s.warnings) + input.verdicts.count { it.severity == Severity.Warn && it.code in STUCK_CODES }
        var typed = if (input.progressed) emptyMap() else s.typed
        // Count by "current place + text": searching the same word in another app is not a repeat.
        // Text typed before any place was known sits under the "null" place; the place becoming known is not a place change, so that count folds into the now-known place instead of restarting
        val again = input.typed?.let { t ->
            val key = "${input.place}\u0000$t"
            val unknownKey = "null\u0000$t"
            val n = (typed[key] ?: 0) + (if (key != unknownKey) typed[unknownKey] ?: 0 else 0) + 1
            typed = typed - unknownKey + (key to n)
            if (n >= 2 && input.verdicts.any { it.code in STUCK_CODES })
                Feedback.format("repeated_input_advice", "text" to t, "times" to n, "answer_or_failure" to ANSWER_OR_FAILURE) else null
        }
        val advice = if (warnings >= 2 && input.verdicts.any { it.code in STUCK_CODES })
            Feedback.format("give_up_advice", "answer_or_failure" to ANSWER_OR_FAILURE) else again
        return StuckState(warnings, typed) to advice
    }

    /**
     * The text successfully typed this time (trimmed; empty does not count); null when not typing, when it failed, or when the port did not explicitly say "not a password field":
     * the prompt would carry the original text, and tool results go into the run record.
     */
    fun typedText(verb: Verb?, args: JsonObject, content: JsonObject?): String? {
        if (verb != Verb.TypeText || content?.get("ok") != JsonPrimitive(true) || content["secret"] != JsonPrimitive(false)) return null
        return (args["text"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }
}
