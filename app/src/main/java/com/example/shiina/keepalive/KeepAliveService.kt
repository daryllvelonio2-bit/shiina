package com.example.shiina.keepalive

import com.example.shiina.diagnostics.DiagLog

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.ForegroundServiceStartNotAllowedException
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * P239 foreground keep-alive service (host registers it in the manifest).
 *
 * What this service IS: a user-visible foreground service holding a
 * persistent notification, so Android's process-priority ranking keeps
 * Shiina's process warm while the user has asked for it here. It does NO
 * other work itself — no network, no wake locks, no timers, no polling.
 * Any real background work belongs to its own service/job, not this one;
 * the notification text says exactly that.
 *
 * Lifecycle honesty:
 * - `START_STICKY`: if the system kills the process (low memory), Android
 *   recreates the service with a null intent. On that null-intent restart
 *   the notification is re-posted, so the user still sees we are running.
 * - Low-memory trim: [onTrimMemory] with `TRIM_MEMORY_RUNNING_CRITICAL` (or
 *   `TRIM_MEMORY_COMPLETE`, i.e. stronger) calls [stopSelf] — under critical
 *   memory pressure the honest move is to release the process, not fight the
 *   system, and START_STICKY brings us back when memory allows.
 * - Android 14+ requires a typed foreground service: the host must declare
 *   a `foregroundServiceType` (specialUse with PROPERTY_SPECIAL_USE_FGS_SUBTYPE,
 *   or a narrower real type) and the matching FOREGROUND_SERVICE_* permission
 *   — see the manifest block in KeepAliveRoot's host report. Starting this
 *   service without that wiring fails loudly instead of faking "protected".
 *
 * Notification: NotificationCompat is used because androidx.core:core-ktx
 * is already a dependency (same as chat/PhoneToolsHost.kt). The channel is
 * created on API 26+ before posting; on API 29-33 the channel id is simply
 * unused by the compat builder path but harmless.
 */
    /**
     * Live keep-alive facts for KeepAliveRoot. Every value is read from
     * the real system API named in the comment; nothing is cached or
     * assumed. [fgsDeclared] is the GET_PERMISSIONS dump check for
     * FOREGROUND_SERVICE so the UI can say honestly whether the host
     * has wired the manifest yet.
     */
    data class KeepAliveState(
        /** PowerManager.isIgnoringBatteryOptimizations(package) right now. */
        val ignoringBatteryOptimizations: Boolean,
        /** AlarmManager.canScheduleExactAlarms() on API 31+; null below (not applicable). */
        val canScheduleExactAlarms: Boolean?,
        /** ActivityManager.getRunningServices contains KeepAliveService. */
        val serviceRunning: Boolean,
        /** FOREGROUND_SERVICE present in the installed manifest permission dump. */
        val foregroundServiceDeclared: Boolean,
        /** POST_NOTIFICATIONS granted (API 33+), true below (no runtime perm there). True when the service notification can post visually. */
        val canPostNotifications: Boolean,
    )

/**
 * IMP-138: only true critical-memory trims stop the keep-alive service.
 * TRIM_MEMORY_UI_HIDDEN (20) fires whenever the user presses Home and is
 * larger than RUNNING_CRITICAL (15), so a numeric >= check killed the
 * service on every backgrounding; match the exact critical signals instead:
 * exactly RUNNING_CRITICAL, or COMPLETE-or-stronger (levels above COMPLETE
 * do not exist today, but >= guards any future stronger trim).
 */
internal fun shouldStopForTrim(level: Int): Boolean =
    level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
        level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE

