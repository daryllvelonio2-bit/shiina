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
 */
abstract class ChannelKeepAliveService : Service() {

    protected abstract fun runtime(): ChannelLinkRuntime?

    protected open val channelId: String = "shiina-channels"
    protected open val notificationTitle: String = "Shiina messaging"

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
            startForeground(NOTIF_ID, notification, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    companion object {
        const val NOTIF_ID = 7910
    }
}

/** Telegram keep-alive (declared in manifest, dataSync — wave 11J). */
class TelegramKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.telegram(this)
    override val notificationTitle: String = "Shiina Telegram"
}

/** Discord keep-alive (declared in manifest, dataSync — wave 11J). */
class DiscordKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.discord(this)
    override val notificationTitle: String = "Shiina Discord"
}

/** Slack keep-alive (declared in manifest, dataSync — wave 11J). */
class SlackKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.slack(this)
    override val notificationTitle: String = "Shiina Slack"
}

/** WeChat keep-alive (declared in manifest, dataSync — wave 11J). */
class WechatKeepAliveService : ChannelKeepAliveService() {
    override fun runtime(): ChannelLinkRuntime? = ShiinaChannels.wechat(this)
    override val notificationTitle: String = "Shiina WeChat"
}
