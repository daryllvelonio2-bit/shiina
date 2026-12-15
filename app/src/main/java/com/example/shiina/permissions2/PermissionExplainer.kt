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
 * Honesty contract (Mika todo P237: "honest in-app explanations"):
 * - Declared-or-not comes from a live dump of this app's own manifest via
 *   `PackageManager.getPackageInfo(pkg, GET_PERMISSIONS).requestedPermissions`
 *   ([declaredPermissions]) — the real `<uses-permission>` set compiled into
 *   the installed APK, never a hardcoded copy of the manifest.
 * - Granted-or-not comes from live `Context.checkSelfPermission` per row,
 *   with two special-access rows (exact alarm, install packages) whose real
 *   grant state is an app-op, surfaced next to the raw check result.
 * - A permission absent from the manifest is reported
 *   [GrantState.NOT_DECLARED] ("Not declared in manifest") and gets no
 *   action — Android cannot grant what was never declared, so the row must
 *   not pretend otherwise.
 * - Rationale text is the static [RATIONALE] map below (authored here, per
 *   permission); it describes what feature needs the permission and what
 *   stays off without it. No "protected"/safe claims are made anywhere.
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
    )

    /**
     * Every permission in the P237 todo list, in display order: SMS, call log,
     * contacts, calendar, media (images/video/audio), health (the full
     * Health Connect set Mika declares), camera, audio, location, exact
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
                !declared -> GrantState.NOT_DECLARED to
                    "Not declared in manifest (GET_PERMISSIONS dump) · checkSelfPermission: $checkWord"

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
        PermissionActionKind.APP_DETAILS -> "Open app settings"
    }

    /** Builds the real system intent for an action, or null for the runtime-dialog action. */
    fun intentFor(context: Context, kind: PermissionActionKind): Intent? = when (kind) {
        PermissionActionKind.RUNTIME -> null
        PermissionActionKind.EXACT_ALARM_SETTINGS -> PermissionIntents.exactAlarmSettings(context)
        PermissionActionKind.NOTIFICATION_SETTINGS -> PermissionIntents.notificationSettings(context)
        PermissionActionKind.INSTALL_PACKAGES_SETTINGS -> PermissionIntents.installPackagesSettings(context)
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

    private fun packageUri(context: Context): Uri = Uri.parse("package:${context.packageName}")
}
