package com.example.shiina.permissions2

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * P237 permission parity data + live device reading (host wires the root).
 *
 * Honesty contract (Shiina todo P237: "honest in-app explanations"):
 * - Declared-or-not comes from a live dump of this app's own manifest via
 *   `PackageManager.getPackageInfo(pkg, GET_PERMISSIONS).requestedPermissions`
 *   ([declaredPermissions]) — the real `<uses-permission>` set compiled into
 *   the installed APK, never a hardcoded copy of the manifest.
 * - Granted-or-not comes from live `Context.checkSelfPermission` per row,
 *   with two special-access rows (exact alarm, install packages) whose real
 *   grant state is an app-op, surfaced next to the raw check result.
 * - SPECIAL-ACCESS rows (exact alarm, install packages) are app-ops, not
 *   runtime permissions. Their GrantState comes from the real app-op APIs
 *   (`AlarmManager.canScheduleExactAlarms()`,
 *   `PackageManager.canRequestPackageInstalls()`); the raw
 *   checkSelfPermission result is kept visible in the detail line but never
 *   drives the state. On API < 31 the exact-alarm row is NOT_APPLICABLE.
 * - POST_NOTIFICATIONS below API 33 is NOT_APPLICABLE (per-app/channel
 *   settings instead); RECEIVE_BOOT_COMPLETED is a normal permission, so
 *   when declared its state follows checkSelfPermission like any other.
 * - A permission absent from the manifest is reported
 *   [GrantState.NOT_DECLARED] ("Not declared in manifest") and gets no
 *   action — Android cannot grant what was never declared, so the row must
 *   not pretend otherwise. (BACKGROUND_LOCATION is the special case: it is
 *   app-details-only even when declared, API 30+ ignores runtime requests.)
 * - Rationale text is the static [RATIONALE] map below (authored here, per
 *   permission); it describes what feature needs the permission and what
 *   stays off without it. No "protected"/safe claims are made anywhere.
 *
 * MANIFEST PARITY (2026-12-16 re-audit of AndroidManifest.xml; live
 * GET_PERMISSIONS is the truth at runtime): the manifest declares 35
 * permissions and EVERY one now has a [SPECS] row (the 17 rows added in
 * this pass: INTERNET, ACCESS_NETWORK_STATE, SYSTEM_ALERT_WINDOW,
 * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, ACCESS_WIFI_STATE,
 * CHANGE_WIFI_STATE, BLUETOOTH_CONNECT, READ_PHONE_STATE,
 * READ_EXTERNAL_STORAGE, PACKAGE_USAGE_STATS, FOREGROUND_SERVICE,
 * FOREGROUND_SERVICE_SPECIAL_USE, FOREGROUND_SERVICE_DATA_SYNC, WAKE_LOCK,
 * ANSWER_PHONE_CALLS, READ_PHONE_NUMBERS, WRITE_SECURE_SETTINGS).
 * NOT_DECLARED rows in [SPECS] (RECEIVE_SMS, all health.*, CAMERA,
 * ACCESS_BACKGROUND_LOCATION — 15 rows) correctly show "Not declared" with
 * no button until the manifest declares them — adding a <uses-permission>
 * is a manifest-owner decision (see the manifest-needs list in the P237
 * report), not something this explainer fakes around.
 *
 * Special-access rows beyond exact-alarm/install: SYSTEM_ALERT_WINDOW
 * (`Settings.canDrawOverlays`), REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
 * (`PowerManager.isIgnoringBatteryOptimizations`), PACKAGE_USAGE_STATS
 * (AppOps `OPSTR_GET_USAGE_STATS`). API-gated rows: READ_EXTERNAL_STORAGE
 * is NOT_APPLICABLE on API 33+ (manifest caps it at maxSdk 32 — scoped
 * storage replaced it); FOREGROUND_SERVICE_DATA_SYNC / _SPECIAL_USE are
 * NOT_APPLICABLE below API 34 (the permissions do not exist there).
 * WRITE_SECURE_SETTINGS is signature/privileged-level: checkSelfPermission
 * is denied for this ordinary app, and its row says the only real grants
 * are the phone helper / `adb shell pm grant` — no button fakes a grant.
 */

