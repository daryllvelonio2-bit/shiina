package com.example.shiina.device

import android.content.Context
import android.content.SharedPreferences
import com.example.shiina.keepalive.RemoteUnlockStore
import com.example.shiina.settings.PhoneOpsPrefs

/**
 * M29 — the one wake/unlock switch (upstream `settings/DeviceAccessSettings.kt` + `device/ui/DeviceAccessSection.kt`).
 *
 * "Screen wake and unlock" under Phone control › Screen off and locked decides whether Shiina itself,
 * a scheduled task, a messaging channel, the computer path (MCP) and a web AI may wake this screen and
 * unlock it with the credential stored on this phone. Default: on. Upstream collapsed the two old
 * switches into this one and migrated them once; Shiina's two were
 *
 *  - `keepalive/RemoteUnlockStore.remoteEnabled` ("Allow computer to wake & unlock", default off)
 *    and
 *  - `settings/PhoneOpsPrefs.getWakeForTask` ("Wake screen for tasks", default off).
 *
 * [migrate] folds both into this switch the first time it is read — on when either old switch was on or a
 * lock credential was ever stored, off when an existing install had both off — and then deletes the old
 * keys, so this store is the only source from then on. A separate attempt placeholder per source stays
 * in [RemoteUnlockStore]: one failed credential guess on the computer must not block the phone's own
 * tasks, and the reverse.
 */
object UnlockSwitch {

    private const val PREFS = "shiina_unlock_switch"
    private const val KEY_ENABLED = "unlock"

    /** Legacy keys this switch replaces; removed once folded in. */
    private const val LEGACY_REMOTE_UNLOCK = "remote_unlock_enabled"
    private const val LEGACY_WAKE_FOR_TASK = "wake_for_task"

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether a task or a remote source may wake and unlock this phone. Default: on. */
    fun enabled(context: Context): Boolean {
        migrate(context)
        return prefs(context).getBoolean(KEY_ENABLED, true)
    }

    fun setEnabled(context: Context, value: Boolean) {
        migrate(context)
        prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    /**
     * One-time migration from the two old switches: runs only while this store has no value yet, so
     * turning the switch off later is never undone, and the legacy keys are gone afterwards.
     */
    fun migrate(context: Context) {
        val store = prefs(context)
        if (store.contains(KEY_ENABLED)) return
        val legacyOn = runCatching {
            RemoteUnlockStore.remoteEnabled(context) ||
                PhoneOpsPrefs.getWakeForTask(context) ||
                PhoneOpsPrefs.hasUnlockCredential(context)
        }.getOrDefault(true)
        store.edit().putBoolean(KEY_ENABLED, legacyOn).apply()
        // The old switches are deleted after being folded in: this one is the only source from now on.
        runCatching {
            RemoteUnlockStore.prefs(context).edit().remove(LEGACY_REMOTE_UNLOCK).apply()
        }
        runCatching {
            PhoneOpsPrefs.prefs(context).edit().remove(LEGACY_WAKE_FOR_TASK).apply()
        }
    }
}
