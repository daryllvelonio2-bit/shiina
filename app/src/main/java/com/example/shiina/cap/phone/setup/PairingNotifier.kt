package com.example.shiina.cap.phone.setup

import com.example.shiina.diagnostics.DiagLog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.example.shiina.R
import com.example.shiina.core.device.shell.BuiltinShellFix
import com.example.shiina.core.device.shell.BuiltinShellStatus
import com.example.shiina.core.device.shell.PairingChannelHealth
import com.example.shiina.core.device.shell.PairingDiscovery
import com.example.shiina.core.device.shell.PhoneSetupFlow
import com.example.shiina.MainActivity
import com.example.shiina.settings.ui.PhoneSetupCopy
import com.example.shiina.setup.PairingCodeReceiver

/** What the pairing notification should show right now. */
sealed interface PairingNotice {
    /**
     * 'Enter pairing code' with an input field; [error] explains why the last attempt failed and what to do, and the input field stays.
     * When [quiet] is true it goes only into the notification shade, silently: prepared in advance before the pairing window is found (see [of]).
     */
    data class EnterCode(val port: Int?, val error: String? = null, val quiet: Boolean = false) : PairingNotice
    data object Working : PairingNotice
    data object Done : PairingNotice
    /** Paired but could not connect: return to Shiina to see what to do. */
    data class Problem(val title: String) : PairingNotice

    companion object {
        /**
         * Used only while the user is pairing ([PairingCoordinator] active). The input field is posted only once the pairing window is found;
         * while still searching, quietly place one in the shade first (without a port; find it at pairing time): the system may freeze background Shiina after switching to system Settings,
         * and then posting once the window is found would be impossible, so the user must be able to pull the shade down and find it;
         * failures in the pairing stage (wrong code, expired, window closed) stay in the notification for re-entry; failures that need re-pairing (pairing invalidated) also get an input field once the pairing window is found,
         * matching what the accessibility code reader accepts (PairingScreen.attempt), and are likewise quietly prepared while still searching; other failures send the user back to Shiina.
         */
        fun of(status: BuiltinShellStatus, discovery: PairingDiscovery): PairingNotice? {
            val port = (discovery as? PairingDiscovery.Found)?.port
            return when (status) {
                BuiltinShellStatus.Running -> Done
                BuiltinShellStatus.Connecting -> Working
                is BuiltinShellStatus.Failed -> when {
                    status.reason.duringPairing -> EnterCode(port, PhoneSetupCopy.notifyRetry(status.reason))
                    status.fix == BuiltinShellFix.RePair && port != null -> EnterCode(port)
                    status.fix == BuiltinShellFix.RePair && discovery == PairingDiscovery.Searching -> EnterCode(null, quiet = true)
                    else -> Problem(PhoneSetupCopy.failure(status.reason).title)
                }
                BuiltinShellStatus.NotPaired, BuiltinShellStatus.WirelessDebuggingOff -> when (discovery) {
                    is PairingDiscovery.Found -> EnterCode(discovery.port)
                    PairingDiscovery.Searching -> EnterCode(null, quiet = true)
                    PairingDiscovery.Idle -> null
                }
            }
        }

        /** While accessibility reads the pairing code, delay the code-entry notification this long; by then pairing has usually succeeded, so do not disturb. */
        const val AUTO_READ_GRACE_MS = 5_000L
        /** If nobody fills in the posted code-entry notification, post again after these intervals; at most [MAX_REALERTS] times, without spamming. */
        val REALERT_MS = listOf(8_000L, 20_000L, 40_000L)
        val MAX_REALERTS = REALERT_MS.size

        /** How long to wait before posting [notice]. With accessibility off, post as soon as the pairing window is found, without waiting; the quietly prepared one also does not wait (it must beat the process freeze). */
        fun delayBefore(notice: PairingNotice, autoRead: Boolean): Long =
            if (notice is EnterCode && autoRead && !notice.quiet) AUTO_READ_GRACE_MS else 0L

        /** Already re-alerted [sent] times; how long until the next; null means no more alerts. */
        fun realertAfter(notice: PairingNotice, sent: Int): Long? = if (notice is EnterCode && !notice.quiet) REALERT_MS.getOrNull(sent) else null

        /**
         * One calculation by [PairingCoordinator] as it follows state to update the notification: which notice to show now, and whether to stop following after showing it.
         * While a code is submitted but pairing has not started ([submitted]) it is always 'Pairing', and tracking does not end now (even if the helper was already running, the state will change once pairing starts);
         * during 'Pair again' a stale running state does not count as paired ([PhoneSetupFlow.effectiveStatus]); tracking ends only when the helper is running and not re-pairing.
         */
        fun follow(
            status: BuiltinShellStatus,
            discovery: PairingDiscovery,
            repairing: Boolean,
            submitted: Boolean,
        ): Pair<PairingNotice?, Boolean> =
            if (submitted) Working to false
            else of(PhoneSetupFlow.effectiveStatus(status, repairing), discovery) to (status == BuiltinShellStatus.Running && !repairing)
    }
}

