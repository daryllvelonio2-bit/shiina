package com.example.shiina.core.run

/**
 * The UI depends only on this run's control entry point; device tests can swap the input port
 * (host implementation, see the takeover/RunDetailPage takeover path in the Shiina app).
 * Core defines only the shape plus the preview-coordinate to real-input-coordinate conversion. P32.
 */
interface ScreenControl {
    val key: String
    val manualControl: ManualControl
    suspend fun beginScreenControl(): Boolean
    suspend fun continueAfterScreenControl()
    suspend fun resizeScreen(width: Int, height: Int): Boolean
    suspend fun touchScreen(width: Int, height: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, swipe: Boolean): Boolean
    /**
     * Long-press at a preview point (Polish P32 decision): the takeover UI
     * keeps long-press by routing through this method instead of losing it
     * to a plain tap. Default delegates to a held touch when the host does
     * not override; hosts with a real long-press port override it.
     */
    suspend fun longPressScreen(width: Int, height: Int, x: Int, y: Int, holdMs: Long): Boolean =
        touchScreen(width, height, x, y, x, y, holdMs, swipe = false)
    suspend fun screenBack(width: Int, height: Int): Boolean
    suspend fun screenText(width: Int, height: Int, text: String): Boolean
}

/** Minimum stationary hold (ms) that counts as a takeover long-press rather than a tap. */
const val LONG_PRESS_TIMEOUT_MS: Long = 500L

/** True when a stationary [durationMs] touch is a long-press, not a tap. */
fun isLongPress(durationMs: Long, longPressTimeoutMs: Long = LONG_PRESS_TIMEOUT_MS): Boolean =
    durationMs >= longPressTimeoutMs

/** The phone preview is scaled; the input port uses full virtual-screen pixels. The web uses the same ratio conversion. */
fun controlPoint(x: Int, y: Int, previewWidth: Int, previewHeight: Int, inputWidth: Int, inputHeight: Int): Pair<Int, Int> {
    require(previewWidth > 0 && previewHeight > 0 && inputWidth > 0 && inputHeight > 0)
    require(x in 0 until previewWidth && y in 0 until previewHeight)
    return (x.toLong() * inputWidth / previewWidth).toInt() to (y.toLong() * inputHeight / previewHeight).toInt()
}
