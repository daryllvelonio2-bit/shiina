package com.example.shiina.channels

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * P199 app-side: keep-alive foreground service shell shared by the four
 * channel runtimes. The runtime's own subclass wires `sync()`:
 * onStart -> runtime.sync() (false = stopSelf, honest), onDestroy -> stop.
 *
 * MANIFEST (wave 11J): all four concrete services are now declared
 * (foregroundServiceType="dataSync") with FOREGROUND_SERVICE_DATA_SYNC +
 * WAKE_LOCK permissions, so ensureRunning() can actually start them.
 * Quota note (honest): dataSync FGS has a ~6h/day/24h system quota on
 * API 34+; when the quota is exhausted startForegroundService fails and
 * the runtime lands in Failed state instead of silently dying.
 *
 * IMP-030 notification identity: each concrete service posts under its own
 * notification id (distinct [notificationId] per channel, [NOTIF_IDS] map)
 * rather than one shared id that overwrote/cancelled the others. The four
 * services still exist as four entry points (each runtime starts its own);
 * multiplexing them into a single service was deliberately NOT done here
 * because [ChannelLinkRuntime.ensureRunning] / `app.stopService` address
 * services by concrete class, and a merge would rewire four call sites for
 * no quota win at targetSdk 35 (the quota is per-type, not per-service
 * instance) — distinct ids fix the overwrite/cancel bug without that risk.
 *
 * IMP-030 API 35 timeout: [onTimeout] (API 35, targetSdk 35) is overridden
 * to pause the runtime gracefully (stop the monitor, drop the foreground
 * notification) instead of letting the system kill the process. Below
 * API 35 the same path is reached via [onDestroy].
 */
abstract class ChannelKeepAliveService : Service() {

    protected abstract fun runtime(): ChannelLinkRuntime?

    protected open val channelId: String = "shiina-channels"
    protected open val notificationTitle: String = "Shiina messaging"

    /** IMP-030: this service's own foreground notification id (never shared). */
    protected abstract val notificationId: Int

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundWithNotification()
        val runtime = runtime()
        val listening = runtime?.sync() == true
        if (!listening) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    /**
     * IMP-030 (API 35): the system is about to time out this dataSync FGS.
     * Pause the runtime gracefully instead of crashing: stop the monitor
     * (reconnects resume from the persisted enabled flag on next start),
     * drop the foreground notification, and stop ourselves. The default
     * implementation kills the process without this cleanup.
     */
    override fun onTimeout(startId: Int) {
        pauseForTimeout()
        super.onTimeout(startId)
    }

    /** Shared graceful pause for [onTimeout] and [onDestroy]. */
    private fun pauseForTimeout() {
        runCatching { runtime()?.stop() }
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        runCatching { stopSelf() }
    }

    override fun onDestroy() {
        runtime()?.stop()
        super.onDestroy()
    }

    private fun startForegroundWithNotification() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(channelId, "Messaging channels", NotificationManager.IMPORTANCE_LOW)
            channel.description = "Keeps Telegram/Discord/Slack/WeChat receiving while the app is backgrounded."
            nm?.createNotificationChannel(channel)
        }
        val notification: Notification = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(notificationTitle)
            .setContentText("Listening for owner messages.")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(notificationId, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(notificationId, notification)
        }
    }

    companion object {
        /**
         * IMP-030: distinct foreground notification id per channel service.
         * The previous single shared id (7910 for all four) let one channel's
         * start/stop overwrite or cancel another channel's notification.
         * Telegram keeps the legacy 7910 so existing notification state and
         * any deep-link that assumed it keep working; the rest get their
         * own ids immediately below it.
         */
        const val NOTIF_TELEGRAM = 7910
        const val NOTIF_DISCORD = 7911
        const val NOTIF_SLACK = 7912
        const val NOTIF_WECHAT = 7913

        /** Channel id (as in [ShiinaChannels]) to its notification id. */
        val NOTIF_IDS: Map<String, Int> = mapOf(
            "telegram" to NOTIF_TELEGRAM,
            "discord" to NOTIF_DISCORD,
            "slack" to NOTIF_SLACK,
            "wechat" to NOTIF_WECHAT,
        )

        /** Back-compat alias: the legacy shared id is now Telegram's id. */
        const val NOTIF_ID = NOTIF_TELEGRAM
    }
}

/** Telegram keep-alive (declared in manifest, dataSync — wave 11J). */
class TelegramKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.telegram(this)
    override val notificationTitle: String = "Shiina Telegram"
    override val notificationId: Int = NOTIF_TELEGRAM
}

/** Discord keep-alive (declared in manifest, dataSync — wave 11J). */
class DiscordKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.discord(this)
    override val notificationTitle: String = "Shiina Discord"
    override val notificationId: Int = NOTIF_DISCORD
}

/** Slack keep-alive (declared in manifest, dataSync — wave 11J). */
class SlackKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.slack(this)
    override val notificationTitle: String = "Shiina Slack"
    override val notificationId: Int = NOTIF_SLACK
}

/** WeChat keep-alive (declared in manifest, dataSync — wave 11J). */
class WechatKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.wechat(this)
    override val notificationTitle: String = "Shiina WeChat"
    override val notificationId: Int = NOTIF_WECHAT
}