enum class GrantState { GRANTED, DENIED, NOT_DECLARED, NOT_APPLICABLE }

/** Where a row's button goes. Null action (see PermissionExplainerData.actionFor) = no button. */
enum class PermissionActionKind {
    /** In-app runtime request dialog for a dangerous permission that is denied. */
    RUNTIME,

    /** Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM for this package (API 31+). */
    EXACT_ALARM_SETTINGS,

    /** Settings.ACTION_APP_NOTIFICATION_SETTINGS for this package. */
    NOTIFICATION_SETTINGS,

    /** Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES for this package (API 26+). */
    INSTALL_PACKAGES_SETTINGS,

    /** Settings.ACTION_MANAGE_OVERLAY_PERMISSION for this package (API 23+; minSdk 29). */
    OVERLAY_SETTINGS,

    /** Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS for this package (API 23+). */
    BATTERY_OPT_SETTINGS,

    /** Settings.ACTION_USAGE_ACCESS_SETTINGS (API 21+; no package extra — system list). */
    USAGE_ACCESS_SETTINGS,

    /** Settings.ACTION_APPLICATION_DETAILS_SETTINGS for this package (fallback / revoke). */
    APP_DETAILS,
}

data class PermissionSpec(
    val permission: String,
    val title: String,
    val group: String,
    /** True when Android treats this as a runtime (dangerous) permission. */
    val dangerousRuntime: Boolean,
    val actionKind: PermissionActionKind,
)

data class PermissionSnapshot(
    val spec: PermissionSpec,
    val declared: Boolean,
    /** Raw Context.checkSelfPermission result, kept visible even for special-access rows. */
    val checkGranted: Boolean,
    val state: GrantState,
    /** One-line live-API detail shown under the rationale (which API said what). */
    val detail: String,
)

object PermissionExplainerData {

