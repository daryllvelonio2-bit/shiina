package com.example.shiina.core.agent

/**
 * Per-session manual context window: what a user picked for one chat, in
 * tokens. Null means Auto (the model's own declared window). Values are
 * clamped to [MAX_TOKENS] so a stored or typed value can never ask the loop
 * to plan around more than 500k.
 */
object SessionContextWindow {
    const val MAX_TOKENS = 500_000

    /** Clamp a user/stored pick into range; null/blank picks stay Auto. */
    fun clampOverride(tokens: Int?): Int? =
        tokens?.takeIf { it > 0 }?.coerceAtMost(MAX_TOKENS)

    /**
     * The window the loop should plan around for a model that declares
     * [modelWindow] tokens (0 = unknown): the session override when set,
     * else the model's own window. An override set above the model's
     * declared window is honored as asked — the provider still enforces
     * its real limit, and [ModelCaller] already recovers from a
     * context-too-long reply by compacting harder and resending.
     */
    fun effective(modelWindow: Int, override: Int?): Int =
        clampOverride(override) ?: modelWindow.coerceAtLeast(0)
}
