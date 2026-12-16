package com.example.shiina.core.model

/**
 * How many tokens one reply may use at most: the reply limits of all four chat adapters and the context reservation for output ([com.example.shiina.core.agent.ContextLimits])
 * all take the same number from here, and main tasks plus side calls (intent judging, outcome judging, summaries...) use the same adapters, hence the same number.
 *
 * - Uses the limit stated in the model facts ([Capabilities.maxOutputTokens]) when there is one; [DEFAULT] when unknown.
 * - Never above [CAP], nor above a quarter of the context window: a larger reply limit leaves less room for input (most servers require input + reply limit <= window),
 *   and [CAP] already suffices to write a whole file or store a small app in one reply; with thinking on, thinking also counts against this quota.
 *
 * Protocols that must carry a number (Anthropic's `max_tokens` is required) use [of]; endpoints that may omit it (Chat Completions, generateContent, Responses)
 * send it via [known] only when the facts state a limit, otherwise leaving the server default, so a model's cap is never exceeded into a rejection.
 */
object OutputLimit {
    /** Reply limit when the model's limit is unknown: mainstream models' limits are all at least this (the old 4096 truncated large-parameter tool calls such as file writes). */
    const val DEFAULT = 32_000

    /** Cap on the reply limit: no facts-stated limit exceeds it, so too much window is never reserved for output. */
    const val CAP = 64_000

    /** Reply limit when the facts state one (bounded by [CAP] and a quarter of the window); null when unknown. */
    fun known(caps: Capabilities): Int? = known(caps.contextTokens, caps.maxOutputTokens)

    /** Reply limit when a number must be given: [known], or [DEFAULT] when unknown (likewise bounded to a quarter of the window). */
    fun of(caps: Capabilities): Int = of(caps.contextTokens, caps.maxOutputTokens)

    fun known(window: Int, maxOutput: Int?): Int? = maxOutput?.takeIf { it > 0 }?.let { clamp(it, window) }

    fun of(window: Int, maxOutput: Int?): Int = known(window, maxOutput) ?: clamp(DEFAULT, window)

    private fun clamp(tokens: Int, window: Int): Int {
        val capped = minOf(tokens, CAP)
        return if (window > 0) minOf(capped, window / 4) else capped
    }
}
