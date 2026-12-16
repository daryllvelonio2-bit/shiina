package com.example.shiina.keepalive

import android.content.Context
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.taskUnlockAuthorization
import com.example.shiina.settings.PhoneOpsPrefs

/**
 * P32 — app-side TaskUnlockPolicy: the Android/prefs wiring behind core
 * `taskUnlockAuthorization` (core/run/TaskRelock.kt).
 *
 * - Trigger-origin runs (scheduled plans) are authorized by core rule.
 * - Ui-origin runs need the local levers PhoneOpsPrefs actually has:
 *   wake-for-task on *and* a sealed unlock credential stored. Core
 *   re-reads the lambda at dispatch time, so turning either off revokes.
 * - Mcp-origin runs: the "allow the computer to wake/unlock" switch is
 *   [RemoteUnlockStore.remoteEnabled] below (default off, Computer access
 *   page). Core re-reads the lambda at dispatch time, so turning it off
 *   revokes remote unlock for later runs.
 * - Channel-origin runs defer to the caller's per-channel check
 *   ([channelUnlock], channels-owned); unknown channels get null = no
 *   unlock. Child runs never get authorization (core rule).
 *
 * Authorization here is permission to *attempt* the helper unlock flow;
 * the credential itself is only ever handed to the shell helper's
 * enterDeviceCredential Binder call, never read by this class beyond the
 * has-credential boolean.
 */
object TaskUnlockPolicy {

    fun authorization(
        context: Context,
        origin: RunOrigin,
        peer: ChannelPeer? = null,
        channelUnlock: (String) -> ((ChannelPeer) -> Boolean)? = { null },
    ): (() -> Boolean)? {
        val app = context.applicationContext
        return taskUnlockAuthorization(
            origin = origin,
            peer = peer,
            localUnlockEnabled = {
                PhoneOpsPrefs.getWakeForTask(app) && PhoneOpsPrefs.hasUnlockCredential(app)
            },
            remoteUnlockEnabled = { RemoteUnlockStore.remoteEnabled(app) },
            channelUnlock = channelUnlock,
        )
    }
}
