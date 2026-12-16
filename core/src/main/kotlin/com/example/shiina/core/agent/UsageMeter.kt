package com.example.shiina.core.agent

import com.example.shiina.core.model.TokenEstimate
import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Role
import com.example.shiina.core.model.Usage
import kotlin.math.ceil

/**
 * How large the whole next request will be (system prompt + tool definitions + messages, same measure as [ContextLimits]), fixed overhead counted once:
 *
 * - With an anchor (the most recent reply of the same model with real usage): that request's input tokens (reported by the provider, already including its prompt and tool definitions)
 *   + this reply's output that will be sent again (output minus thinking tokens reported separately by the provider; thinking does not grow the context)
 *   + the estimate of later messages + the estimated change in fixed overhead since then (such as a group of tools expanding).
 * - Without an anchor (first step, model switched, just compressed): messages + fixed overhead, all estimated.
 *
 * Every estimate is [TokenEstimate] times one shared calibration ratio [scale] (see [ContextCompressor.scale]).
 */
internal object UsageMeter {
    /** A reply's real usage, and the estimated fixed overhead (unscaled) when that request was sent. */
    data class Anchor(val usage: Usage, val overhead: Int)

    fun of(messages: List<Message>, overhead: Int, scale: Double, anchorOf: (Message) -> Anchor? = { null }): Int {
        val at = messages.indexOfLast { it.role == Role.Assistant && anchorOf(it) != null }
        if (at < 0) return estimate(TokenEstimate.of(messages) + overhead, scale)
        val a = anchorOf(messages[at])!!
        val later = TokenEstimate.of(messages.subList(at + 1, messages.size)) + (overhead - a.overhead)
        return a.usage.inputTokens + resent(a.usage) + estimate(later, scale)
    }

    /** The part of a reply that will be sent again as input next time: output minus separately reported thinking tokens. */
    fun resent(u: Usage): Int = (u.outputTokens - u.reasoningTokens).coerceAtLeast(0)

    fun estimate(tokens: Int, scale: Double): Int = ceil(tokens * scale).toInt()
}
