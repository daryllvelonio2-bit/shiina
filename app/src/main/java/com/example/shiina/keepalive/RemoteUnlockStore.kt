package com.example.shiina.keepalive

import android.content.Context
import android.content.SharedPreferences

/**
 * P32/P203 — the phone-side switches behind device wake/unlock permissions.
 *
 * Two independent levers, deliberately kept apart exactly like Shiina's:
 * - [remoteEnabled]: an authenticated computer (MCP/HTTP/relay) may wake
 *   the main screen and, with a locally stored credential, unlock it
 *   (`shiina_wake_device` / `shiina_unlock_device`, core `DeviceAccess`).
 *   Default off; nothing remote wakes or unlocks the phone until the user
 *   turns it on (Computer access page). This is the switch
 *   [TaskUnlockPolicy] previously hard-coded as `{ false }` — there was
 *   no persisted remote switch in Shiina before this store.
 * - [localEnabled] is NOT stored here: local (UI/trigger) wake-for-task
 *   keeps living in `settings/PhoneOpsPrefs` (`wakeForTask`), and the
 *   remote device-access store in remoteapp/ reads it for the local lever.
 *
 * Credential-attempt placeholders (device-access store) also live here:
 * a remote attempt is reserved before the credential is typed, so one
 * failed guess blocks further remote attempts until the credential is
 * reconfigured on the phone (core `DeviceAccessStore` contract). The
 * local placeholder is separate and never blocks remote attempts.
 */
object RemoteUnlockStore {

    private const val PREFS = "shiina_remote_unlock_prefs"
    private const val KEY_REMOTE_ENABLED = "remote_unlock_enabled"
    private const val KEY_REMOTE_BLOCKED = "remote_attempt_blocked"
    private const val KEY_LOCAL_BLOCKED = "local_attempt_blocked"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Remote (computer) wake/unlock permission. Default: off. */
    fun remoteEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REMOTE_ENABLED, false)

    fun setRemoteEnabled(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_REMOTE_ENABLED, value).apply()
    }

    /** A remote credential attempt was reserved and not yet cleared by success/reconfigure. */
    fun remoteAttemptBlocked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_REMOTE_BLOCKED, false)

    fun setRemoteAttemptBlocked(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_REMOTE_BLOCKED, value).apply()
    }

    /** Local credential attempt placeholder; independent of the remote one. */
    fun localAttemptBlocked(context: Context): Boolean =
        prefs(context).getBoolean(KEY_LOCAL_BLOCKED, false)

    fun setLocalAttemptBlocked(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_LOCAL_BLOCKED, value).apply()
    }

    /** Reconfiguring the credential clears both placeholders (each lever gets one fresh attempt). */
    fun clearAttemptBlocks(context: Context) {
        prefs(context).edit()
            .remove(KEY_REMOTE_BLOCKED)
            .remove(KEY_LOCAL_BLOCKED)
            .apply()
    }
}
