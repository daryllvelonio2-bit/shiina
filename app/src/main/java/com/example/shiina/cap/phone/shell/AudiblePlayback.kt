package com.example.shiina.cap.phone.shell

/**
 * The rule for 'audible right now' (shell side, no system APIs touched, unit-tested directly).
 *
 * In the system's AudioPlaybackConfiguration, a playing (started) player is not necessarily audible: a player blocked by PLAY_AUDIO is still started,
 * and from Android 14 the system also records what muted it (getMutedBy / `mutedState:` in dumpsys; PLAY_AUDIO blocks via the appOps / opPlayAudio bit).
 * Only playing and muted by nothing counts as truly audible; muted players (PLAY_AUDIO, the app's own volume 0, volume curves, global mute, volume 0) do not count.
 * When the system reports no mute reason (before Android 14) it cannot tell, so always answer 'unknown': never take started as audible, lest an already-muted player be misreported as sounding.
 */
object AudiblePlayback {
    /** A player: [mutedBy] holds MUTED_BY_* bits (0 means not muted), null when the system does not report them. */
    data class Player(val piid: Int, val uid: Int, val started: Boolean, val mutedBy: Int?)

    /** Uids that are audible; null when a playing player exists but its mute reason cannot be read (unknowable). */
    fun audibleUids(players: List<Player>): Set<Int>? {
        val started = players.filter { it.started && it.uid >= 0 }
        if (started.any { it.mutedBy == null }) return null
        return started.filter { it.mutedBy == 0 }.mapTo(HashSet()) { it.uid }
    }

    /**
     * The keys in [candidates] (key to package and user) that are audible now. A uid belongs to some user ([PER_USER_RANGE] span),
     * and if that uid has this package (packages sharing a uid count as one), this copy counts as audible.
     */
    fun audibleKeys(audibleUids: Set<Int>, candidates: Map<String, Pair<String, Int>>, packagesOf: (uid: Int) -> Set<String>): Set<String> {
        if (audibleUids.isEmpty()) return emptySet()
        val owners = audibleUids.associateWith(packagesOf)
        return candidates.filterValues { (pkg, user) ->
            owners.any { (uid, pkgs) -> uid / PER_USER_RANGE == user && pkg in pkgs }
        }.keys
    }

    /**
     * Read players from `dumpsys audio` (the fallback when uids are hidden and the API is unavailable). Lines without `mutedState:` (before Android 14)
     * record a null mute reason. Null when the player section cannot be read.
     */
    fun parseDumpsys(dumpsys: String): List<Player>? {
        if (!dumpsys.contains(PLAYBACK_SECTION)) return null
        return dumpsys.lineSequence().filter { "AudioPlaybackConfiguration" in it }.mapNotNull { line ->
            val m = PLAYER.find(line) ?: return@mapNotNull null
            val uid = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            Player(
                piid = PIID.find(line)?.groupValues?.get(1)?.toIntOrNull() ?: -1,
                uid = uid,
                started = m.groupValues[2] == "started",
                mutedBy = mutedState(line),
            )
        }.toList()
    }

    /** `mutedState:none` -> 0; `mutedState:opPlayAudio clientVolume` (or another reason the system adds) -> nonzero; no such entry -> null. */
    internal fun mutedState(line: String): Int? {
        val at = line.indexOf(MUTED_STATE)
        if (at < 0) return null
        val first = line.substring(at + MUTED_STATE.length).trim().substringBefore(' ')
        return when (first) {
            "" -> null
            "none" -> 0
            else -> 1
        }
    }

    // android.os.UserHandle.PER_USER_RANGE
    const val PER_USER_RANGE = 100_000
    private const val PLAYBACK_SECTION = "PlaybackActivityMonitor"
    private const val MUTED_STATE = "mutedState:"
    private val PLAYER = Regex("""u/pid:(-?\d+)/-?\d+\s+state:(\w+)""")
    private val PIID = Regex("""piid:(-?\d+)""")
}
