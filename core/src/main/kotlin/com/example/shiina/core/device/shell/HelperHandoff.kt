package com.example.shiina.core.device.shell

import com.example.shiina.core.device.adb.AdbConnectPort
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The agreement both sides share when the helper process hands its Binder to Shiina: provider method names and Bundle keys, the helper's process name, the start command,
 * and the checks on Shiina's side before accepting.
 */
object HelperHandoff {
    const val SHELL_UID = 2000
    private const val PER_USER_RANGE = 100_000
    private const val FIRST_APP_UID = 10_000
    private const val LAST_APP_UID = 19_999
    const val METHOD_ATTACH = "attach"
    const val HELPER_CLASS = "com.example.shiina.shell.HelperMain"

    // helper -> Shiina
    const val KEY_NONCE = "nonce"
    const val KEY_BINDER = "binder"
    const val KEY_UID = "uid"
    const val KEY_PID = "pid"
    const val KEY_APK = "apk"
    /** Record of the helper having launched Shiina (see [HelperRestoreReport]); absent when it never launched. */
    const val KEY_RESTORED_AT = "restoredAt"
    const val KEY_RESTORES = "restores"
    const val KEY_GAVE_UP_AT = "restoreGaveUpAt"

    // Shiina -> helper
    const val KEY_ACCEPTED = "accepted"
    const val KEY_NEXT = "next"
    const val KEY_TOKEN = "token"
    const val KEY_REASON = "reason"

    fun authority(packageName: String) = "$packageName.helper"

    /** The helper's process name (app_process's --nice-name); also used to recognize old helper instances. */
    fun processName(packageName: String) = "$packageName:helper"

    /**
     * Command run via adbd's exec: service (adbd runs it with `sh -c`). When the stream closes, adbd kills sh's whole process group,
     * so the helper starts a new session with setsid; sh then `read`s and waits until the App closes the stream after receiving handoff,
     * lest sh exit before setsid takes effect and the helper is killed along with it.
     *
     * The token never enters the command line (peer shell processes can read /proc/<pid>/cmdline): after opening the stream the App writes one [stdinLine],
     * sh reads it into a variable, then hands it to the helper via built-in echo through a pipe; the helper's standard input is that pipe, not adb's stream.
     * [certPin] is the fingerprint of Shiina's signing certificate, not a secret, so it sits in the arguments.
     */
    fun command(apkPath: String, packageName: String, appUid: Int, certPin: String): String =
        "read n; (echo \"\$n\" | CLASSPATH=${quote(apkPath)} setsid app_process /system/bin " +
            "--nice-name=${quote(processName(packageName))} $HELPER_CLASS ${quote(packageName)} $appUid ${quote(certPin)} " +
            ">/dev/null 2>&1 &); read _"

    fun stdinLine(nonce: String): ByteArray = "$nonce\n".toByteArray(Charsets.UTF_8)

    const val ROOT_UID = 0

    /**
     * When the helper runs as root (uid 0) it must drop to shell and restart: Android virtual-display and similar APIs check that "the package belongs to the caller's uid", and root has no package;
     * Shiina's handoff also accepts only shell. Helpers started by wireless debugging while adbd is root, and Shizuku's root-mode UserService, all take this route.
     */
    fun mustDropRoot(uid: Int): Boolean = uid == ROOT_UID

    /**
     * Arguments to start the helper directly without sh (new session; the token still handed over as one standard-input line, CLASSPATH placed in the environment by the caller).
     * If what starts is still root, the helper entry drops to shell and starts once more itself (see [mustDropRoot]).
     */
    fun helperArgs(packageName: String, appUid: Int, certPin: String): List<String> =
        listOf("setsid", "app_process", "/system/bin", "--nice-name=${processName(packageName)}", HELPER_CLASS, packageName, appUid.toString(), certPin)

    /**
     * Command handed to `su 2000 -c` when starting the helper via su: print one `id -u` line first; the App writes the token only after reading 2000 (su agreed and switched to a shell identity);
     * afterwards as with [command] (token via standard input, the App closes the stream after handoff). When su did not agree there is no line at all, and the token is never written out.
     */
    fun rootCommand(apkPath: String, packageName: String, appUid: Int, certPin: String): String =
        "id -u; " + command(apkPath, packageName, appUid, certPin)

