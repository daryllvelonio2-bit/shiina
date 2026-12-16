package com.example.shiina.core.model

data class Capabilities(
    val toolCalls: Boolean,
    val vision: Boolean,
    val contextTokens: Int,
    val reasoning: Boolean,
    /**
     * Accuracy at locating by sight (boxing an element on a screenshot) is verified. For unverified models, a point from find_visually is only handed over when corroborated another way.
     */
    val groundingVerified: Boolean = false,
    /** How the server reuses an identical prompt prefix (saving money and time); the adapter decides from it whether to mark caching in the request. */
    val promptCaching: PromptCaching = PromptCaching.Implicit,
    /** The provider's stated per-request image limit; never guessed when unknown. */
    val maxImages: Int = Int.MAX_VALUE,
    /** Optional local compaction trigger, counted in tokens over the whole request. */
    val compactionTriggerTokens: Int? = null,
    /** Compaction trigger by round trips: fold when live tool round trips exceed keepRecent + this value (null = not by rounds, by size only). */
    val compactionEveryRounds: Int? = null,
    /**
     * The most tokens this model can reply with at once (the built-in model facts' `limit.output`, see [ModelFacts]); null means unknown.
     * Adapters and the context reservation both go through [OutputLimit] and never read it directly.
     */
    val maxOutputTokens: Int? = null,
)

/**
 * [Implicit]: the server automatically reuses an identical prefix; nothing is marked in the request. [Explicit]: messages must mark how far to cache (cache_control),
 * and nothing is reused when unmarked. [None]: never reused.
 */
enum class PromptCaching(val wire: String) {
    Implicit("implicit"), Explicit("explicit"), None("none");

    companion object {
        fun of(wire: String?): PromptCaching = entries.firstOrNull { it.wire == wire } ?: Implicit
    }
}

enum class ModelRole { Main, Vision, Light }
