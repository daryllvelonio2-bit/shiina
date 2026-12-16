package com.example.shiina.cap.phone.shell

/**
 * What happens to apps on Shiina's display when a task ends (shell-side rules, no system APIs touched, unit-tested directly).
 *
 * By default an app stays: it moves to the main screen at the back, visible in recents on the page Shiina finished on, and the next time Shiina opens it, it resumes there.
 * One currently audible (playing audio or video) closes by default, so it cannot suddenly sound when the task ends and muting is restored. Marks the model made from the user's words ([keep] / [close])
 * outrank the default. Shiina's own pages and non-app pages (launcher, recents, and the like) always close with the display.
 */
object AppsAfterTask {
    /** Why a task stays or closes; [wire] goes into the result and the run record. */
    enum class Why(val wire: String) {
        /** Marked by the model. */
        Marked("marked"),
        /** Audible right now. */
        Playing("playing"),
        /** Audibility unreadable, but Shiina is muting it: restoring unmute might suddenly make it sound, so count it as audible. */
        PlaybackUnknown("playback_unknown"),
        /** Default: keep. */
        Default("default"),
        /** One of Shiina's own pages. */
        Own("shiina"),
        /** Not a normal app page. */
        NotApp("not_app"),
        /** This system cannot move tasks, so close with the display as before. */
        MoveUnsupported("move_not_supported"),
        /** Still visible after moving to the main screen and waiting out the timeout: it must not stay in front of the user, so move it back to Shiina's display and close it with that display. */
        StillInFront("still_in_front"),
    }

    /**
     * A task on a display: [keys] is the key derived from its top activity's package (see [keyOf]); [playing] is null when unreadable,
     * [muted] says Shiina is currently muting it (restored at teardown).
     */
    data class Task(val id: Int, val keys: List<String>, val standard: Boolean, val own: Boolean, val playing: Boolean?, val muted: Boolean = false)

    data class Fate(val task: Task, val keep: Boolean, val why: Why) {
        val key: String get() = task.keys.firstOrNull().orEmpty()
    }

    /** Key: the primary user (Shiina's user) is just the package name; another user is package@user, the same spelling as mute records ([AppAudioKey]). */
    fun keyOf(packageName: String, userId: Int, myUser: Int): String =
        AppAudioKey.of(packageName, userId.takeIf { it != myUser && it >= 0 })

    /** Convert a model-marked key to the same spelling: another user of Shiina's user equals the primary one; malformed keys are dropped. */
    fun normalize(keys: Array<String>?, myUser: Int): Set<String> = keys.orEmpty().mapNotNull { k ->
        AppAudioKey.parse(k)?.let { (pkg, user) -> AppAudioKey.of(pkg, user?.takeIf { it != myUser }) }
    }.toSet()

    fun decide(tasks: List<Task>, keep: Set<String>, close: Set<String>): List<Fate> = tasks.map { t ->
        when {
            t.own -> Fate(t, false, Why.Own)
            !t.standard -> Fate(t, false, Why.NotApp)
            t.keys.any { it in close } -> Fate(t, false, Why.Marked)
            t.keys.any { it in keep } -> Fate(t, true, Why.Marked)
            t.playing == true -> Fate(t, false, Why.Playing)
            // Audibility unreadable: an unmuted one stays (if it were sounding it would already sound, and teardown changes nothing); a muted one counts as audible so unmuting cannot make it suddenly sound
            t.playing == null && t.muted -> Fate(t, false, Why.PlaybackUnknown)
            else -> Fate(t, true, Why.Default)
        }
    }

    /**
     * Look again after moving: one not marked keep that has started sounding now closes instead (unmuting would make it sound). Marks of keep stay.
     */
    fun recheck(fate: Fate, playingNow: Boolean?): Fate =
        if (fate.keep && fate.why != Why.Marked && playingNow == true) fate.copy(keep = false, why = Why.Playing) else fate

    /**
     * Uids currently playing in `dumpsys audio`: one line per player, `AudioPlaybackConfiguration piid:.. u/pid:<uid>/<pid> state:started ..`.
     * Null when the output is not recognizable as the audio service's (no playback section); the caller treats it as unreadable.
     */
    fun playingUids(dumpsys: String): Set<Int>? {
        if (!dumpsys.contains(PLAYBACK_SECTION)) return null
        return dumpsys.lineSequence().filter { "AudioPlaybackConfiguration" in it }
            .mapNotNull { PLAYER.find(it) }
            .filter { it.groupValues[2] == "started" }
            .mapNotNull { it.groupValues[1].toIntOrNull() }
            .filter { it >= 0 }
            .toSet()
    }

    /** One closed entry in the result: key: reason. */
    fun closedEntry(f: Fate): String = "${f.key}:${f.why.wire}"

    /**
     * One line of diagnostics: counts only, no package names (diagnostics never say what is installed or was opened).
     * Such as 'kept 1, closed 1 (playing 1)', 'closed 2 (move not supported)', 'none'.
     */
    fun diagnosticsLine(kept: Int, closed: List<String>, note: String?): String {
        if (kept == 0 && closed.isEmpty()) return note?.let { "none ($it)" } ?: "none"
        val reasons = closed.map { it.substringAfterLast(':') }.groupingBy { it }.eachCount()
            .entries.sortedBy { it.key }.joinToString(", ") { "${it.key.replace('_', ' ')} ${it.value}" }
        val parts = listOfNotNull(
            "kept $kept".takeIf { kept > 0 },
            if (closed.isEmpty()) null else "closed ${closed.size}" + (if (reasons.isEmpty()) "" else " ($reasons)"),
        )
        return parts.joinToString(", ") + (note?.let { "; $it" } ?: "")
    }

    // Bundle for finishDisplay
    const val KEY_KEPT = "kept"
    const val KEY_CLOSED = "closed"
    const val KEY_NOTE = "note"

    /** What goes into the note when a task cannot be moved. */
    const val NOTE_MOVE_UNSUPPORTED = "move not supported"
    const val NOTE_PLAYBACK_UNKNOWN = "playback unknown"
    /** A task stayed visible after being moved, so it was not kept. */
    const val NOTE_STILL_IN_FRONT = "still visible on main, closed"
    /** Prefixed with a count: moved over but the hidden state could not be cleared, so it is invisible in recents; next time the same user copy opens, move it back and make up for it. */
    const val NOTE_LEFT_HIDDEN = "left hidden on main"
    /** The main screen's task list could not be read, so kept tasks could not be verified as pushed to the back. */
    const val NOTE_SETTLE_UNKNOWN = "behind check unavailable"

    // AudioPlaybackConfiguration.PLAYER_STATE_STARTED
    const val PLAYER_STATE_STARTED = 2
    private const val PLAYBACK_SECTION = "PlaybackActivityMonitor"
    private val PLAYER = Regex("""u/pid:(-?\d+)/-?\d+\s+state:(\w+)""")
}

/**
 * A task left at the back of the main screen when a task ends ([ShellService.kept]): its key and the moment it was kept ([android.os.SystemClock.elapsedRealtime]).
 */
internal data class KeptTask(val key: String, val keptAt: Long) {
    /**
     * If the user afterwards brought it to the foreground themselves (the system's last-active time [lastActiveTime] is later than when it was kept), it belongs to the user:
     * Shiina opening this app again does not move it, and reopening does not close it. An unreadable last-active time (null) still counts as kept by Shiina.
     */
    fun userTookOver(lastActiveTime: Long?): Boolean = lastActiveTime != null && lastActiveTime > keptAt
}