class KeepAliveService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel()
        val notification = buildNotification()
        // Platform startForeground(id, notification, type) is API 29+; minSdk
        // is 29, so no compat shim is needed. Type 0 = legacy untyped call,
        // which Android 14+ (targetSdk 35) rejects without a manifest
        // foregroundServiceType — that failure is caught here, logged honestly,
        // and the service stops instead of claiming to be running.
        val type = foregroundType()
        try {
            if (type != 0) {
                startForeground(NOTIFICATION_ID, notification, type)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: ForegroundServiceStartNotAllowedException) {
            // API 31+: startForegroundService from the background without an
            // exemption. Log honestly and stop — never claim running.
            DiagLog.error(TAG, "foreground start not allowed (background-start restriction?)", e)
            _running.value = false
            stopSelf()
            return START_NOT_STICKY
        } catch (e: Exception) {
            // Missing manifest type/permission on API 34+ lands here. Log it
            // honestly and stop — never claim the service is running.
            DiagLog.error(TAG, "startForeground failed (manifest FGS type/permission missing?)", e)
            _running.value = false
            stopSelf()
            return START_NOT_STICKY
        }
        _running.value = true
        return START_STICKY
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (shouldStopForTrim(level)) {
            DiagLog.warn(TAG, "Low-memory trim level=$level: stopping keep-alive; START_STICKY will recreate it if the system allows.")
            _running.value = false
            stopSelf()
        }
    }

    override fun onDestroy() {
        _running.value = false
        super.onDestroy()
    }

    private fun foregroundType(): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
        return runCatching {
            val info = packageManager.getServiceInfo(
                ComponentName(this, KeepAliveService::class.java),
                0,
            )
            info.foregroundServiceType
        }.getOrDefault(0)
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, "Keep-alive", NotificationManager.IMPORTANCE_LOW)
                        .apply { description = "Shows while the keep-alive foreground service is running." }
                )
            }
        }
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
            .setSmallIcon(
                applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.ic_dialog_info
            )
            .setContentTitle("Shiina is running")
            .setContentText("Keep-alive service is on. It does no work itself; it only keeps Shiina available.")
            .setOngoing(true)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    companion object {
        private const val TAG = "KeepAliveService"
        const val CHANNEL_ID = "shiina_keepalive"
        const val NOTIFICATION_ID = 23901

        fun startIntent(context: Context): Intent = Intent(context, KeepAliveService::class.java)

        /**
         * IMP-138: live running state, tracked by the service itself
         * (true after a successful startForeground, false on trim-stop,
         * start failure, or onDestroy). Read-only [StateFlow] for
         * KeepAliveRoot/UI; [isRunning] remains the ActivityManager query.
         */
        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        /**
         * IMP-138: best-effort FGS start that never throws the API 31+
         * background-start rejection at the caller.
         * [ForegroundServiceStartNotAllowedException] is caught, logged,
         * and reported as false (service not running).
         */
        fun tryStart(context: Context): Boolean = try {
            ContextCompat.startForegroundService(context, startIntent(context))
            true
        } catch (e: ForegroundServiceStartNotAllowedException) {
            DiagLog.error(TAG, "startForegroundService not allowed (API 31+ background-start restriction?)", e)
            _running.value = false
            false
        } catch (e: Exception) {
            DiagLog.error(TAG, "startForegroundService failed", e)
            false
        }

        /** True when ActivityManager reports this service among running services (our own process only). */
        fun isRunning(context: Context): Boolean {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return false
            @Suppress("DEPRECATION")
            val running = am.getRunningServices(Int.MAX_VALUE) ?: return false
            return running.any { it.service?.className == KeepAliveService::class.java.name }
        }

        fun readState(context: Context): KeepAliveState {
            val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            val ignoring = power?.isIgnoringBatteryOptimizations(context.packageName) == true

            val canExact: Boolean? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager)?.canScheduleExactAlarms()
            } else {
                null
            }

            val declared = runCatching {
                val pm = context.packageManager
                val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.getPackageInfo(
                        context.packageName,
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                }
                info.requestedPermissions?.contains("android.permission.FOREGROUND_SERVICE") == true
            }.getOrDefault(false)

            val canPost = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, android.Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }

            return KeepAliveState(
                ignoringBatteryOptimizations = ignoring,
                canScheduleExactAlarms = canExact,
                serviceRunning = isRunning(context),
                foregroundServiceDeclared = declared,
                canPostNotifications = canPost,
            )
        }

        /** Real intent: Android's battery-optimisation exemption dialog for this app. */
        fun batteryExemptionIntent(context: Context): Intent =
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
                .setData(android.net.Uri.parse("package:${context.packageName}"))

        /** Real intent: API 31+ exact-alarm page for this app; older devices go to app details. */
        fun exactAlarmIntent(context: Context): Intent =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                    .setData(android.net.Uri.parse("package:${context.packageName}"))
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                    .setData(android.net.Uri.parse("package:${context.packageName}"))
            }
    }
}