    /** Static rationale map: permission -> why the feature needs it / what stays off without it. */
    val RATIONALE: Map<String, String> = mapOf(
        "android.permission.READ_SMS" to
            "Read texts so Shiina can search and summarise messages you ask about. Without it, SMS reads report permission denied.",
        "android.permission.RECEIVE_SMS" to
            "Be told when a text arrives so Shiina can react without polling your inbox. Without it, incoming texts are not seen live.",
        "android.permission.SEND_SMS" to
            "Send a text when you ask Shiina to. Without it, sending reports permission denied and nothing is sent.",
        "android.permission.READ_CALL_LOG" to
            "Read recent calls so Shiina can answer questions about who called and when. Without it, call-log reads report permission denied.",
        "android.permission.WRITE_CALL_LOG" to
            "Add or update call-log entries when a feature you asked for needs it. Without it, call-log writes report permission denied.",
        "android.permission.READ_CONTACTS" to
            "Look up names and numbers so calls and messages can show who they belong to. Without it, contacts appear as raw numbers.",
        "android.permission.WRITE_CONTACTS" to
            "Create or update contacts when you ask Shiina to save one. Without it, contact writes report permission denied.",
        "android.permission.READ_CALENDAR" to
            "Read events so Shiina can answer what is on and warn about clashes. Without it, calendar reads report permission denied.",
        "android.permission.WRITE_CALENDAR" to
            "Add events when you ask Shiina to schedule something. Without it, calendar writes report permission denied.",
        "android.permission.READ_MEDIA_IMAGES" to
            "See photos in your library when you ask Shiina to attach or describe one. Without it, use the system photo picker for single picks.",
        "android.permission.READ_MEDIA_VIDEO" to
            "See videos in your library when you ask Shiina to work with one. Without it, video reads report permission denied.",
        "android.permission.READ_MEDIA_AUDIO" to
            "See music and recordings in your library when you ask Shiina to play or transcribe one. Without it, audio reads report permission denied.",
        "android.permission.health.READ_STEPS" to
            "Read step counts from Health Connect when you ask about activity. Without it, health reads report permission denied.",
        "android.permission.health.READ_HEART_RATE" to
            "Read heart-rate samples from Health Connect when you ask about them. Without it, health reads report permission denied.",
        "android.permission.health.READ_SLEEP" to
            "Read sleep sessions from Health Connect when you ask about rest. Without it, health reads report permission denied.",
        "android.permission.health.READ_DISTANCE" to
            "Read distance travelled from Health Connect when you ask about movement. Without it, health reads report permission denied.",
        "android.permission.health.READ_ACTIVE_CALORIES_BURNED" to
            "Read active-calorie samples from Health Connect when you ask about exercise effort. Without it, health reads report permission denied.",
        "android.permission.health.READ_TOTAL_CALORIES_BURNED" to
            "Read total-calorie samples from Health Connect when you ask about energy use. Without it, health reads report permission denied.",
        "android.permission.health.READ_WEIGHT" to
            "Read weight records from Health Connect when you ask about them. Without it, health reads report permission denied.",
        "android.permission.health.READ_EXERCISE" to
            "Read exercise sessions from Health Connect when you ask about workouts. Without it, health reads report permission denied.",
        "android.permission.health.WRITE_STEPS" to
            "Write step records to Health Connect when a feature you asked for records activity. Without it, health writes report permission denied.",
        "android.permission.health.WRITE_DISTANCE" to
            "Write distance records to Health Connect when a feature you asked for records movement. Without it, health writes report permission denied.",
        "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED" to
            "Write active-calorie records to Health Connect when a feature you asked for records effort. Without it, health writes report permission denied.",
        "android.permission.health.WRITE_WEIGHT" to
            "Write weight records to Health Connect when a feature you asked for records a weigh-in. Without it, health writes report permission denied.",
        "android.permission.CAMERA" to
            "Use the camera directly when you ask Shiina to capture a photo or scan something. Without it, camera capture reports permission denied; the system camera app still works as a workaround.",
        "android.permission.RECORD_AUDIO" to
            "Microphone access: record your voice for voice input and calls. Without it, microphone features report permission denied and stay off.",
        "android.permission.ACCESS_FINE_LOCATION" to
            "Know your precise location when you ask where something is or share a place. Without it, location reads report permission denied or approximate only.",
        "android.permission.ACCESS_COARSE_LOCATION" to
            "Know your approximate (city-level) location when precise location is off. Without it, even approximate location reads report permission denied.",
        "android.permission.ACCESS_BACKGROUND_LOCATION" to
            "Know your location while Shiina is in the background, only if you grant background access in app settings. Android 11+ never grants this from an in-app prompt.",
        "android.permission.SCHEDULE_EXACT_ALARM" to
            "Fire alarms and timers at the exact second you set, even in Doze. This is a special app-op, not a runtime permission: Android grants it in system settings, and without it alarms are inexact.",
        "android.permission.POST_NOTIFICATIONS" to
            "Post notifications (including the keep-alive service notification). On Android 13+ this needs your runtime grant; below Android 13 it is per-app/channel settings instead.",
        "android.permission.REQUEST_INSTALL_PACKAGES" to
            "Hand downloaded APKs to the system installer when you choose to install an update. This is a special app-op: without it, Shiina can download but cannot prompt to install.",
        "android.permission.RECEIVE_BOOT_COMPLETED" to
            "Be told when the phone finishes booting. This is a normal permission granted at install when declared — there is no runtime prompt and no toggle; without declaring it, no boot receiver can ever run.",
        "android.permission.INTERNET" to
            "Reach the network: model providers, update checks and channel gateways. This is a normal permission granted at install when declared — no prompt, no toggle.",
        "android.permission.ACCESS_NETWORK_STATE" to
            "Tell whether a network is connected before a call is attempted, so failures can be reported honestly. Normal permission, granted at install when declared.",
        "android.permission.SYSTEM_ALERT_WINDOW" to
            "Draw the floating capsule overlay. This is a special access, not a runtime permission: Android grants it on its own page (Settings.canDrawOverlays), and without it the capsule cannot appear.",
        "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" to
            "Ask to be exempt from battery optimisation so scheduled work is not delayed. Special access: Android grants it on its own page (PowerManager.isIgnoringBatteryOptimizations).",
        "android.permission.ACCESS_WIFI_STATE" to
            "Read Wi-Fi state (connected SSID/bandwidth facts) for device-status answers. Normal permission, granted at install when declared.",
        "android.permission.CHANGE_WIFI_STATE" to
            "Change Wi-Fi state only when a feature you asked for needs it (e.g. toggling Wi-Fi). Normal permission, granted at install when declared; nothing toggles Wi-Fi without such a request.",
        "android.permission.BLUETOOTH_CONNECT" to
            "Connect to Bluetooth devices (audio/headset features) on Android 12+. Runtime permission: without it, Bluetooth reads report permission denied.",
        "android.permission.READ_PHONE_STATE" to
            "Read telephony state (network/phone facts for device-status answers). Runtime permission: without it, those reads report permission denied.",
        "android.permission.READ_EXTERNAL_STORAGE" to
            "Legacy shared-storage reads on Android 12 and below (the manifest caps this at API 32). From Android 13 scoped storage replaced it, so the row is not applicable there; use the photo picker / media permissions instead.",
        "android.permission.PACKAGE_USAGE_STATS" to
            "See app-usage facts (which app is in front, last-used times) for phone-control answers. Special access: Android grants it on the Usage access page (AppOps GET_USAGE_STATS); there is no runtime prompt.",
        "android.permission.FOREGROUND_SERVICE" to
            "Run a visible foreground service (the keep-alive notification). Normal permission granted at install when declared on API 28+; the typed variants below refine it on API 34+.",
        "android.permission.FOREGROUND_SERVICE_SPECIAL_USE" to
            "Declare the keep-alive service's specialUse type on Android 14+. Normal permission granted at install when declared; not applicable below API 34.",
        "android.permission.FOREGROUND_SERVICE_DATA_SYNC" to
            "Declare the messaging-channel keep-alive services' dataSync type on Android 14+. Normal permission granted at install when declared; not applicable below API 34.",
        "android.permission.WAKE_LOCK" to
            "Hold a partial wake lock briefly so a finishing task is not frozen mid-write. Normal permission, granted at install when declared.",
        "android.permission.ANSWER_PHONE_CALLS" to
            "Answer/end calls only while Shiina holds the default phone app role. Runtime permission: without the role/grant, call control reports permission denied and the dialer stays inert.",
        "android.permission.READ_PHONE_NUMBERS" to
            "Read the device's own number(s) for the default-dialer role. Runtime permission (with READ_PHONE_STATE group): without it, own-number reads report permission denied.",
        "android.permission.WRITE_SECURE_SETTINGS" to
            "Write secure settings (wireless-debugging auto-on/restore) via the phone helper. Signature/privileged-level permission: an ordinary install can never hold it — the real grants are the helper or `adb shell pm grant`, never an in-app toggle.",
        "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to
            "See only the photos and videos you explicitly select (partial media access, API 34+). Without it, Shiina falls back to the full media reads or the system photo picker.",
        "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" to
            "Keep media playback running in the delivered foreground service on Android 14+. Normal permission granted at install when declared.",
    )

