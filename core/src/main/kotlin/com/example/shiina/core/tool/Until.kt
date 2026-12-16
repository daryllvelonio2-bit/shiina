package com.example.shiina.core.tool

/**
 * The state to wait for after one step of a batch of actions finishes and before the next step; when several items are given they must all hold at once. The code only compares literally and does not understand meaning:
 * [appears] some element name on screen contains this text; [gone] no element on screen contains this text any more; [place] the foreground App package name (phone) or page address / site (web) contains this text;
 * [stable] the UI has stopped changing. Waits at most [timeoutMs].
 */
data class Until(
    val appears: String? = null,
    val gone: String? = null,
    val place: String? = null,
    val stable: Boolean = false,
    val timeoutMs: Long = DEFAULT_MS,
) {
    companion object {
        const val DEFAULT_MS = 8_000L
        const val MAX_MS = 20_000L
    }
}

/**
 * Outcome of the wait: [met] the condition held; when it did not, [stopped] explains why waiting stopped - [TIMEOUT] the deadline was reached, or something unexpected seen ahead of time:
 * [POPUP] the same App gained a window (popup) or the page popped a dialog, [SYSTEM_DIALOG] a window from another package came to cover the screen (permission, system dialog),
 * [APP_SWITCHED] the foreground became a different App, [NEW_MESSAGE] the user interjected. [waitedMs] is how long it waited.
 */
data class UntilOutcome(val met: Boolean, val stopped: String?, val waitedMs: Long) {
    companion object {
        const val TIMEOUT = "timeout"
        const val POPUP = "popup"
        const val SYSTEM_DIALOG = "system_dialog"
        const val APP_SWITCHED = "app_switched"
        const val NEW_MESSAGE = "new_message"
    }
}