    /** Filename of the "Start from computer" script, in the App's external files directory (the computer reads it over USB debugging under a shell identity). */
    const val USB_SCRIPT = "usb-start.sh"

    /** The main user's external storage is also /sdcard inside shell; user-facing commands use this short form. Other users keep their real paths. */
    private const val PRIMARY_STORAGE = "/storage/emulated/0/"

    /**
     * The command the computer runs. [scriptPath] is the script's real path on the phone.
     * First `adb tcpip` opens this machine's adb port (open until the next reboot; an adbd restart carries away a running helper), then starts the helper after adbd returns;
     * once the helper is up, Shiina makes this port accept its key, so afterwards Shiina can restart the helper itself via it when the helper stops or Shiina updates.
     * When `adb tcpip` returns, adbd usually has not restarted yet, `wait-for-device` passes immediately and the next command collides with "closed": pause 3 seconds first
     * (bash, zsh and PowerShell all accept `sleep 3`). `adb tcpip` failing does not block either: joined with a semicolon, the helper still starts.
     */
    fun usbCommand(scriptPath: String): String =
        "adb tcpip ${AdbConnectPort.TCPIP_PORT}; sleep 3; adb wait-for-device; " + usbScriptCommand(scriptPath)

    /** Just the segment that starts the helper without touching the local port (also used for the script's "run it again" hint). */
    fun usbScriptCommand(scriptPath: String): String =
        "adb shell sh " + (if (scriptPath.startsWith(PRIMARY_STORAGE)) "/sdcard/" + scriptPath.removePrefix(PRIMARY_STORAGE) else scriptPath)

    /**
     * Start script the computer runs over USB debugging: starts the same helper with the same arguments as [command], with the token replaced by [nonce] (written into the script; see [HandoffNonces.usbNonce]).
     * When the adb shell session ends (command finished, cable unplugged), adbd kills its whole process group: the helper uses nohup to ignore hangup, then setsid for a new session, started in a background subshell
     * (once the subshell exits it is reparented to init), with standard output and errors discarded, no longer attached to adb's stream; the script then waits a while for setsid to take effect,
     * and if the helper process is still there says "Starting", otherwise (most likely an expired token or Shiina does not accept it) asks the user to open Shiina and run it again.
     * Most phones keep working after unplugging when started this way; some systems stop the helper on unplug, in which case replugging the data cable and running this command again restores it; the script does not guarantee survival after unplugging.
     * Only commands present in stock Android sh and toybox. When not a shell identity (not run via adb) it does not start: Shiina accepts helpers only from shell.
     */
    fun usbScript(apkPath: String, packageName: String, appUid: Int, certPin: String, nonce: String, scriptPath: String): String {
        val name = quote(processName(packageName))
        val again = usbCommand(scriptPath)
        return """
            |#!/system/bin/sh
            |# Written by Shiina. Starts Shiina's phone helper from a computer: $again
            |if [ "${'$'}(id -u)" != "$SHELL_UID" ]; then
            |  echo "Run this from a computer over USB: $again"
            |  exit 1
            |fi
            |if [ ! -f ${quote(apkPath)} ]; then
            |  echo "Shiina was updated or reinstalled. Open Shiina once, then run this command again."
            |  exit 1
            |fi
            |n=${quote(nonce)}
            |(echo "${'$'}n" | CLASSPATH=${quote(apkPath)} nohup setsid app_process /system/bin --nice-name=$name $HELPER_CLASS ${quote(packageName)} $appUid ${quote(certPin)} >/dev/null 2>&1 &)
            |sleep 2
            |if pidof $name >/dev/null 2>&1; then
            |  echo "Shiina helper starting... Open Shiina to confirm phone control is ready."
            |  echo "On most phones it keeps running after you unplug the cable. After a phone restart, or if phone control stopped after unplugging, plug in and run this command again."
            |else
            |  echo "Shiina helper did not start. Open Shiina once, then run this command again."
            |  exit 1
            |fi
            |""".trimMargin()
    }