/** An existing pairing channel in the system; [userSet] says the user changed its importance themselves. */
data class ChannelSnapshot(val id: String, val importance: Int, val userSet: Boolean)

/** How to handle the pairing channel: [Create] a new one with [id] (high priority); [Use] the existing [id], with [health] as its current state. */
sealed interface ChannelPlan {
    val id: String
    val health: PairingChannelHealth

    data class Create(override val id: String) : ChannelPlan {
        override val health: PairingChannelHealth get() = PairingChannelHealth.Ready
    }

    data class Use(override val id: String, override val health: PairingChannelHealth) : ChannelPlan
}

/**
 * Choosing the pairing channel (a pure function, for testability). Once created, the app cannot change a channel's importance:
 * if an old version created it too low and the user never touched it, recreate it under a new id; if the user lowered or turned it off themselves, leave it and let the guide page prompt.
 */
object PairingChannel {
    /** Channel ids used so far, newer later; a fresh install uses the last one directly. */
    val IDS = listOf("pairing_code", "pairing_alert")
    /** Channels from earlier versions: delete on sight so Settings does not gain extra entries. */
    const val LEGACY = "pairing"

    fun plan(existing: List<ChannelSnapshot>): ChannelPlan {
        val current = existing.filter { it.id in IDS }.maxByOrNull { IDS.indexOf(it.id) }
            ?: return ChannelPlan.Create(IDS.last())
        val newer = IDS.getOrNull(IDS.indexOf(current.id) + 1)
        return when {
            current.importance == NotificationManager.IMPORTANCE_NONE -> ChannelPlan.Use(current.id, PairingChannelHealth.Off)
            current.importance >= NotificationManager.IMPORTANCE_HIGH -> ChannelPlan.Use(current.id, PairingChannelHealth.Ready)
            current.userSet -> ChannelPlan.Use(current.id, PairingChannelHealth.Lowered)
            newer != null -> ChannelPlan.Create(newer)
            else -> ChannelPlan.Use(current.id, PairingChannelHealth.Lowered)
        }
    }
}

/**
 * Pairing notification: high priority, with sound and vibration (the system's settings apply under Do Not Disturb), posted above the system Settings pairing window;
 * the input field uses RemoteInput, so the user need not leave the pairing window. The entered code goes to [PairingCodeInput].
 */
object PairingNotifier {
    const val KEY_CODE = "pairing_code"
    const val EXTRA_PORT = "pairing_port"
    private const val ID = 4401
    private const val DONE_TIMEOUT_MS = 8_000L
    /** The code-entry notification stays at most this long (as long as searching for the pairing window), so even a killed app does not leave it hanging forever. */
    private const val INPUT_TIMEOUT_MS = 10 * 60_000L
    private const val TAG = "ShiinaPairing"
    /**
     * The quietly prepared code-entry notification sits in its own group, with only the group summary allowed to sound: with no summary in the group it stays silent and does not pop up (the silencing method on minSdk 29,
     * as AndroidX setSilent does on old systems). No separate low-priority channel: some systems fold low-priority notifications into 'unimportant notifications', where they are hard to find.
     */
    private const val QUIET_GROUP = "pairing_quiet"

