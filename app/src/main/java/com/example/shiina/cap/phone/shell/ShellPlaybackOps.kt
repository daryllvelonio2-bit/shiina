package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.VolumeShaper
import com.example.shiina.cap.phone.shell.ShellService.Companion.PER_USER_RANGE
import com.example.shiina.cap.phone.shell.ShellService.Companion.TAG
import com.example.shiina.cap.phone.shell.ShellService.Companion.TASK_INFO

// Helper service: verify muted apps are truly silent; when PLAY_AUDIO cannot block them, layer a mute curve onto their players

private val CONFIG = AudioPlaybackConfiguration::class.java

/**
 * Current players (with mute reasons; see [AudiblePlayback]). Ask the audio service first (uids and mute reasons appear only with MODIFY_AUDIO_ROUTING;
 * getMutedBy exists only from Android 14); when uids are hidden, read `dumpsys audio` instead. Null when neither works.
 */
internal fun ShellService.players(): List<AudiblePlayback.Player>? {
    val viaApi = runCatching {
        val mutedOf = runCatching { CONFIG.getMethod("getMutedBy") }.getOrNull()
        activeConfigs().map { c ->
            AudiblePlayback.Player(c.piid(), clientUid(c), playerState(c) == AppsAfterTask.PLAYER_STATE_STARTED, mutedOf?.invoke(c) as Int?)
        }
    }.onFailure { DiagLog.warn(TAG, "playback configurations unavailable", it) }.getOrNull()
    if (viaApi != null && viaApi.none { it.uid < 0 }) return viaApi
    return sh("dumpsys", "audio").takeIf { it.first == 0 }?.second?.let(AudiblePlayback::parseDumpsys)
}

/** Implementation of [ShellService.audibleApps]: the keys, among [keys] and the apps on Shiina's display [displayId], that are truly audible now. */
internal fun ShellService.audibleKeysOn(displayId: Int, keys: Array<String>?): Array<String>? {
    val uids = AudiblePlayback.audibleUids(players() ?: return null) ?: return null
    val candidates = LinkedHashMap<String, Pair<String, Int>>()
    keys.orEmpty().forEach { k -> AppAudioKey.parse(k)?.let { (pkg, user) -> candidates[k] = pkg to (user ?: myUser) } }
    if (displayId >= 0 && ownDisplay(displayId)) {
        for (t in tasksOn(displayId)) {
            val user = runCatching { TASK_INFO.getField("userId").getInt(t) }.getOrDefault(myUser)
            packagesOf(t).filter { it !in ownPackages }.forEach { pkg -> candidates[AppsAfterTask.keyOf(pkg, user, myUser)] = pkg to user }
        }
    }
    return AudiblePlayback.audibleKeys(uids, candidates) { packagesForUid(it) }.toTypedArray()
}

/**
 * Implementation of [ShellService.silencePlayers]: this app's currently playing players ([user] empty means the primary copy), each layered with a constant-volume-0
 * VolumeShaper (the same route the system uses to duck other apps, unrelated to PLAY_AUDIO; the app's own volume setting is untouched). Layered players are recorded, and [unsilence] removes them.
 */
internal fun ShellService.silenceApp(packageName: String, user: Int?): Boolean {
    val u = user ?: myUser
    val key = AppAudioKey.of(packageName, user)
    var done = 0
    for (c in activeConfigs()) {
        val uid = clientUid(c)
        if (uid < 0 || uid / PER_USER_RANGE != u || playerState(c) != AppsAfterTask.PLAYER_STATE_STARTED) continue
        if (packageName !in packagesForUid(uid)) continue
        if (applyShaper(c, 0f)) {
            synchronized(silencedPlayers) { silencedPlayers.getOrPut(key) { HashSet() } += c.piid() }
            done++
        }
    }
    return done > 0
}

/** Remove this app's layered mute curve (replaced by the same shaper at constant volume 1, i.e. none); untouched when never layered. */
internal fun ShellService.unsilence(packageName: String, user: Int?) {
    val piids = synchronized(silencedPlayers) { silencedPlayers.remove(AppAudioKey.of(packageName, user)) } ?: return
    runCatching { activeConfigs().filter { it.piid() in piids }.forEach { applyShaper(it, 1f) } }
        .onFailure { DiagLog.warn(TAG, "cannot lift player silencing", it) }
}

private fun ShellService.activeConfigs(): List<AudioPlaybackConfiguration> =
    context.getSystemService(AudioManager::class.java).activePlaybackConfigurations

private fun ShellService.packagesForUid(uid: Int): Set<String> =
    runCatching { context.packageManager.getPackagesForUid(uid)?.toSet() }.getOrNull().orEmpty()

private fun clientUid(c: AudioPlaybackConfiguration): Int = CONFIG.getMethod("getClientUid").invoke(c) as Int
private fun playerState(c: AudioPlaybackConfiguration): Int = CONFIG.getMethod("getPlayerState").invoke(c) as Int
private fun AudioPlaybackConfiguration.piid(): Int = CONFIG.getMethod("getPlayerInterfaceId").invoke(this) as Int

/**
 * Layer a constant-[volume] VolumeShaper onto a player via PlayerProxy, fixed at id [SHAPER_ID] (an unclaimed one in the system-reserved range);
 * layering the same id again replaces the previous one. False when the interface is unavailable or the player was released.
 */
private fun applyShaper(c: AudioPlaybackConfiguration, volume: Float): Boolean = runCatching {
    val proxy = CONFIG.getMethod("getPlayerProxy").invoke(c) ?: return false
    val builder = VolumeShaper.Configuration.Builder()
        .setCurve(floatArrayOf(0f, 1f), floatArrayOf(volume, volume))
        .setInterpolatorType(VolumeShaper.Configuration.INTERPOLATOR_TYPE_LINEAR)
        .setDuration(SHAPER_MS)
    VolumeShaper.Configuration.Builder::class.java.getMethod("setId", Int::class.javaPrimitiveType).invoke(builder, SHAPER_ID)
    proxy.javaClass.getMethod("applyVolumeShaper", VolumeShaper.Configuration::class.java, VolumeShaper.Operation::class.java)
        .invoke(proxy, builder.build(), VolumeShaper.Operation.PLAY)
    true
}.onFailure { DiagLog.warn(TAG, "cannot apply volume shaper", it) }.getOrDefault(false)

/** System VolumeShaper ids are 0..15 (1 ducks other apps, 2 fades out, 3 and 4 have uses too); take an unused one. */
private const val SHAPER_ID = 13
private const val SHAPER_MS = 50L
