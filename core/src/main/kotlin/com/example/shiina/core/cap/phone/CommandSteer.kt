package com.example.shiina.core.cap.phone

/**
 * When a shell command does what dedicated tools do (tap, swipe, type, key, open app), the result reminds to switch back: dedicated tools act on Shiina's display,
 * verify their effect afterwards, while shell-sent input is unverified. First time: remind only and still run; in this task after a reminder, commands doing these things are not run,
 * returning only that reminder ([refuses]). Sharing text via shell never runs; point to the share-text tool. Status/settings reads are unaffected.
 *
 * Typing ([Purpose.Type]) is excepted: hidden fields in self-drawn UIs (Flutter/WebView etc.) reject accessibility node actions; only shell `input text`
 * can write; typing is also safest and re-readable for verification, so it may run repeatedly and is never refused for [steered] (#371).
 */
internal object CommandSteer {
    enum class Purpose(val feedbackKey: String) {
        Gesture("system_command.use_tap"), Type("system_command.use_type"), Key("system_command.use_key"), Launch("system_command.use_launch"),
        Share("system_command.use_share"),
    }

    /** This [purpose] command does not run: sharing never runs; others stop after this task's reminder ([steered]) -- typing ([Type]) excepted, allowed repeatedly. */
    fun refuses(purpose: Purpose?, steered: Boolean): Boolean =
        purpose == Purpose.Share || (purpose != null && purpose != Purpose.Type && steered)

    /** Each `input ...` subcommand in the command (optionally preceded by an input source and -d display id). */
    private val INPUT = Regex("""(?:^|[;&|(\s])input\s+(?:(?:touchscreen|touchpad|keyboard|mouse|stylus|trackball|dpad|gamepad|joystick|rotaryencoder|touchnavigation)\s+)?(?:-d\s+\S+\s+)?([a-z]+)""")
    private val LAUNCH = Regex("""(?:^|[;&|(\s])(?:am\s+(?:start|start-activity)\b|cmd\s+activity\s+start(?:-activity)?\b|monkey\s+(?:.*\s)?-p\s)""")
    private val GESTURES = setOf("tap", "swipe", "draganddrop", "motionevent", "press", "roll")
    /** Starts a share: a full action (android.intent.action.SEND) or bare -a SEND. */
    private val SHARE = Regex("""(?:android\.intent\.action\.SEND|-a\s+["']?SEND)(?![A-Za-z_])""")
    /** Shares a file (with STREAM): the share-text tool cannot do it, so count it as a plain launch. */
    private const val STREAM = "android.intent.extra.STREAM"

    /**
     * Which dedicated tool this command imitates; null if none. Typing plus tapping in one command counts as typing (the advice concerns typing);
     * Share-text ranks first: it never runs.
     */
    fun purpose(command: String): Purpose? {
        val subs = INPUT.findAll(command).map { it.groupValues[1] }.toSet()
        val launches = LAUNCH.containsMatchIn(command)
        return when {
            launches && SHARE.containsMatchIn(command) && STREAM !in command -> Purpose.Share
            "text" in subs -> Purpose.Type
            subs.any { it in GESTURES } -> Purpose.Gesture
            subs.any { it == "keyevent" || it == "keycombination" } -> Purpose.Key
            launches -> Purpose.Launch
            else -> null
        }
    }
}