    /**
     * When to rewrite the "Start from computer" script: when the helper arrives or leaves, and when the tokens are invalidated wholesale ([HandoffNonces.resets], e.g. unpairing);
     * the value sent is whether the helper is present right now. In the latter case the helper may stay absent throughout; without rewriting along with it, the script would keep the invalidated token.
     */
    fun usbScriptWrites(helper: Flow<Any?>, resets: Flow<Int>): Flow<Boolean> = combine(helper, resets) { h, _ -> h != null }

    /**
     * The script to write right now: when the helper is connected ([connected]) write the token-less [usbStub] without asking for a token; otherwise write [usbScript] with a fresh token.
     * [certPin] and [nonce] are taken only when writing the token-carrying script.
     */
    fun usbFile(
        connected: Boolean, apkPath: String, packageName: String, appUid: Int, certPin: () -> String, nonce: () -> String, scriptPath: String,
    ): String =
        if (connected) usbStub(packageName, scriptPath)
        else usbScript(apkPath, packageName, appUid, certPin(), nonce(), scriptPath)

    /** Script swapped in while the helper is connected: no token, just one line. When the process is gone (e.g. the phone rebooted and Shiina has not been opened), ask the user to open Shiina first. */
    fun usbStub(packageName: String, scriptPath: String): String {
        val name = quote(processName(packageName))
        return """
            |#!/system/bin/sh
            |# Written by Shiina. The phone helper is connected, so this file holds no start code.
            |if pidof $name >/dev/null 2>&1; then
            |  echo "Shiina helper is already running. Nothing to do."
            |else
            |  echo "Shiina helper is not running. Open Shiina once, then run this command again: ${usbCommand(scriptPath)}"
            |  exit 1
            |fi
            |""".trimMargin()
    }

    /** SHA-256 fingerprint of the signing certificate (DER); sorted and comma-joined for multiple signers. Null when there is no certificate. */
    fun certPin(certs: List<ByteArray>?): String? {
        if (certs.isNullOrEmpty()) return null
        return certs.map { c -> MessageDigest.getInstance("SHA-256").digest(c).joinToString("") { "%02x".format(it) } }
            .sorted().joinToString(",")
    }

    private fun quote(s: String) = "'" + s.replace("'", "'\\''") + "'"

    enum class CallerClass { Root, Shell, ShellOtherUser, OrdinaryApp, Other }

    /** Keep only the caller category needed to troubleshoot handoff; never write the concrete UID into diagnostics. */
    fun callerClass(uid: Int): CallerClass {
        val appId = uid % PER_USER_RANGE
        return when {
            uid == ROOT_UID -> CallerClass.Root
            uid == SHELL_UID -> CallerClass.Shell
            appId == SHELL_UID -> CallerClass.ShellOtherUser
            appId in FIRST_APP_UID..LAST_APP_UID -> CallerClass.OrdinaryApp
            else -> CallerClass.Other
        }
    }

    enum class Reject {
        /** The caller is not shell (uid 2000). */
        NotShell,
        /** The uid/pid the helper reported does not match the caller seen via Binder. */
        IdMismatch,
        /** The helper is running a different APK than the current install (Shiina updated): make it exit and start a new one. */
        StaleApk,
        NoBinder,
        BadNonce,
        /** The process holding the Binder is not the one handing off. */
        BinderElsewhere,
    }

    /** Checks doable without touching Binder; null on pass. The token is checked separately by [HandoffNonces]. */
    fun check(
        callingUid: Int, callingPid: Int, reportedUid: Int, reportedPid: Int,
        helperApk: String?, appApk: String, hasBinder: Boolean,
    ): Reject? = when {
        callingUid != SHELL_UID -> Reject.NotShell
        reportedUid != callingUid || reportedPid != callingPid -> Reject.IdMismatch
        helperApk != appApk -> Reject.StaleApk
        !hasBinder -> Reject.NoBinder
        else -> null
    }
}

/** Handoff refusal of the current start attempt; the last reason is no longer shown after a new start, a successful handoff, or unpairing. */
class HandoffDiagnostics {
    @Volatile var lastRejection: String? = null
        private set

    @Synchronized fun launchStarted() { lastRejection = null }

    @Synchronized fun clear() { lastRejection = null }

    @Synchronized fun reject(why: HelperHandoff.Reject, callingUid: Int) {
        lastRejection = if (why == HelperHandoff.Reject.NotShell) {
            "${why.name}(caller=${HelperHandoff.callerClass(callingUid).name})"
        } else why.name
    }
}

