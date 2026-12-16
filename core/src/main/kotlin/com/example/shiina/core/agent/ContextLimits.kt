package com.example.shiina.core.agent

import com.example.shiina.core.model.OutputLimit

/**
 * The lines on one model's context window. All counted over the **whole request** (system prompt + tool definitions + messages, the same basis as provider-reported input tokens),
 * fixed overhead is not subtracted here; the measuring side ([UsageMeter]) adds it in, counted once. The trigger is computed in [of] only.
 *
 * - [usable]: window minus the output reserve. The reserve is the reply cap in the request ([OutputLimit.of]: the cap stated in model data or the default,
 *   capped at [OutputLimit.CAP], a quarter of the window for small windows); input compressed within [usable] plus the reply cap still fits the window.
 * - [margin]: trigger headroom below [usable] (at most [MARGIN_TOKENS], a quarter of [usable] for small windows); also the post-compaction hysteresis,
 *   so it must grow by at least this much after compacting before compacting again, not every step.
 * - [trigger]: compact once when the current request exceeds it. At least [MIN_TRIGGER_SHARE] of the window, at most [usable].
 * - [target]: one compaction must bring the whole request below it ([AFTER_COMPACTION] of [usable], and at least one [margin] below the trigger).
 */
class ContextLimits private constructor(
    val window: Int, val usable: Int, val trigger: Int, val margin: Int, val target: Int,
    val minTrigger: Int,
) {
    companion object {
        /** Cap on trigger headroom below the usable window. */
        const val MARGIN_TOKENS = 13_000
        /** One compaction must get below this share of the usable window. */
        const val AFTER_COMPACTION = 0.5
        /** Trigger floor (share of window): even a given trigger never drops so low as to compact right at the start. */
        const val MIN_TRIGGER_SHARE = 0.5

        /**
         * [window]: model context length. [triggerOverride]: per-model trigger (whole-request tokens); clamped between the floor and [usable].
         * [maxOutput]: reply cap stated in model data ([com.example.shiina.core.model.Capabilities.maxOutputTokens]), null when unknown.
         */
        fun of(window: Int, triggerOverride: Int? = null, maxOutput: Int? = null): ContextLimits {
            val w = window.coerceAtLeast(0)
            val usable = if (w == 0) 0 else w - OutputLimit.of(w, maxOutput)
            val margin = minOf(MARGIN_TOKENS, usable / 4)
            val floor = minOf((w * MIN_TRIGGER_SHARE).toInt(), usable)
            val trigger = (triggerOverride ?: (usable - margin)).coerceIn(floor, usable)
            val target = minOf((usable * AFTER_COMPACTION).toInt(), trigger - margin).coerceAtLeast(0)
            return ContextLimits(w, usable, trigger, margin, target, floor)
        }
    }
}