    /**
     * Every permission in the P237 todo list, in display order: SMS, call log,
     * contacts, calendar, media (images/video/audio), health (the full
     * Health Connect set Shiina declares), camera, audio, location, exact
     * alarm, notifications, install packages, boot.
     *
     * Special rows: background location is app-details only (API 30+ ignores
     * runtime requests for it); exact alarm / install-packages / notifications
     * open their dedicated system settings pages.
     */
    val SPECS: List<PermissionSpec> = listOf(
        PermissionSpec("android.permission.READ_SMS", "Read SMS", "SMS", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.RECEIVE_SMS", "Receive SMS", "SMS", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.SEND_SMS", "Send SMS", "SMS", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_CALL_LOG", "Read call log", "Call log", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.WRITE_CALL_LOG", "Write call log", "Call log", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_CONTACTS", "Read contacts", "Contacts", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.WRITE_CONTACTS", "Write contacts", "Contacts", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_CALENDAR", "Read calendar", "Calendar", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.WRITE_CALENDAR", "Write calendar", "Calendar", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_MEDIA_IMAGES", "Images (media)", "Media", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_MEDIA_VIDEO", "Video (media)", "Media", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_MEDIA_AUDIO", "Audio (media)", "Media", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_STEPS", "Steps (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_HEART_RATE", "Heart rate (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_SLEEP", "Sleep (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_DISTANCE", "Distance (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_ACTIVE_CALORIES_BURNED", "Active calories (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_TOTAL_CALORIES_BURNED", "Total calories (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_WEIGHT", "Weight (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.READ_EXERCISE", "Exercise (health, read)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.WRITE_STEPS", "Steps (health, write)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.WRITE_DISTANCE", "Distance (health, write)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.WRITE_ACTIVE_CALORIES_BURNED", "Active calories (health, write)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.health.WRITE_WEIGHT", "Weight (health, write)", "Health", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.CAMERA", "Camera", "Camera & audio", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.RECORD_AUDIO", "Microphone (record audio)", "Camera & audio", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.ACCESS_FINE_LOCATION", "Precise location", "Location", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.ACCESS_COARSE_LOCATION", "Approximate location", "Location", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.ACCESS_BACKGROUND_LOCATION", "Background location", "Location", true, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.SCHEDULE_EXACT_ALARM", "Exact alarms", "Exact alarm", false, PermissionActionKind.EXACT_ALARM_SETTINGS),
        PermissionSpec("android.permission.POST_NOTIFICATIONS", "Notifications", "Notifications", true, PermissionActionKind.NOTIFICATION_SETTINGS),
        PermissionSpec("android.permission.REQUEST_INSTALL_PACKAGES", "Install packages", "Install packages", false, PermissionActionKind.INSTALL_PACKAGES_SETTINGS),
        // 2026-12-16 manifest-parity pass: every remaining declared permission.
        PermissionSpec("android.permission.INTERNET", "Internet", "Network", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.ACCESS_NETWORK_STATE", "Network state", "Network", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.ACCESS_WIFI_STATE", "Wi-Fi state (read)", "Network", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.CHANGE_WIFI_STATE", "Wi-Fi state (change)", "Network", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.SYSTEM_ALERT_WINDOW", "Draw over apps (overlay)", "Overlay & battery", false, PermissionActionKind.OVERLAY_SETTINGS),
        PermissionSpec("android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS", "Ignore battery optimisation", "Overlay & battery", false, PermissionActionKind.BATTERY_OPT_SETTINGS),
        PermissionSpec("android.permission.BLUETOOTH_CONNECT", "Bluetooth connect", "Bluetooth & phone", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_PHONE_STATE", "Phone state", "Bluetooth & phone", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.ANSWER_PHONE_CALLS", "Answer phone calls", "Bluetooth & phone", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_PHONE_NUMBERS", "Phone numbers", "Bluetooth & phone", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.READ_EXTERNAL_STORAGE", "Shared storage (legacy)", "Storage (legacy)", true, PermissionActionKind.RUNTIME),
        // IMP-113: partial photo access (API 34+ "Select photos and videos").
        PermissionSpec("android.permission.READ_MEDIA_VISUAL_USER_SELECTED", "Selected photos only (partial media)", "Media", true, PermissionActionKind.RUNTIME),
        PermissionSpec("android.permission.PACKAGE_USAGE_STATS", "Usage access", "Usage & secure settings", false, PermissionActionKind.USAGE_ACCESS_SETTINGS),
        PermissionSpec("android.permission.WRITE_SECURE_SETTINGS", "Write secure settings", "Usage & secure settings", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.FOREGROUND_SERVICE", "Foreground service", "Foreground service", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.FOREGROUND_SERVICE_SPECIAL_USE", "Foreground service (special use)", "Foreground service", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.FOREGROUND_SERVICE_DATA_SYNC", "Foreground service (data sync)", "Foreground service", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK", "Foreground service (media playback)", "Foreground service", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.WAKE_LOCK", "Wake lock", "Foreground service", false, PermissionActionKind.APP_DETAILS),
        PermissionSpec("android.permission.RECEIVE_BOOT_COMPLETED", "Run after boot", "Boot", false, PermissionActionKind.APP_DETAILS),
    )

    /** The real manifest-declared permission set of the installed app (GET_PERMISSIONS dump). */
    fun declaredPermissions(context: Context): Set<String> {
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
        return info.requestedPermissions?.toSet() ?: emptySet()
    }

    private fun alarmManager(context: Context): AlarmManager? =
        context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager

    /** Real AppOps check for PACKAGE_USAGE_STATS (op GET_USAGE_STATS for this uid/package). */
    private fun usageAccessGranted(context: Context): Boolean = runCatching {
        val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? android.app.AppOpsManager
            ?: return false
        @Suppress("DEPRECATION")
        val mode = appOps.checkOpNoThrow(
            android.app.AppOpsManager.OPSTR_GET_USAGE_STATS,
            android.os.Process.myUid(),
            context.packageName,
        )
        mode == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    /** Live snapshot for every spec row: declared? checkSelfPermission? special-op state? */
    fun snapshots(context: Context): List<PermissionSnapshot> {
        val declaredSet = declaredPermissions(context)
        val sdk = Build.VERSION.SDK_INT
        return SPECS.map { spec ->
            val declared = spec.permission in declaredSet
            val checkGranted =
                context.checkSelfPermission(spec.permission) == PackageManager.PERMISSION_GRANTED
            val checkWord = if (checkGranted) "granted" else "denied"
            val (state, detail) = when {
                // API-gated rows first: on these API levels the permission does
                // not exist for this app, whatever the dump says.
                spec.permission == "android.permission.READ_EXTERNAL_STORAGE" &&
                    sdk >= Build.VERSION_CODES.TIRAMISU -> GrantState.NOT_APPLICABLE to
                    "Scoped storage replaced shared-storage reads at API 33; the manifest caps " +
                        "READ_EXTERNAL_STORAGE at maxSdkVersion 32, so it is not applicable on this device (API $sdk)"

                // IMP-113: partial photo selection (API 34+) — "Select photos
                // and videos" grants only this, so the media rows must not
                // claim a full grant or show a plain Off for it.
                spec.permission == "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" &&
                    sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                    val partial = context.checkSelfPermission(spec.permission) == PackageManager.PERMISSION_GRANTED
                    (if (partial) GrantState.GRANTED else GrantState.DENIED) to
                        (if (partial) {
                            "Partial media access granted · checkSelfPermission: granted — Shiina sees only the photos and videos you selected."
                        } else {
                            "No partial selection · checkSelfPermission: denied (API 34+ \"Select photos and videos\" grants this)."
                        })
                }

                spec.permission == "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" &&
                    sdk < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> GrantState.NOT_APPLICABLE to
                    "Partial media access starts at API 34; on this device (API $sdk) the full media grant applies."

                // The READ_MEDIA_* pair only exists from API 33; below that the
                // readable grant is READ_EXTERNAL_STORAGE, so a tap here could
                // never grant anything and the app still could not read media.
                spec.permission in setOf(
                    "android.permission.READ_MEDIA_IMAGES",
                    "android.permission.READ_MEDIA_VIDEO",
                    "android.permission.READ_MEDIA_AUDIO",
                ) && sdk < Build.VERSION_CODES.TIRAMISU -> GrantState.NOT_APPLICABLE to
                    "Partial media access starts at API 33; on this device (API $sdk) " +
                        "READ_EXTERNAL_STORAGE is the grant that lets Shiina read photos"

                (spec.permission == "android.permission.FOREGROUND_SERVICE_DATA_SYNC" ||
                    spec.permission == "android.permission.FOREGROUND_SERVICE_SPECIAL_USE") &&
                    sdk < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> GrantState.NOT_APPLICABLE to
                    "Typed foreground-service permissions start at API 34; this device is API $sdk " +
                        "(the untyped FOREGROUND_SERVICE declaration applies here)"

                !declared -> GrantState.NOT_DECLARED to
                    "Not declared in manifest (GET_PERMISSIONS dump) · checkSelfPermission: $checkWord"

                spec.permission == "android.permission.SYSTEM_ALERT_WINDOW" -> {
                    val can = Settings.canDrawOverlays(context)
                    (if (can) GrantState.GRANTED else GrantState.DENIED) to
                        "Special access, not runtime (checkSelfPermission: $checkWord expected) · " +
                            "Settings.canDrawOverlays: ${if (can) "yes" else "no"}"
                }

                spec.permission == "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" -> {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    val ignoring = pm?.isIgnoringBatteryOptimizations(context.packageName) == true
                    (if (ignoring) GrantState.GRANTED else GrantState.DENIED) to
                        "Special access, not runtime (checkSelfPermission: $checkWord expected) · " +
                            "PowerManager.isIgnoringBatteryOptimizations: ${if (ignoring) "yes" else "no"}"
                }

                spec.permission == "android.permission.PACKAGE_USAGE_STATS" -> {
                    val granted = usageAccessGranted(context)
                    (if (granted) GrantState.GRANTED else GrantState.DENIED) to
                        "Special access, not runtime (checkSelfPermission: $checkWord expected) · " +
                            "AppOps GET_USAGE_STATS: ${if (granted) "granted" else "not granted"}"
                }

                spec.permission == "android.permission.WRITE_SECURE_SETTINGS" ->
                    (if (checkGranted) GrantState.GRANTED else GrantState.DENIED) to
                        "Signature/privileged-level permission · checkSelfPermission: $checkWord — " +
                            "an ordinary install cannot hold it; the real grants are the phone helper or " +
                            "`adb shell pm grant` (see Phone control / pairing)"

                spec.permission == "android.permission.SCHEDULE_EXACT_ALARM" -> {
                    if (sdk >= Build.VERSION_CODES.S) {
                        val can = alarmManager(context)?.canScheduleExactAlarms() == true
                        (if (can) GrantState.GRANTED else GrantState.DENIED) to
                            "Special access, not runtime (checkSelfPermission: $checkWord expected) · " +
                            "AlarmManager.canScheduleExactAlarms: ${if (can) "yes" else "no"}"
                    } else {
                        GrantState.NOT_APPLICABLE to
                            "Exact-alarm special access starts at API 31; this device is API $sdk (legacy exact-alarm rules apply)"
                    }
                }

                spec.permission == "android.permission.REQUEST_INSTALL_PACKAGES" -> {
                    // minSdk 29, so the API 26+ gate always applies; canRequestPackageInstalls is the real state.
                    val can = context.packageManager.canRequestPackageInstalls()
                    (if (can) GrantState.GRANTED else GrantState.DENIED) to
                        "Special access, not runtime (checkSelfPermission: $checkWord expected) · " +
                        "PackageManager.canRequestPackageInstalls: ${if (can) "yes" else "no"}"
                }

                spec.permission == "android.permission.POST_NOTIFICATIONS" && sdk < Build.VERSION_CODES.TIRAMISU ->
                    GrantState.NOT_APPLICABLE to
                        "Runtime notification permission starts at API 33; this device is API $sdk — use per-app notification settings"

                checkGranted -> GrantState.GRANTED to
                    "Declared in manifest · checkSelfPermission: granted"

                else -> GrantState.DENIED to
                    "Declared in manifest · checkSelfPermission: denied"
            }
            PermissionSnapshot(spec, declared, checkGranted, state, detail)
        }
    }

    /**
     * The button target for a row, or null when no real target exists
     * (not-declared rows: Android cannot grant an undeclared permission, so
     * there is honestly nothing to open or request).
     *
     * Dangerous + denied rows use the runtime launcher; granted rows fall
     * back to app-details settings so the grant can be revoked there;
     * special-access rows always open their dedicated settings page.
     */
    fun actionFor(snapshot: PermissionSnapshot): PermissionActionKind? {
        if (!snapshot.declared) return null
        return when (snapshot.spec.actionKind) {
            PermissionActionKind.RUNTIME ->
                if (snapshot.spec.dangerousRuntime && snapshot.state == GrantState.DENIED) {
                    PermissionActionKind.RUNTIME
                } else {
                    PermissionActionKind.APP_DETAILS
                }
            else -> snapshot.spec.actionKind
        }
    }

    fun actionLabel(kind: PermissionActionKind): String = when (kind) {
        PermissionActionKind.RUNTIME -> "Ask Android"
        PermissionActionKind.EXACT_ALARM_SETTINGS -> "Open exact-alarm settings"
        PermissionActionKind.NOTIFICATION_SETTINGS -> "Open notification settings"
        PermissionActionKind.INSTALL_PACKAGES_SETTINGS -> "Open install settings"
        PermissionActionKind.OVERLAY_SETTINGS -> "Open overlay settings"
        PermissionActionKind.BATTERY_OPT_SETTINGS -> "Open battery settings"
        PermissionActionKind.USAGE_ACCESS_SETTINGS -> "Open usage access settings"
        PermissionActionKind.APP_DETAILS -> "Open app settings"
    }

    /** Builds the real system intent for an action, or null for the runtime-dialog action. */
    fun intentFor(context: Context, kind: PermissionActionKind): Intent? = when (kind) {
        PermissionActionKind.RUNTIME -> null
        PermissionActionKind.EXACT_ALARM_SETTINGS -> PermissionIntents.exactAlarmSettings(context)
        PermissionActionKind.NOTIFICATION_SETTINGS -> PermissionIntents.notificationSettings(context)
        PermissionActionKind.INSTALL_PACKAGES_SETTINGS -> PermissionIntents.installPackagesSettings(context)
        PermissionActionKind.OVERLAY_SETTINGS -> PermissionIntents.overlaySettings(context)
        PermissionActionKind.BATTERY_OPT_SETTINGS -> PermissionIntents.batteryOptSettings(context)
        PermissionActionKind.USAGE_ACCESS_SETTINGS -> PermissionIntents.usageAccessSettings(context)
        PermissionActionKind.APP_DETAILS -> PermissionIntents.appDetails(context)
    }
}

/** Real system-settings intents for this package. No intent here fakes a grant. */
object PermissionIntents {

    fun appDetails(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(context))

    fun notificationSettings(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    /** API 31+ exact-alarm page; older devices fall back to app details (the row says N/A there). */
    fun exactAlarmSettings(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri(context))
        } else {
            appDetails(context)
        }

    /** API 26+ "install unknown apps" page for this package (minSdk is 29, so always available). */
    fun installPackagesSettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri(context))

    /** API 23+ "draw over apps" page for this package (minSdk is 29, so always available). */
    fun overlaySettings(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri(context))

    /** Battery-optimisation exemption request for this package (API 23+). */
    fun batteryOptSettings(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context))

    /** Usage-access settings list page (the system page has no per-package extra). */
    fun usageAccessSettings(context: Context): Intent =
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)

    private fun packageUri(context: Context): Uri = Uri.parse("package:${context.packageName}")
}
