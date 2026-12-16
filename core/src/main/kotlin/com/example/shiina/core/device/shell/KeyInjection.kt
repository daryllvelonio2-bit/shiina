package com.example.shiina.core.device.shell

/**
 * Result of the built-in helper injecting keys (back, delete, Ctrl+A/V, keyboard typing), reported to Shiina via `IShiinaShell.keyInjectState` (#1107).
 * Injecting keys under a shell identity needs `INJECT_EVENTS`; some systems have a separate safety switch in developer options (such as "USB debugging (Security settings)"),
 * and with it off the shell lacks that permission, so injection is always rejected by the system with SecurityException. Taps and scrolls go through accessibility gestures first and are unaffected,
 * so only keys fail; they must be recognized separately and the user told where to turn it on.
 */
object KeyInjection {
    /** No keys injected yet, and no permission problem found. */
    const val UNKNOWN = 0
    /** The most recent key injection was delivered successfully. */
    const val OK = 1
    /** The most recent key injection was rejected by the system for lack of permission. */
    const val DENIED = 2
    /** No keys injected yet, but the helper was found to lack INJECT_EVENTS (injection will most likely be rejected). */
    const val NOT_GRANTED = 3

    /**
     * M30 — the vendor switch to flip when injection is refused: most vendors gate key injection
     * behind a separate developer-options security switch, commonly named "USB debugging
     * (Security settings)" (MIUI/HyperOS wording; some skins say "Install via USB" or similar).
     * Flipping it grants the shell the INJECT_EVENTS permission; the helper must be restarted
     * afterwards for the permission to reach it.
     */
    const val VENDOR_SWITCH = "USB debugging (Security settings)"

    /** The remedy shown to the user, naming the vendor switch to flip. */
    const val VENDOR_FIX = "In Developer options, turn on \"$VENDOR_SWITCH\" (the vendor security switch that lets the debugging helper simulate input), then restart the phone-control helper."

    /** That line in "Copy diagnostics"; [state] null means the helper is not connected or cannot be asked. */
    fun diagnostics(state: Int?): String = when (state) {
        null -> "unknown (helper not connected)"
        OK -> "ok"
        DENIED -> "DENIED by Android (helper lacks INJECT_EVENTS; the vendor security switch \"$VENDOR_SWITCH\" in Developer options is off)"
        NOT_GRANTED -> "not tried yet; helper lacks INJECT_EVENTS (key presses will likely be refused; turn on \"$VENDOR_SWITCH\" in Developer options)"
        else -> "not tried yet"
    }
}
