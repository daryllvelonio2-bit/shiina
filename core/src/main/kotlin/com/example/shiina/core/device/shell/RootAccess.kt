package com.example.shiina.core.device.shell

/**
 * su's answer on a rooted phone. [Granted]: agreed, and ran the command as the requested identity; [Denied]: refused (or su exited without running the command);
 * [NoAnswer]: still silent at the deadline (nobody tapped the authorization dialog, or the root manager hung); [WrongUid]: agreed, but could not switch to the requested identity (this su does not support specifying a user).
 */
enum class SuAnswer { Granted, Denied, NoAnswer, WrongUid }

/** Find su and read its answer: judge only by capability (whether the file exists, which uid it runs as), never by which root solution it is. */
object SuProbe {
    /** Common su locations: several in the system PATH, and several where root solutions usually put it. Others in PATH are also searched. */
    val DIRS = listOf("/system/bin", "/system/xbin", "/sbin", "/su/bin", "/system/sbin", "/vendor/bin", "/odm/bin", "/debug_ramdisk")

    /** Full path of the first existing su; null when none. [path] is the PATH environment variable, [exists] whether that file is present (swapped out in tests). */
    fun find(path: String?, exists: (String) -> Boolean): String? =
        (path.orEmpty().split(':').map { it.trim().trimEnd('/') }.filter { it.startsWith("/") } + DIRS)
            .distinct().map { "$it/su" }.firstOrNull(exists)

    private val UID = Regex("""uid=(\d+)""")

    /** The uid in `id` or `id -u` output; null when unreadable. su may print prompt lines before it, so search line by line. */
    fun uid(output: String): Int? =
        UID.find(output)?.groupValues?.get(1)?.toIntOrNull()
            ?: output.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() && it.all(Char::isDigit) }?.toIntOrNull()

    /**
     * Answer after running something like `su ... -c id`. [output] is the output su gave (empty string when it exited with no output at all);
     * [timedOut]: still silent at the deadline; [expectUid]: the requested identity. A wrong read uid counts as [SuAnswer.WrongUid]; an unreadable uid counts as refusal.
     */
    fun answer(output: String, timedOut: Boolean, expectUid: Int): SuAnswer {
        val uid = uid(output)
        return when {
            uid == expectUid -> SuAnswer.Granted
            uid != null -> SuAnswer.WrongUid
            timedOut -> SuAnswer.NoAnswer
            else -> SuAnswer.Denied
        }
    }

    /** Arguments to run a command as root: `su -c <command>` (every su accepts this form; the command is passed to sh verbatim as one argument). */
    fun rootArgs(su: String, command: String): List<String> = listOf(su, "-c", command)

    /**
     * Arguments to run a command as a shell identity (uid 2000): `su 2000 -c <command>`. su's user argument goes before the options,
     * and some su treat everything after -c as the command. An su that cannot switch is seen from the uid it actually ran as (see [answer]).
     */
    fun shellArgs(su: String, command: String): List<String> = listOf(su, HelperHandoff.SHELL_UID.toString(), "-c", command)
}

/**
 * Whether "Auto-start the phone helper with root" is usable right now. [Off]: the user never requested it, or no clear authorization result yet;
 * [Ready]: the user requested it, su exists, and su has confirmed it can switch to a shell identity; everything else is unusable after authorization, each with its own line for the user.
 * [Gone] no su on the phone any more; [Denied] su refused; [NoAnswer] su never answered; [NoShellUid] su cannot switch to a shell identity.
 * The latter three require the user to tap Retry before asking su again (never repeatedly pop the authorization dialog).
 */
enum class RootStart {
    Off, Ready, Gone, Denied, NoAnswer, NoShellUid;

    /** Failure reported in the status when enabled but unusable; null for [Off] and [Ready]. */    val failure: BuiltinShellFailure?
        get() = when (this) {
            Off, Ready -> null
            Gone -> BuiltinShellFailure.RootUnavailable
            Denied -> BuiltinShellFailure.RootDenied
            NoAnswer -> BuiltinShellFailure.RootNoAnswer
            NoShellUid -> BuiltinShellFailure.RootNoShellUid
        }

    companion object {
        /** [enabled]: whether the user requested auto-start; [suPresent]: su can be found; [last]: the answer su clearly gave. */
        fun of(enabled: Boolean, suPresent: Boolean, last: SuAnswer?): RootStart = when {
            !enabled || last == null -> Off
            !suPresent -> Gone
            last == SuAnswer.Denied -> Denied
            last == SuAnswer.NoAnswer -> NoAnswer
            last == SuAnswer.WrongUid -> NoShellUid
            else -> Ready
        }
    }
}

/**
 * What the root item in Settings looks like right now (a pure state machine): hidden entirely with no su; [Pending] while asking su,
 * then [Granted] / [Denied] / [NoAnswer] / [NoShellUid] per the answer; [Unknown] when never asked.
 */
enum class RootGrant {
    Unknown, Pending, Granted, Denied, NoAnswer, NoShellUid;

    companion object {
        fun of(answer: SuAnswer?): RootGrant = when (answer) {
            null -> Unknown
            SuAnswer.Granted -> Granted
            SuAnswer.Denied -> Denied
            SuAnswer.NoAnswer -> NoAnswer
            SuAnswer.WrongUid -> NoShellUid
        }
    }
}
