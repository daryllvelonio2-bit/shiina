package com.example.shiina.core.screen.uistate

/**
 * The result of turning a wheel to a value. [reached] arrived; [value] is the value shown now (null when unreadable), [from] the value shown at the start, [attempts] how many actions were made
 * (typing, one scroll and one drag each count once); [method] is the last method used: text (type directly), actions (accessibility scroll), drag (dragging);
 * [error] is the reason for not arriving (ref_expired, not_a_wheel, unknown_value, at_end, not_moving, not_reached, ...), [hint] the port's supplementary note.
 */
data class WheelOutcome(
    val reached: Boolean,
    val value: String?,
    val from: String?,
    val attempts: Int,
    val method: String,
    val error: String? = null,
    val hint: String? = null,
)
