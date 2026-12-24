package com.example.shiina.cap.phone.shell

import com.example.shiina.diagnostics.DiagLog

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.core.device.shell.HandoffDiagnostics
import com.example.shiina.core.device.shell.HandoffNonces
import com.example.shiina.core.device.shell.HelperHandoff
import com.example.shiina.core.device.shell.HelperRestoreReport
import com.example.shiina.core.device.shell.NonceSlots
import com.example.shiina.core.device.shell.NonceStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import android.os.ParcelFileDescriptor
import java.io.IOException
import com.example.shiina.shell.IShiinaShell

/**
 * Landing spot, inside the Shiina process, for the built-in helper's Binder. The helper hands its Binder over via [HandoffProvider]; it is checked here and accepted;
 * built by [com.example.shiina.cap.phone.PhoneServices] (the helper recognizes only one landing spot per process),
 * and both [BuiltinShellConnection] and the watchdog watch its [shell].
 */
class HelperHub internal constructor(
    context: Context,
    initialShell: IShiinaShell? = null,
) {
    private val app = context.applicationContext

    private val _shell = MutableStateFlow<IShiinaShell?>(initialShell)
    /** The helper interface currently held; back to null once the helper process dies. */
    val shell: StateFlow<IShiinaShell?> = _shell.asStateFlow()

    private val _restores = MutableStateFlow<HelperRestoreReport?>(null)
    /** The record the helper reported at handover, 'brought back up after Shiina was killed' (for diagnostics); null if it never cured a death. */
    val restores: StateFlow<HelperRestoreReport?> = _restores.asStateFlow()

    private val handoffDiagnostics = HandoffDiagnostics()

    /** Handover rejections of this launch attempt; excludes passwords, Binders, package paths, and concrete UIDs. */
    val lastHandoffRejection: String? get() = handoffDiagnostics.lastRejection

    /** Connect, via the helper, to this process's WebView debugging socket; throws IOException with no helper, null when the helper refuses or the connection fails. */
    fun openDevtoolsSocket(endpoint: String): ParcelFileDescriptor? {
        val sh = shell.value ?: throw IOException("phone helper is not running")
        return sh.openDevtoolsSocket(endpoint)
    }

    private val deviceFilesLock = Any()
    private val deviceFilesSession = java.util.UUID.randomUUID().toString()
    private val detachScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    /** Push the (empty) device-file policy; Shiina has no directory-grant store yet, so the helper denies all. */
    fun syncDeviceFiles(): Boolean {
        val sh = shell.value ?: return false
        return syncDeviceFilesLocked(sh, 0L)
    }

    private fun syncDeviceFilesLocked(sh: IShiinaShell, revision: Long): Boolean {
        return try {
            val result = sh.setDeviceFilePolicy(1, deviceFilesSession, revision, emptyArray(), booleanArrayOf())
            val ok = result?.getString("status") == "ok" && result.getInt("protocol") == 1 &&
                result.getString("session") == deviceFilesSession && result.getLong("revision", -1) == revision &&
                shell.value === sh
            ok
        } catch (_: Exception) { false }
    }

    // IMP-146: never hold deviceFilesLock across a Binder call — a slow or
    // wedged helper would block _shell updates (offer/attach/detach) and
    // serialize every file call behind one hang. The policy push is
    // idempotent (fixed session, revision 0, empty roots), so concurrent
    // syncs are harmless; identity is re-checked after the call.
    private inline fun deviceFileCall(block: (IShiinaShell) -> Bundle): Bundle {
        val sh = shell.value ?: return policyUnsynced()
        if (!syncDeviceFilesLocked(sh, 0L)) return policyUnsynced()
        val response = block(sh)
        if (shell.value !== sh) {
            response.getParcelable<ParcelFileDescriptor>("fd")?.close()
            return policyChanged()
        }
        return response
    }

    private fun policyUnsynced() = Bundle().apply { putString("status", "policy_unsynced") }
    private fun policyChanged() = Bundle().apply { putString("status", "policy_changed") }

    /** List a directory with the helper's shell privileges; fields and errors: see IShiinaShell.listFiles. */
    fun listFiles(path: String, afterName: String?, limit: Int): Bundle = deviceFileCall { it.listFiles(path, afterName, limit) }

    fun searchFiles(path: String, name: String?, extension: String?, after: Long, before: Long, depth: Int, entries: Int, timeout: Int): Bundle =
        deviceFileCall { it.searchFiles(path, name, extension, after, before, depth, entries, timeout) }

    /** On success the caller must close the returned fd. */
    fun openFile(path: String): Bundle = deviceFileCall { it.openFile(path) }

    /** Token for this process, given to the helper: as soon as the Shiina process dies, the helper learns from its death notification and undoes Shiina's changes. */
    private val token = Binder()
    private val nonces: HandoffNonces by lazy { HandoffNonces(PrefsNonceStore(app), SystemClock::elapsedRealtime, System::currentTimeMillis) }

    /** Called before starting a new helper via adbd: this one-time password goes to the helper over the exec stream's standard input. */
    fun issueLaunchNonce(): String {
        handoffDiagnostics.launchStarted()
        return nonces.issueLaunch()
    }

    /** The one-time password written into the 'start from a computer' script (see [HandoffNonces.usbNonce]); handover goes through the same [offer]. */
    fun usbNonce(): String = nonces.usbNonce()

    /** How many times passwords were voided wholesale (see [HandoffNonces.resets]): the 'start from a computer' script is rewritten to follow it. */
    val nonceResets: StateFlow<Int> get() = nonces.resets

    /** Unpair: void every password (a still-living helper will be rejected at its next handover and exit), and drop the held interface too. */
    fun forget() {
        nonces.clear()
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
            _shell.value = null
                    }
    }

    /**
     * The helper comes to hand over. Accept only shell (uid 2000), a self-reported uid/pid matching the caller, running this current APK, with the correct password;
     * then call its Binder once more to confirm it really is in the process that came to hand over, and only then spend the password and issue the next one.
     */
    @Synchronized
    fun offer(extras: Bundle?, callingUid: Int, callingPid: Int): Bundle {
        val binder = extras?.getBinder(HelperHandoff.KEY_BINDER)
        HelperHandoff.check(
            callingUid, callingPid,
            reportedUid = extras?.getInt(HelperHandoff.KEY_UID, -1) ?: -1,
            reportedPid = extras?.getInt(HelperHandoff.KEY_PID, -1) ?: -1,
            helperApk = extras?.getString(HelperHandoff.KEY_APK),
            appApk = app.applicationInfo.sourceDir,
            hasBinder = binder != null,
        )?.let { return reject(callingUid, it) }
        val gate = nonces
        val nonce = extras?.getString(HelperHandoff.KEY_NONCE)
        // Wrong password: never touch the Binder it offers
        if (!gate.matches(nonce)) return reject(callingUid, HelperHandoff.Reject.BadNonce)
        val shell = IShiinaShell.Stub.asInterface(binder!!)
        val ids = runCatching { shell.identity() }.getOrNull()
        if (ids == null || ids.size < 2 || ids[0] != callingUid || ids[1] != callingPid) {
            return reject(callingUid, HelperHandoff.Reject.BinderElsewhere)
        }
        val next = gate.accept(nonce) ?: return reject(callingUid, HelperHandoff.Reject.BadNonce)
        try {
            binder.linkToDeath({ synchronized(deviceFilesLock) { _shell.compareAndSet(shell, null) } }, 0)
        } catch (e: Exception) {
            return reject(callingUid, HelperHandoff.Reject.NoBinder)
        }
        // A new helper arrived: the new one ends the old one next, and the old one's death notice is ignored as not current
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
                        _shell.value = shell
        }
        if (extras?.containsKey(HelperHandoff.KEY_RESTORED_AT) == true) {
            _restores.value = HelperRestoreReport(
                extras.getLong(HelperHandoff.KEY_RESTORED_AT), extras.getInt(HelperHandoff.KEY_RESTORES), extras.getLong(HelperHandoff.KEY_GAVE_UP_AT),
            )
        }
        Log.i(TAG, "helper pid $callingPid handed off")
        return Bundle().apply {
            putBoolean(HelperHandoff.KEY_ACCEPTED, true)
            putString(HelperHandoff.KEY_NEXT, next)
            putBinder(HelperHandoff.KEY_TOKEN, token)
        }
    }

    /**
     * Attach a helper binder obtained from Shizuku's UserService.
     * Verifies the remote identity runs as shell (2000) or root (0) and links death cleanup.
     */
    @Synchronized
    fun attachShizuku(binder: IBinder): IShiinaShell? {
        val shell = IShiinaShell.Stub.asInterface(binder) ?: return null
        val ids = runCatching { shell.identity() }.getOrNull()
        if (ids == null || ids.size < 2 || (ids[0] != HelperHandoff.SHELL_UID && ids[0] != 0)) {
            DiagLog.warn(TAG, "shizuku helper identity rejected: ${ids?.contentToString()}")
            return null
        }
        try {
            binder.linkToDeath(
                {
                    synchronized(deviceFilesLock) {
                        _shell.compareAndSet(shell, null)
                    }
                },
                0,
            )
        } catch (_: Exception) {
            return null
        }
        handoffDiagnostics.clear()
        synchronized(deviceFilesLock) {
                        _shell.value = shell
        }
        Log.i(TAG, "shizuku helper pid ${ids[1]} uid ${ids[0]} attached")
        return shell
    }

    /** Detach the Shizuku-backed helper and release any resources it held for Shiina. */
    fun detachShizuku(shell: IShiinaShell? = null) {
        val target = synchronized(deviceFilesLock) {
            val current = _shell.value
            if (shell == null || current === shell) {
                    _shell.value = null
                current
            } else {
                null
            }
        }
        if (target != null) {
            detachScope.launch { runCatching { target.releaseAll() } }
        }
    }

    private fun reject(callingUid: Int, why: HelperHandoff.Reject): Bundle {
        handoffDiagnostics.reject(why, callingUid)
        DiagLog.warn(TAG, "helper handoff rejected: ${handoffDiagnostics.lastRejection}")
        return Bundle().apply {
            putBoolean(HelperHandoff.KEY_ACCEPTED, false)
            putString(HelperHandoff.KEY_REASON, why.name)
        }
    }

    private companion object {
        const val TAG = "ShiinaHelperHub"
        const val PREFS = "builtin_helper"
    }

    private class PrefsNonceStore(context: Context) : NonceStore {
        private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        override fun load() = NonceSlots(
            prefs.getString("resume", null), prefs.getString("launch", null), prefs.getLong("launchAt", 0),
            prefs.getString("usb", null), prefs.getLong("usbAt", 0),
        )
        // Write synchronously: after the helper gets the new password Shiina may be killed at once, and the new process must recognize it
        override fun save(slots: NonceSlots) {
            prefs.edit().putString("resume", slots.resume).putString("launch", slots.launch).putLong("launchAt", slots.launchAt)
                .putString("usb", slots.usb).putLong("usbAt", slots.usbAt).commit()
        }
    }
}

/**
 * Entry point for the built-in helper to hand over its Binder. Exported because it must be open to shell, with INTERACT_ACROSS_USERS_FULL additionally required in the manifest
 * (shell has it, ordinary apps do not), so ordinary apps cannot even obtain this provider; the real gatekeeping is in [HelperHub.offer].
 * The landing spot is the app's own ([PhoneServices.of]): the app object is built before the provider, but a handover call may arrive earlier than, or together with, Application.onCreate;
 * safety relies on the passwords in PhoneServices and [HelperHub] both being synchronous lazies (whoever arrives first builds it, once only), and [HelperHub.offer] itself is locked, so nothing depends on onCreate finishing first.
 */
open class HandoffProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method != HelperHandoff.METHOD_ATTACH) return null
        val ctx = context ?: return null
        return PhoneServices.of(ctx).hub.offer(extras, Binder.getCallingUid(), Binder.getCallingPid())
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}
