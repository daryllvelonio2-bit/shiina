package com.example.shiina.files.sandbox

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.shiina.diagnostics.DiagLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * IMP-019 — foreground host for first-run sandbox unpack (61.8 MB
 * rootfs.tar.xz → 245 MB) so a 10–30 s extraction survives
 * backgrounding, with live byte-level progress in the notification.
 *
 * Declared `specialUse` in the manifest (FOREGROUND_SERVICE_SPECIAL_USE
 * already declared). Started via [RuntimePreparer.ensure]; if the
 * platform rejects the background start (API 31+), the caller falls back
 * to the in-process IO job. On completion the service stops itself and
 * reports back through [RuntimePreparer.markPrepareSucceeded] /
 * [RuntimePreparer.markPrepareFailed].
 */
class RuntimeInstallService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        runCatching { startForegroundTyped(NOTIF_ID, notification("Preparing Linux runtime…", 5)) }
            .onFailure { DiagLog.warn(TAG, "startForeground failed", it) }
        if (job?.isActive != true) {
            job = scope.launch {
                try {
                    val st = RuntimePreparer.prepareState ?: SandboxState.get(applicationContext)
                    val dirs = RuntimePreparer.prepareDirs ?: st.dirs
                    RootfsInstaller.create(applicationContext, dirs, st)
                        .install { step, pct ->
                            val text = "${step.label} ($pct%)"
                            runCatching { startForegroundTyped(NOTIF_ID, notification(text, pct)) }
                        }
                    RuntimePreparer.markPrepareSucceeded()
                } catch (e: CancellationException) {
                    DiagLog.warn(TAG, "runtime install cancelled", e)
                    throw e
                } catch (e: Exception) {
                    RuntimePreparer.markPrepareFailed()
                    DiagLog.warn(TAG, "runtime install failed", e)
                } finally {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        scope.coroutineContext[kotlinx.coroutines.Job]?.cancel()
        super.onDestroy()
    }

    private fun notification(text: String, pct: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Shiina Linux runtime")
            .setContentText(text)
            .setProgress(100, pct.coerceIn(0, 100), pct <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()

    private fun startForegroundTyped(id: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(id, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(id, notification)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Runtime install", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    companion object {
        private const val TAG = "RuntimeInstallService"
        private const val CHANNEL_ID = "runtime_install"
        private const val NOTIF_ID = 24_900

        fun start(context: Context): Boolean = runCatching {
            ContextCompat.startForegroundService(
                context.applicationContext,
                Intent(context.applicationContext, RuntimeInstallService::class.java),
            )
            true
        }.getOrElse {
            DiagLog.warn(TAG, "startForegroundService rejected; falling back to in-process install", it)
            false
        }
    }
}
