package com.example.shiina.update

import com.example.shiina.diagnostics.DiagLog

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.shiina.MainActivity
import com.example.shiina.chat.AndroidSelfPort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** Where an update download stands; the Update page reads this, the service writes it. */
enum class UpdateDownloadPhase { Idle, Downloading, Done, Failed, Cancelled }

data class UpdateDownloadState(
    val phase: UpdateDownloadPhase = UpdateDownloadPhase.Idle,
    val tagName: String? = null,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    val filePath: String? = null,
    val error: UpdateError? = null,
)

/**
 * Process-wide view of the running update download. Living outside any
 * composable is the point: leaving the Update page (or locking the phone)
 * must not cancel a 150 MB download.
 */
object UpdateDownloadBus {
    val state = MutableStateFlow(UpdateDownloadState())
}

/**
 * Downloads an update APK as a foreground service, so the page that started
 * it can be left freely. The service holds a partial wake lock while copying
 * (a locked phone otherwise stalls the stream mid-file) and posts progress
 * to a notification with a Cancel action; when the file is verified it
 * stays as a tappable "ready" notification and the ready capsule offers the
 * install. The download itself is [Updater.download], unchanged apart from
 * its cooperative cancel check.
 */
class UpdateDownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var job: Job? = null
    @Volatile private var cancelled = false
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var lastNotifiedBytes = -1L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                cancelled = true
                if (job?.isActive != true) stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_START -> {
                if (job?.isActive == true) return START_REDELIVER_INTENT
                val release = intent.toRelease() ?: run {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                val asset = release.assets.firstOrNull() ?: run {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                cancelled = false
                lastNotifiedBytes = -1L
                ensureChannel()
                try {
                    startForegroundCompat(progressNotification(release.tagName, 0L, asset.sizeBytes))
                } catch (e: Exception) {
                    DiagLog.error(TAG, "startForeground failed for update download", e)
                    UpdateDownloadBus.state.value = UpdateDownloadState(
                        phase = UpdateDownloadPhase.Failed,
                        tagName = release.tagName,
                        error = UpdateError.Io("Could not start the download: ${e.message ?: e.javaClass.simpleName}"),
                    )
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                acquireWakeLock()
                job = scope.launch { runDownload(release, asset) }
                // Redelivered after a process kill with the same extras: the
                // download simply starts over from byte zero.
                return START_REDELIVER_INTENT
            }
            else -> {
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
    }

    private suspend fun runDownload(release: ReleaseInfo, asset: ReleaseAsset) {
        var result: DownloadResult? = null
        try {
            var attempt = 0
            while (attempt < MAX_ATTEMPTS && !cancelled) {
                attempt++
                UpdateDownloadBus.state.value = UpdateDownloadState(
                    phase = UpdateDownloadPhase.Downloading,
                    tagName = release.tagName,
                    totalBytes = asset.sizeBytes,
                )
                notifyProgress(release.tagName, 0L, asset.sizeBytes)
                val r = Updater.download(
                    applicationContext, release, asset,
                    onProgress = { done, total -> onProgress(release.tagName, done, total) },
                    isCancelled = { cancelled },
                )
                result = r
                if (r is DownloadResult.Done || cancelled) break
                val error = (r as DownloadResult.Failed).error
                // A digest mismatch means this exact file is wrong; fetching it
                // again cannot help. IMP-023: insufficient space is likewise
                // deterministic until the user frees space, so retrying three
                // times only wastes wake-lock time. Everything else (stall,
                // reset, HTTP) gets a fresh attempt.
                if (error is UpdateError.ChecksumMismatch || error is UpdateError.InsufficientSpace) break
                if (attempt < MAX_ATTEMPTS) delay(RETRY_DELAY_MS)
            }
        } catch (e: CancellationException) {
            // Scope cancelled by onDestroy; the state already says Cancelled.
            return
        }
        when {
            cancelled -> finishCancelled(release.tagName)
            result is DownloadResult.Done -> {
                UpdateDownloadBus.state.value = UpdateDownloadState(
                    phase = UpdateDownloadPhase.Done,
                    tagName = release.tagName,
                    totalBytes = asset.sizeBytes,
                    filePath = result.file.absolutePath,
                )
                detachWith(
                    plainNotification(
                        title = "Update downloaded",
                        text = "${release.tagName} is ready to install. Tap to install it.",
                        smallIcon = android.R.drawable.stat_sys_download_done,
                    ),
                )
            }
            result is DownloadResult.Failed -> {
                UpdateDownloadBus.state.value = UpdateDownloadState(
                    phase = UpdateDownloadPhase.Failed,
                    tagName = release.tagName,
                    totalBytes = asset.sizeBytes,
                    error = result.error,
                )
                detachWith(
                    plainNotification(
                        title = "Update download failed",
                        text = "${release.tagName} did not finish downloading. Tap to try again.",
                        smallIcon = android.R.drawable.stat_sys_warning,
                    ),
                )
            }
            else -> finishCancelled(release.tagName)
        }
        releaseWakeLock()
        stopSelf()
    }

    private fun onProgress(tagName: String, done: Long, total: Long) {
        UpdateDownloadBus.state.value = UpdateDownloadState(
            phase = UpdateDownloadPhase.Downloading,
            tagName = tagName,
            downloadedBytes = done,
            totalBytes = total,
        )
        // Notification updates are the expensive part; refresh at most every
        // few megabytes (progress still lands in the bus on every chunk).
        if (done - lastNotifiedBytes >= NOTIFY_STEP_BYTES) {
            lastNotifiedBytes = done
            notifyProgress(tagName, done, total)
        }
    }

    private fun finishCancelled(tagName: String?) {
        UpdateDownloadBus.state.value = UpdateDownloadState(
            phase = UpdateDownloadPhase.Cancelled,
            tagName = tagName,
            totalBytes = UpdateDownloadBus.state.value.totalBytes,
        )
        detachWith(
            plainNotification(
                title = "Update download cancelled",
                text = "Nothing was installed. Open Update to download it again.",
                smallIcon = android.R.drawable.stat_sys_download_done,
            ),
        )
        releaseWakeLock()
        stopSelf()
    }

    /** Leave [notification] behind as a plain, dismissible one, then stop being foreground. */
    private fun detachWith(notification: Notification) {
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, notification) }
        runCatching { stopForeground(STOP_FOREGROUND_DETACH) }
    }

    private fun notifyProgress(tagName: String, done: Long, total: Long) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIF_ID, progressNotification(tagName, done, total))
        }
    }

    private fun progressNotification(tagName: String, done: Long, total: Long): Notification {
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloading $tagName")
            .setContentText(if (total > 0L) "${done / (1024L * 1024L)} of ${total / (1024L * 1024L)} MB" else "Downloading...")
            .setContentIntent(openUpdateIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Cancel", cancelIntent())
        if (total > 0L) {
            builder.setProgress(100, (done * 100L / total).toInt().coerceIn(0, 100), false)
        } else {
            builder.setProgress(0, 0, true)
        }
        return builder.build()
    }

    private fun plainNotification(title: String, text: String, smallIcon: Int): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(openUpdateIntent())
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .build()

    private fun openUpdateIntent(): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            putExtra(AndroidSelfPort.EXTRA_SELF_SCREEN, "update")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        return PendingIntent.getActivity(
            this, REQUEST_OPEN, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun cancelIntent(): PendingIntent {
        val intent = Intent(this, UpdateDownloadService::class.java).setAction(ACTION_CANCEL)
        return PendingIntent.getService(
            this, REQUEST_CANCEL, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "App updates", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shows while an app update downloads, and when it is ready to install"
                    setShowBadge(false)
                },
            )
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        val type = foregroundType()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && type != 0) {
            startForeground(NOTIF_ID, notification, type)
        } else {
            startForeground(NOTIF_ID, notification)
        }
    }

    private fun foregroundType(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        return runCatching {
            packageManager.getServiceInfo(
                ComponentName(this, UpdateDownloadService::class.java), 0,
            ).foregroundServiceType
        }.getOrDefault(0)
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Shiina::UpdateDownload").apply {
            setReferenceCounted(false)
            // Timed as a failsafe only; released as soon as the download ends.
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { runCatching { if (it.isHeld) it.release() } }
        wakeLock = null
    }

    override fun onDestroy() {
        cancelled = true
        if (job?.isActive == true) {
            val current = UpdateDownloadBus.state.value
            if (current.phase == UpdateDownloadPhase.Downloading) {
                UpdateDownloadBus.state.value = current.copy(phase = UpdateDownloadPhase.Cancelled)
            }
        }
        scope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    private fun Intent?.toRelease(): ReleaseInfo? {
        val self = this ?: return null
        val tag = self.getStringExtra(EXTRA_TAG)?.takeIf { it.isNotBlank() } ?: return null
        val url = self.getStringExtra(EXTRA_ASSET_URL)?.takeIf { it.isNotBlank() } ?: return null
        val asset = ReleaseAsset(
            name = self.getStringExtra(EXTRA_ASSET_NAME) ?: "shiina-$tag.apk",
            browserDownloadUrl = url,
            digest = self.getStringExtra(EXTRA_ASSET_DIGEST),
            sizeBytes = self.getLongExtra(EXTRA_ASSET_SIZE, 0L),
        )
        return ReleaseInfo(
            tagName = tag,
            title = self.getStringExtra(EXTRA_TITLE) ?: "",
            htmlUrl = self.getStringExtra(EXTRA_HTML_URL) ?: "",
            assets = listOf(asset),
        )
    }

    companion object {
        private const val TAG = "ShiinaUpdate"

        const val ACTION_START = "com.example.shiina.update.START_DOWNLOAD"
        const val ACTION_CANCEL = "com.example.shiina.update.CANCEL_DOWNLOAD"

        private const val EXTRA_TAG = "tag"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_HTML_URL = "html_url"
        private const val EXTRA_ASSET_NAME = "asset_name"
        private const val EXTRA_ASSET_URL = "asset_url"
        private const val EXTRA_ASSET_DIGEST = "asset_digest"
        private const val EXTRA_ASSET_SIZE = "asset_size"

        private const val CHANNEL_ID = "shiina_update_download"
        private const val NOTIF_ID = 7301
        private const val REQUEST_OPEN = 7302
        private const val REQUEST_CANCEL = 7303

        private const val MAX_ATTEMPTS = 3
        private const val RETRY_DELAY_MS = 2_000L
        private const val NOTIFY_STEP_BYTES = 4L * 1024L * 1024L
        private const val WAKE_LOCK_TIMEOUT_MS = 6L * 60L * 60L * 1000L

        /**
         * Starts the download service; false when Android refused the start,
         * so the caller can say so instead of spinning forever.
         */
        fun start(context: Context, release: ReleaseInfo, asset: ReleaseAsset): Boolean {
            val intent = Intent(context, UpdateDownloadService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TAG, release.tagName)
                putExtra(EXTRA_TITLE, release.title)
                putExtra(EXTRA_HTML_URL, release.htmlUrl)
                putExtra(EXTRA_ASSET_NAME, asset.name)
                putExtra(EXTRA_ASSET_URL, asset.browserDownloadUrl)
                putExtra(EXTRA_ASSET_DIGEST, asset.digest)
                putExtra(EXTRA_ASSET_SIZE, asset.sizeBytes)
            }
            return runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
                true
            }.getOrElse {
                DiagLog.error(TAG, "could not start update download service", it)
                false
            }
        }

        /** Ask the running download to stop; the cooperative check ends it at the next chunk. */
        fun cancel(context: Context) {
            runCatching {
                context.applicationContext.startService(
                    Intent(context, UpdateDownloadService::class.java).setAction(ACTION_CANCEL),
                )
            }
        }
    }
}
