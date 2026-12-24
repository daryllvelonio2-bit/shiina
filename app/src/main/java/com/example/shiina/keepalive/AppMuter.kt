package com.example.shiina.keepalive

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Process
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.cap.phone.shell.AppAudioKey
import com.example.shiina.shell.IShiinaShell
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * P32 — the mute/restore/silence port [AppMuter] drives, one key
 * (`package` or `package@user`, see [AppAudioKey]) at a time.
 *
 * Shiina's app-side AudioMute additionally recorded each app's prior
 * PLAY_AUDIO mode in its own persisted marker store, because its shell
 * helper process could die mid-task. Shiina's helper already keeps that
 * ledger shell-side (`cap/phone/shell/AudioMuteLedger`, persisted file,
 * restored on helper start), so this port delegates straight to it: the
 * helper records the prior mode on first mute and writes it back on
 * unmute. [restore]'s `force` is accepted for the Shiina-shaped call
 * surface; the shell ledger is process-wide, so a restore always writes
 * the recorded prior mode back (there is no per-task ledger to defer to).
 */
interface AudioMutePort {
    fun mute(key: String): Boolean
    fun restore(key: String, force: Boolean = false): Boolean

    /** Second line when PLAY_AUDIO did not silence the app: zero-volume players (shell-side). */
    fun silence(key: String): Boolean
}

/**
 * [AudioMutePort] over the phone helper Binder ([IShiinaShell], obtained
 * live per call so a reconnected helper is always the current one).
 * Every call fails closed (false) with no helper: mute nothing, restore
 * nothing claimed.
 */
class ShellAudioMute(private val shell: () -> IShiinaShell?) : AudioMutePort {

    override fun mute(key: String): Boolean {
        val (pkg, user) = AppAudioKey.parse(key) ?: return false
        val sh = shell() ?: return false
        return runCatching {
            if (user == null) sh.setAudioMuted(pkg, true)
            else sh.setAudioMutedInUser(pkg, user, true)
        }.getOrDefault(false)
    }

    override fun restore(key: String, force: Boolean): Boolean {
        val (pkg, user) = AppAudioKey.parse(key) ?: return false
        val sh = shell() ?: return false
        return runCatching {
            if (user == null) sh.setAudioMuted(pkg, false)
            else sh.setAudioMutedInUser(pkg, user, false)
        }.getOrDefault(false)
    }

    override fun silence(key: String): Boolean {
        val (pkg, user) = AppAudioKey.parse(key) ?: return false
        val sh = shell() ?: return false
        // silencePlayers takes a concrete user id; the original copy = this app's own user.
        val userId = user ?: Process.myUid() / PER_USER_RANGE
        return runCatching { sh.silencePlayers(pkg, userId) }.getOrDefault(false)
    }

    companion object {
        /** Android uid per-user range (UserHandle.PER_USER_RANGE). */
        const val PER_USER_RANGE = 100_000
    }
}

/**
 * P32 — task-time app muting policy (Shiina `task/AppMuter.kt`, logic ported;
 * the AudioMute persistence half lives shell-side here, see [AudioMutePort]).
 *
 * Apps on the agent's screen must not make sound during a task:
 * - [beforeOpen]: mute before the launch is issued, so the first seconds
 *   are silent too; a failed pre-mute is retried by [opened].
 * - [opened]: an app appearing on the agent's screen gets muted on first
 *   sight; if that fails (or the user is using it on the main screen),
 *   [failed] records that it may make sound.
 * - [notOpened]: a refused launch restores the pre-muted app at once.
 * - [release]: handed to the user (takeover) — its sound comes back.
 * - [unmute]: the user explicitly restored sound; never auto-muted again
 *   this task. [muteAgain] is its explicit reverse.
 * - [releaseShownOnMain]: a muted app the user can see on the main screen
 *   gets its sound back immediately, whatever the task is doing.
 * - [check]: periodic verification against what the system reports as
 *   actually audible; two consecutive audible checks after muting mean
 *   PLAY_AUDIO did not hold, so the zero-volume-player path ([AudioMutePort.silence])
 *   is tried and the app is then honestly flagged as possibly audible.
 *
 * Never muted: this app itself; system packages with no launcher entry
 * (system UI, choosers, permission dialogs — muting them would take the
 * system's own sounds too); anything the user is visibly using on the
 * main screen (muting is per-package, so it would silence the user too).
 *
 * Shiina note: the accessibility port operates the main screen, where
 * [onMainScreen] is true for the foreground app by construction, so this
 * policy mostly guards background/helper-display apps until the host
 * wires the shell-display path. It never claims silence it did not get:
 * [silenced] only contains keys muted *and* verified not audible.
 */
