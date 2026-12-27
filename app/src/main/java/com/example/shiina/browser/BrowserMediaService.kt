package com.example.shiina.browser

import com.example.shiina.diagnostics.DiagLog

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

/**
 * Foreground service that keeps Shiina's process alive at foreground
 * priority while a built-in-browser page is actually playing audible
 * media, so music/video keeps playing after the user leaves Shiina for
 * another app (EMUI otherwise freezes the hidden window's WebView).
 *
 * It does no media work itself — no player, no wake locks, no timers.
 * [BrowserMediaKeeper] starts it only while a page reports unpaused,
 * unmuted audio/video, and stops it after two quiet checks. Declared
 * `mediaPlayback` in the manifest (IMP-120); if Android refuses the start
 * (background-start rules on an agent-started page), it logs and stops —
 * the task service still covers agent runs, and the keeper retries on the
 * next check. [onDestroy] clears the keeper's `serviceStarted` flag so a
 * stopped service (trim-memory `stopSelf`, failure) can restart.
 */
class BrowserMediaService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val type = foregroundType()
        try {
            if (type != 0) startForeground(NOTIFICATION_ID, buildNotification(), type)
            else startForeground(NOTIFICATION_ID, buildNotification())
        } catch (e: Exception) {
            DiagLog.error(TAG, "startForeground failed (manifest FGS type/permission missing?)", e)
            stopSelf()
            return START_NOT_STICKY
        }
        return START_NOT_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // Under critical memory pressure, release the foreground rank instead
        // of fighting the system for RAM (the keeper restarts us if media is
        // still playing once pressure eases; onDestroy clears its flag).
        if (BrowserTrimPolicy.shouldStopOnTrim(level)) {
            DiagLog.warn(TAG, "Low-memory trim level=$level: stopping browser media service.")
            stopSelf()
        }
    }

    private fun foregroundType(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        return runCatching {
            packageManager.getServiceInfo(ComponentName(this, BrowserMediaService::class.java), 0)
                .foregroundServiceType
        }.getOrDefault(0)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Browser media", NotificationManager.IMPORTANCE_LOW)
                        .apply { description = "Shows while browser audio/video is playing in the background." }
                )
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // IMP-120: keeper's serviceStarted must not stay true after stopSelf
        // (trim-memory or failure), or the service can never restart.
        BrowserMediaKeeper.markServiceStopped()
    }

    private fun buildNotification(): android.app.Notification {
        val launch = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launch?.let { base ->
            val intent = Intent(base).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            PendingIntent.getActivity(
                this, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info)
            .setContentTitle("Browser media playing")
            .setContentText("Shiina keeps browser audio/video playing in the background.")
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "BrowserMediaService"
        const val CHANNEL_ID = "shiina_browser_media"
        const val NOTIFICATION_ID = 23902

        fun startIntent(context: Context): Intent = Intent(context, BrowserMediaService::class.java)
    }
}

/**
 * IMP-120 pure trim-memory decision for [BrowserMediaService.onTrimMemory]:
 * stop only at RUNNING_CRITICAL (15) or above, so ordinary background
 * trims never kill playing browser media. Kept pure for JVM tests; the
 * service routes its check through here so the rule is exercised, not
 * just mirrored.
 */
object BrowserTrimPolicy {
    const val TRIM_MEMORY_RUNNING_CRITICAL = 15

    fun shouldStopOnTrim(level: Int): Boolean = level >= TRIM_MEMORY_RUNNING_CRITICAL
}
