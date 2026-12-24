package com.example.shiina.keepalive

import android.content.Context
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.RunOrigin
import com.example.shiina.core.run.taskUnlockAuthorization
import com.example.shiina.device.UnlockSwitch
import com.example.shiina.settings.PhoneOpsPrefs

/**
 * P32 — app-side TaskUnlockPolicy: the Android/prefs wiring behind core
 * `taskUnlockAuthorization` (core/run/TaskRelock.kt).
 *
 * - Trigger-origin runs (scheduled plans) are authorized by core rule.
 * - Ui-origin runs need the one M29 switch ("Screen wake and unlock",
 *   [UnlockSwitch], default on) *and* a sealed unlock credential stored.
 *   Core re-reads the lambda at dispatch time, so turning the switch off
 *   revokes.
 * - Mcp-origin runs (the computer path) honour the same one switch;
 *   channel unlocking stays owner-direct-message only (channels-owned
 *   [channelUnlock]). Core re-reads the lambda at dispatch time.
 * - Channel-origin runs defer to the caller's per-channel check
 *   ([channelUnlock], channels-owned); unknown channels get null = no
 *   unlock. Child runs never get authorization (core rule).
 *
 * Authorization here is permission to *attempt* the helper unlock flow;
 * the credential itself is only ever handed to the shell helper's
 * enterDeviceCredential Binder call, never read by this class beyond the
 * has-credential boolean. IMP-145: already wired — ChatLoopRunner's gate
 * calls [authorization] for unattended runs and fires its onTaskUnlocked
 * seam only on a performed unlock, which TaskService binds to
 * [TaskRelockHost.onUnlocked]; no relock obligation is armed otherwise.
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
            // M29 — one switch: "Screen wake and unlock" (UnlockSwitch) decides for the phone's own
            // tasks and the computer path alike; a credential must still be sealed on this phone for
            // the local flow. Core re-reads the lambdas at dispatch time, so turning the switch off
            // revokes later runs.
            localUnlockEnabled = {
                UnlockSwitch.enabled(app) && PhoneOpsPrefs.hasUnlockCredential(app)
            },
            remoteUnlockEnabled = { UnlockSwitch.enabled(app) },
            channelUnlock = channelUnlock,
        )
    }
}
