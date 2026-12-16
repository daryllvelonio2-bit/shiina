package com.example.shiina.core.cap.phone

/**
 * Which pace set an app actually runs under in a task: the resolved result of the global "operation pace" tier and per-app overrides in settings
 * (see [OperatingPace] and the per-app list in app settings). Separate from the two-state [com.example.shiina.core.screen.uistate.PlacePace] in app knowledge,
 * which only says "this app limits browsing speed" ([AppTempo.CAREFUL]) and has no "fast" -- fast comes from user settings.
 */
enum class AppTempo {
    /** Fast: no dwell between actions in this app, typing writes in one shot, no screen cap. */
    FAST,
    /** Standard: dwell briefly on the same screen, a bit longer on screen change, typing in chunks. */
    NORMAL,
    /** Human / browsing-capped: dwell longer, read by character count, type slower. */
    CAREFUL;

    companion object {
        /** The pace value in the app-knowledge header (`careful`; absent or unrecognized means [NORMAL]). */
        fun of(value: String?): AppTempo = if (value == "careful") CAREFUL else NORMAL
    }
}