/**
 * The persisted tokens: [resume] for the next handoff of a running helper, [launch] for a fresh helper just started from adbd,
 * [launchAt] is [launch]'s issue time (milliseconds since boot); [usb] is written into the "Start from computer" script,
 * [usbAt] is its issue time (wall-clock milliseconds: the script must survive a reboot and still work).
 */
data class NonceSlots(
    val resume: String? = null, val launch: String? = null, val launchAt: Long = 0,
    val usb: String? = null, val usbAt: Long = 0,
)

interface NonceStore {
    fun load(): NonceSlots
    fun save(slots: NonceSlots)
}

/**
 * Shiina-generated, single-use handoff tokens. Using any one invalidates them all and issues a fresh [NonceSlots.resume] for the accepted helper;
 * stored so that after the Shiina process is killed, a still-alive helper re-handing-off with it is recognized by the new process.
 * [clock] measures launch-token freshness (since boot), [wallClock] measures "Start from computer" token freshness.
 */
class HandoffNonces(
    private val store: NonceStore,
    private val clock: () -> Long,
    private val wallClock: () -> Long = clock,
    private val random: () -> String = ::randomNonce,
) {
    @Synchronized
    fun issueLaunch(): String = random().also { store.save(store.load().copy(launch = it, launchAt = clock())) }

    /**
     * The token written into the "Start from computer" script. While the one in hand is still fresh (more than half its validity remains) keep using it, lest a running script on the computer be switched under it;
     * otherwise issue a fresh one. Invalidated after one use like the other tokens (see [accept]).
     */
    @Synchronized
    fun usbNonce(): String {
        val s = store.load()
        val age = wallClock() - s.usbAt
        if (s.usb != null && age in 0..USB_TTL_MS / 2) return s.usb
        return random().also { store.save(s.copy(usb = it, usbAt = wallClock())) }
    }

    @Synchronized
    fun matches(nonce: String?): Boolean {
        if (nonce == null) return false
        val s = store.load()
        val age = clock() - s.launchAt
        // A launch token is valid only during the handoff-wait window; an unused expired one is invalidated
        val launch = s.launch?.takeIf { age in 0..LAUNCH_TTL_MS }
        // The script token waits for the user to plug in and run the command, so it is given longer; expired tokens and backward clock steps are not accepted
        val usb = s.usb?.takeIf { wallClock() - s.usbAt in 0..USB_TTL_MS }
        return same(nonce, s.resume) or same(nonce, launch) or same(nonce, usb)
    }

    /** When the token matches, consume it and return the fresh replacement token; return null on mismatch. */
    @Synchronized
    fun accept(nonce: String?): String? {
        if (!matches(nonce)) return null
        return random().also { store.save(NonceSlots(resume = it)) }
    }

    private val _resets = MutableStateFlow(0)
    /** How many times the tokens were invalidated wholesale ([clear]): a change means outward tokens (such as the one in the script) are all unusable. */
    val resets: StateFlow<Int> = _resets.asStateFlow()

    @Synchronized
    fun clear() {
        store.save(NonceSlots())
        _resets.value++
    }

    private fun same(a: String, b: String?) =
        b != null && MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    companion object {
        /** Covers the total span of the App holding the stream waiting for handoff plus the engine waiting another handoff round. */
        const val LAUNCH_TTL_MS = 30_000L
        /**
         * Validity of the "Start from computer" token: after the script is written, the user may plug in and run the command only after a while (or run it again after a reboot).
         * Shiina rewrites the script every time it opens, sees no helper, and opens the guidance page; once half used, issue a fresh one.
         * IMP-146: tightened from 24h to 1h — the script is world-readable
         * on shared storage (/sdcard), so a day-long plaintext nonce is a
         * long-lived credential sitting in a file any app with storage
         * access can copy. One hour still covers "write script, plug in,
         * run it" (the script is rewritten with a fresh token on every
         * guidance-page open once half the validity is spent).
         */
        const val USB_TTL_MS = 60 * 60_000L
        private val rng = SecureRandom()
        fun randomNonce(): String = ByteArray(32).also(rng::nextBytes).joinToString("") { "%02x".format(it) }
    }
}
