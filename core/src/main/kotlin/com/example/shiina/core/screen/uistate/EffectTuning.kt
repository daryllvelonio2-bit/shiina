package com.example.shiina.core.screen.uistate

/**
 * All thresholds for judging action effects, kept in one place. They are initial values to be calibrated against runs recorded on a real device (UI and results around actions),
 * and when changing them, review the samples in ActionEffectTest and FrameDiffTest together. Coordinates are normalized to 0-999.
 */
object EffectTuning {
    // ---- UI structure ----
    /** Clearly changed: at least this many changes... */
    const val MAJOR_MIN = 3
    /** ...and at least this fraction of elements. */
    const val MAJOR_SHARE = 0.10
    /** Text changed in the same input box: centers before and after are at most this far apart. */
    const val NEAR = 50
    /** Recognizing the same input box when reading back: centers at most this far apart. */
    const val SAME_FIELD = 120
    /** When meaningful elements are fewer than this (custom-drawn UI), a large-area frame change also counts as clearly changed. */
    const val FEW_ELEMENTS = 3

    // ---- Frame (corroboration; cells and thresholds in FrameTuning) ----
    /** For coordinate actions, how large an area around the landing point to look at (half-width). */
    const val POINT_REGION = 60

    // ---- Waiting ----
    /** Cap on waiting for the UI to settle before judging the effect, when the port did not wait for the UI during the action. */
    const val SETTLE_MS = 1_500L
    /** When nothing appears changed, wait this long and look again (the UI may update asynchronously). */
    const val RECHECK_MS = 700L
    /** Maximum time for the pre-action look; if there is no time, judge only by port facts. */
    const val PROBE_MS = 1_000L
    /** Maximum extra time spent judging the effect after an action (waiting plus reading the UI); when it runs out, conclude from the facts at hand. */
    const val BUDGET_MS = 2_500L
}