class AppMuter(
    private val audio: AudioMutePort,
    /** The task-running mute switch; read fresh on every decision. */
    private val enabled: () -> Boolean,
    /** Whether this package may be muted at all (never self / bare system packages). */
    private val mutable: (packageName: String) -> Boolean,
    /** Whether this package (copy [user], null = the main copy) is visible on the main screen now.
     *
     * Tri-state: `null` means unknown (no helper / read failed). Unknown is
     * neither "visible" (skip + warn) nor "hidden" (attempt mute): callers
     * skip silently — no mute attempt, no `failed` note. The audit found
     * the old boolean default `true` both skipped every mute AND reached
     * `opened()`'s failure branch, logging `app_mute_failed` for apps that
     * were never attempted (10 diag hits, 2026-12-20 audit).
     */
    private val onMainScreen: (packageName: String, user: Int?) -> Boolean?,
    /** Should have been muted but was not: the task progress notes it may make sound. */
    private val failed: (packageName: String) -> Unit,
    /** Keys on [displayId] actually audible right now; null when the system cannot say. */
    private val audible: (displayId: Int, keys: Set<String>) -> Set<String>? = { _, _ -> null },
) {
    /** Keys muted this task and not yet restored. */
    private val muted = HashSet<String>()

    /** Pre-muted before a launch that has not been seen to open yet. */
    private val early = HashSet<String>()

    /** Keys the user explicitly unmuted this task; never auto-muted again. */
    private val unmuted = HashSet<String>()

    /** Keys the user explicitly re-muted; shown on the main screen does not release them. */
    private val forced = HashSet<String>()

    /** Keys audible at the previous [check] (two-in-a-row rule). */
    private var heardBefore: Set<String> = emptySet()

    /** Keys muted but verified still audible twice: PLAY_AUDIO did not hold. */
    private val loud = HashSet<String>()

    /** Keys already put on the zero-volume-player path. */
    private val shaped = HashSet<String>()

    /** Keys already reported via [failed] by [check], so checks do not repeat the note. */
    private val warned = HashSet<String>()

    private val _silenced = MutableStateFlow<Set<String>>(emptySet())

    /** Keys truly silent now (muted and not verified audible); the sound toggle reads this. */
    val silenced: StateFlow<Set<String>> = _silenced.asStateFlow()

    private val _userUnmuted = MutableStateFlow<Set<String>>(emptySet())

    /** Keys the user explicitly unmuted and has not re-muted this task. */
    val userUnmuted: StateFlow<Set<String>> = _userUnmuted.asStateFlow()

    @Synchronized
    fun beforeOpen(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        if (key in muted || key in unmuted || !wanted(packageName)) return
        // null = unknown (no helper): skip silently, no attempt, no warning.
        if (onMainScreen(packageName, user) != false) return
        if (audio.mute(key)) {
            muted += key
            early += key
            publish()
        }
    }

    @Synchronized
    fun opened(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        early -= key
        if (key in muted || key in unmuted || !wanted(packageName)) return
        when (onMainScreen(packageName, user)) {
            // Unknown: never attempted, never warned about.
            null -> return
            // The user is using it on the main screen: do not mute, say so honestly.
            true -> {
                failed(packageName)
                return
            }
            false -> Unit
        }
        if (!audio.mute(key)) {
            failed(packageName)
            return
        }
        muted += key
        publish()
    }

    @Synchronized
    fun notOpened(packageName: String, user: Int?) {
        val key = AppAudioKey.of(packageName, user)
        if (!early.remove(key)) return
        if (audio.restore(key)) forget(key)
    }

    /** Give one app its sound back (takeover); false keeps it recorded for task-end restore. */
    @Synchronized
    fun release(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        early -= key
        if (!audio.restore(key, force = true)) return false
        forget(key)
        forced -= key
        return true
    }

    /**
     * Muted apps now visible on the main screen get sound back (except
     * explicit re-mutes). IMP-145: the runner watchdog calls this every
     * PLAYBACK_CHECK_MS tick beside [check].
     */
    @Synchronized
    fun releaseShownOnMain() {
        (muted - forced).forEach { key ->
            val (pkg, user) = AppAudioKey.parse(key) ?: return@forEach
            // null (unknown) never releases: only a proven main-screen sighting frees sound.
            if (onMainScreen(pkg, user) == true && audio.restore(key, force = true)) {
                forget(key)
                early -= key
            }
        }
    }

    /** User-explicit unmute: never auto-muted again this task; failure stays retryable. */
    @Synchronized
    fun unmute(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        if (!audio.restore(key, force = true)) return false
        early -= key
        forget(key)
        forced -= key
        unmuted += key
        _userUnmuted.value = unmuted.toSet()
        return true
    }

    /** User-explicit re-mute: bypasses the wanted/main-screen heuristics, back under auto-management. */
    @Synchronized
    fun muteAgain(packageName: String, user: Int?): Boolean {
        val key = AppAudioKey.of(packageName, user)
        if (!audio.mute(key)) return false
        early -= key
        unmuted -= key
        muted += key
        forced += key
        loud -= key
        _userUnmuted.value = unmuted.toSet()
        publish()
        return true
    }

    /**
     * One verification pass (the host calls this every few seconds during a
     * task — wired at ChatLoopRunner's runner watchdog and PhoneScreenPort's
     * muter feed, both PLAYBACK_CHECK_MS apart). The system read happens
     * outside the lock. Two consecutive
     * audible checks count: right after muting, the system may not have
     * recorded the mute reason yet.
     */
    fun check(displayId: Int) {
        val keys = synchronized(this) { if (!enabled() && muted.isEmpty()) return; muted.toSet() }
        val heard = audible(displayId, keys) ?: return
        // Audible apps on this screen that were never muted: mute on first hearing.
        val newcomers = synchronized(this) { heard - muted - heardBefore }
        newcomers.forEach { key -> AppAudioKey.parse(key)?.let { (pkg, user) -> opened(pkg, user) } }
        synchronized(this) {
            val confirmed = HashSet<String>()
            for (key in heard) {
                if (key !in muted) continue
                val pkg = AppAudioKey.parse(key)?.first ?: continue
                val twice = key in heardBefore
                if (twice) confirmed += key
                when {
                    key in shaped -> {
                        audio.silence(key)
                        if (twice) warn(key, pkg)
                    }
                    twice -> {
                        shaped += key
                        if (!audio.silence(key)) warn(key, pkg)
                    }
                }
            }
            loud.clear()
            loud += confirmed
            heardBefore = heard
            publish()
        }
    }

    /** Task-end restore of everything still muted (shell ledger also recovers leftovers on its next start). */
    @Synchronized
    fun restoreAll(): Boolean {
        var all = true
        muted.toList().forEach { key ->
            if (audio.restore(key)) forget(key) else all = false
        }
        early.clear()
        return all && muted.isEmpty()
    }

    private fun warn(key: String, packageName: String) {
        if (warned.add(key)) failed(packageName)
    }

    private fun forget(key: String) {
        muted -= key
        loud -= key
        shaped -= key
        publish()
    }

    private fun publish() {
        _silenced.value = muted - loud
    }

    private fun wanted(packageName: String) = enabled() && mutable(packageName)

    companion object {
        /**
         * Live factory (Shiina PhoneRuntime.appMuter mirror): one helper-backed
         * [ShellAudioMute]; muting is always enabled (Shiina's muteTarget() is
         * the constant true — no Shiina setting gates it), own package and
         * launcher-less system packages are never mutable, main-screen
         * visibility asks the helper and is tri-state: helper `true` →
         * visible (skip, warn via [failed] in `opened`), helper `false` →
         * hidden (attempt mute), helper null / read threw → unknown
         * (`null`: skip silently, no attempt, no warning — logged once per
         * package per [create] call to logcat via [onUnknown]). This kills
         * the old default `true`, which skipped every mute while no helper
         * was connected AND still logged `app_mute_failed` for apps never
         * attempted (10 diag hits in the 2026-12-20 audit).
         */
        fun create(
            context: Context,
            failed: (packageName: String) -> Unit,
            onUnknown: (packageName: String) -> Unit = { pkg ->
                DiagLog.warn(TAG, "mute visibility unknown for $pkg (no helper); skipping mute silently")
            },
        ): AppMuter {
            val app = context.applicationContext
            val shell = { runCatching { PhoneServices.of(app).hub.shell.value }.getOrNull() }
            val pm = app.packageManager
            val own = app.packageName
            val warned = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
            fun system(pkg: String): Boolean = runCatching {
                val flags = pm.getApplicationInfo(pkg, 0).flags
                flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            }.getOrElse { runCatching { shell()?.isSystemPackage(pkg) }.getOrNull() ?: false }
            return AppMuter(
                audio = ShellAudioMute(shell),
                enabled = { true },
                mutable = { pkg ->
                    pkg != own && (runCatching { pm.getLaunchIntentForPackage(pkg) }.getOrNull() != null || !system(pkg))
                },
                onMainScreen = { pkg, user ->
                    val answer = runCatching {
                        shell()?.visibleOnMainScreen(pkg, user ?: Process.myUid() / ShellAudioMute.PER_USER_RANGE)
                    }.getOrNull()
                    if (answer == null) {
                        if (warned.add(pkg)) onUnknown(pkg)
                        null
                    } else {
                        answer
                    }
                },
                failed = failed,
                audible = { displayId, keys ->
                    runCatching { shell()?.audibleApps(displayId, keys.toTypedArray())?.toSet() }.getOrNull()
                },
            )
        }

        private const val TAG = "ShiinaAppMuter"
    }
}
