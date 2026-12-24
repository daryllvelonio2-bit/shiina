package com.example.shiina.core.run

import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * IMP-181 — pure takeover-gesture math shared by the virtual-display
 * viewers (in-app panel, floating pop-out, run-detail takeover). No
 * Android imports: the UI maps its drags onto these helpers and the
 * input ports dispatch the result, so the coordinate scaling, the
 * drag-stroke timing, and the swipe-duration estimate are testable on
 * the JVM.
 */

/** Minimum dispatched swipe duration (ms): the a11y port's own floor. */
const val TAKEOVER_SWIPE_MIN_MS: Long = 50L

/** Maximum dispatched swipe duration (ms): the a11y port's own ceiling. */
const val TAKEOVER_SWIPE_MAX_MS: Long = 5_000L

/** Spacing between retained drag points (ms) when one drag becomes one stroke. */
const val TAKEOVER_DRAG_STEP_MS: Long = 50L

/** Cap on retained drag points per stroke, so a long drag stays one short stroke. */
const val TAKEOVER_MAX_DRAG_POINTS: Int = 64

/** Scale a preview-space point into input pixels, clamped inside the input. */
fun takeoverPoint(
    previewX: Float,
    previewY: Float,
    previewWidth: Float,
    previewHeight: Float,
    inputWidth: Int,
    inputHeight: Int,
): Pair<Int, Int> {
    require(previewWidth > 0f && previewHeight > 0f && inputWidth > 0 && inputHeight > 0) {
        "preview/input sizes must be positive"
    }
    val x = (previewX * inputWidth / previewWidth).roundToInt().coerceIn(0, inputWidth - 1)
    val y = (previewY * inputHeight / previewHeight).roundToInt().coerceIn(0, inputHeight - 1)
    return x to y
}

/** Scale a 0..1 preview fraction into input pixels, clamped inside the input. */
fun takeoverFractionPoint(
    fractionX: Float,
    fractionY: Float,
    inputWidth: Int,
    inputHeight: Int,
): Pair<Int, Int> {
    require(inputWidth > 0 && inputHeight > 0) { "input size must be positive" }
    val x = (fractionX.coerceIn(0f, 1f) * inputWidth).roundToInt().coerceIn(0, inputWidth - 1)
    val y = (fractionY.coerceIn(0f, 1f) * inputHeight).roundToInt().coerceIn(0, inputHeight - 1)
    return x to y
}

/**
 * One drag becomes one stroke: points (preview space) scaled into input
 * pixels, times spaced [stepMs] apart starting at 0. The first retained
 * point anchors the stroke; a single-point or empty drag yields empty
 * arrays, i.e. no stroke to send.
 */
fun takeoverStroke(
    points: List<Pair<Float, Float>>,
    previewWidth: Float,
    previewHeight: Float,
    inputWidth: Int,
    inputHeight: Int,
    stepMs: Long = TAKEOVER_DRAG_STEP_MS,
): Triple<IntArray, IntArray, LongArray> {
    if (points.size < 2) return Triple(IntArray(0), IntArray(0), LongArray(0))
    val xs = IntArray(points.size)
    val ys = IntArray(points.size)
    val times = LongArray(points.size)
    points.forEachIndexed { index, (px, py) ->
        val (x, y) = takeoverPoint(px, py, previewWidth, previewHeight, inputWidth, inputHeight)
        xs[index] = x
        ys[index] = y
        times[index] = index * stepMs
    }
    return Triple(xs, ys, times)
}

/**
 * Velocity-scaled swipe duration: distance / velocity, clamped to the
 * takeover bounds. With no usable velocity, [defaultMs] (itself clamped)
 * is used.
 */
fun takeoverSwipeDurationMs(
    fractionX1: Float,
    fractionY1: Float,
    fractionX2: Float,
    fractionY2: Float,
    inputWidth: Int,
    inputHeight: Int,
    velocityPxPerSec: Float,
    defaultMs: Long,
): Long {
    val distPx = hypot(
        (fractionX2 - fractionX1).toDouble() * inputWidth,
        (fractionY2 - fractionY1).toDouble() * inputHeight,
    )
    val estimated = if (velocityPxPerSec > 1f) {
        (distPx / velocityPxPerSec * 1000.0).toLong()
    } else {
        defaultMs
    }
    return estimated.coerceIn(TAKEOVER_SWIPE_MIN_MS, TAKEOVER_SWIPE_MAX_MS)
}