    /** Ensure a pairing channel exists and return the one to use (the guide page prompts from it and opens its settings page). */
    fun ensureChannel(context: Context): ChannelPlan {
        val nm = context.getSystemService(NotificationManager::class.java)
        val existing = PairingChannel.IDS.mapNotNull { id ->
            nm.getNotificationChannel(id)?.let { ChannelSnapshot(id, it.importance, it.hasUserSetImportance()) }
        }
        val plan = PairingChannel.plan(existing)
        if (plan is ChannelPlan.Create) {
            nm.createNotificationChannel(
                NotificationChannel(plan.id, PhoneSetupCopy.CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH).apply {
                    enableVibration(true)
                    setShowBadge(false)
                },
            )
        }
        (PairingChannel.IDS + PairingChannel.LEGACY).filter { it != plan.id }.forEach { id ->
            if (nm.getNotificationChannel(id) != null) nm.deleteNotificationChannel(id)
        }
        return plan
    }

    fun show(context: Context, notice: PairingNotice) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val channel = ensureChannel(context).id
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(open)
        when (notice) {
            is PairingNotice.EnterCode -> {
                val input = RemoteInput.Builder(KEY_CODE).setLabel(PhoneSetupCopy.NOTIFY_INPUT_LABEL).setAllowFreeFormInput(true).build()
                // RemoteInput must write results into the Intent, so it has to be mutable
                val reply = PendingIntent.getBroadcast(
                    context, 1,
                    Intent(context, PairingCodeReceiver::class.java).apply { notice.port?.let { putExtra(EXTRA_PORT, it) } },
                    PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                val action = Notification.Action.Builder(null, PhoneSetupCopy.NOTIFY_ACTION, reply)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY)
                // Can be filled in directly even while the screen is locked, without unlocking first
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) action.setAuthenticationRequired(false)
                val text = notice.error ?: PhoneSetupCopy.NOTIFY_ENTER_TEXT
                b.setContentTitle(PhoneSetupCopy.NOTIFY_ENTER_TITLE)
                    .setContentText(text)
                    .setStyle(Notification.BigTextStyle().bigText(text))
                    .setOngoing(true)
                    // Every post must ring and pop up, including re-alerts when nobody fills it in and prompts after a wrong entry
                    .setOnlyAlertOnce(false)
                    .setTimeoutAfter(INPUT_TIMEOUT_MS)
                    .addAction(action.build())
                if (notice.port != null) b.setSubText(PhoneSetupCopy.NOTIFY_WINDOW_FOUND)
            }
            PairingNotice.Working -> b.setContentTitle(PhoneSetupCopy.NOTIFY_WORKING).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(0, 0, true)
            PairingNotice.Done -> b.setContentTitle(PhoneSetupCopy.NOTIFY_DONE_TITLE).setContentText(PhoneSetupCopy.NOTIFY_DONE_TEXT)
                .setAutoCancel(true).setOnlyAlertOnce(true).setTimeoutAfter(DONE_TIMEOUT_MS)
            is PairingNotice.Problem -> b.setContentTitle(notice.title).setContentText(PhoneSetupCopy.NOTIFY_PROBLEM_TEXT).setAutoCancel(true)
        }
        // The quietly prepared one: goes into the shade, silent and not popping up (even on a high-priority channel; minSdk 29 has no setSilent)
        if (notice is PairingNotice.EnterCode && notice.quiet) b.setOnlyAlertOnce(true).setGroup(QUIET_GROUP).setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY)
        // Without notification permission the system drops it; the guide page asks the user to allow notifications at the pairing step first
        runCatching { nm.notify(ID, b.build()) }.onFailure { DiagLog.warn(TAG, "pairing notification not posted", it) }
        // Even after posting it may not pop up: log a line for the master switch and the channel importance (a vendor 'floating notifications' switch cannot be read)
        if (!nm.areNotificationsEnabled()) DiagLog.warn(TAG, "notifications are off for Shiina; the pairing notice is dropped")
        else nm.getNotificationChannel(channel)?.let { if (it.importance < NotificationManager.IMPORTANCE_HIGH) Log.i(TAG, "pairing channel importance ${it.importance}; it won't pop up") }
    }

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }
}
