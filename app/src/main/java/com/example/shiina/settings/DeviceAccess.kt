package com.example.shiina.settings

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/**
 * The device accesses Shiina's Settings pages show a row for.
 *
 * Each one maps to one row in the Permissions / Phone-control screens: a label,
 * a boolean state, and the system page the user must visit to change it.
 */
enum class PhoneAccess(val label: String) {
    Notifications("Notifications"),
    AccessibilityService("Accessibility service"),
    Overlay("Display over other apps"),
    UnrestrictedBattery("Unrestricted battery"),
    NotificationAccess("Notification access"),
    DefaultAssistant("Default assistant"),
}

/**
 * One renderable Settings row.
 *
 * [granted] is the real device state. [supported] is false when this phone cannot
 * offer the access at all (e.g. no ROLE_ASSISTANT on the device) so the UI can say
 * "Not supported" instead of "Off". [settingsIntent] opens the system page that
 * grants it; null means there is no such page. [requestPermission] is the runtime
 * permission to ask for in-app (only needed for POST_NOTIFICATIONS on API 33+);
 * when it is null or already denied-for-good, fall back to [settingsIntent].
 */
data class AccessRow(
    val access: PhoneAccess,
    val label: String,
    val granted: Boolean,
    val supported: Boolean,
    val settingsIntent: Intent?,
    val requestPermission: String? = null,
)

/**
 * Pure parsing of the colon-separated component lists Android keeps in Settings.Secure.
 *
 * Android stores "enabled_accessibility_services" and "enabled_notification_listeners"
 * as colon-separated lists of `package/class` entries (a class may be abbreviated with a
 * leading dot, and an entry with no slash is treated as the package itself). Everything
 * here is plain JVM string work with no android.* types, so it is unit-testable.
 */
object ComponentList {

    /** Splits a colon-separated list, dropping blank pieces. Returns empty for null/blank input. */
    fun entries(raw: String?): List<String> =
        raw.orEmpty().split(':').map { it.trim() }.filter { it.isNotEmpty() }

    /** Package half of a `package/class` entry; the whole string when there is no slash. */
    fun packageOf(component: String): String {
        val trimmed = component.trim()
        val slash = trimmed.indexOf('/')
        return (if (slash < 0) trimmed else trimmed.substring(0, slash)).trim()
    }

    /** True when [packageName] appears in [raw] (either app's services are listed). */
    fun isPackageListed(raw: String?, packageName: String): Boolean {
        if (packageName.isBlank()) return false
        return entries(raw).any { packageOf(it).equals(packageName, ignoreCase = true) }
    }

    /** True when the exact component `package/class` appears in [raw], expanding ".Class" to `package.Class`. */
    fun isComponentListed(raw: String?, component: String): Boolean {
        if (component.isBlank()) return false
        val wanted = fullName(component)
        return entries(raw).any { fullName(it).equals(wanted, ignoreCase = true) }
    }

    /** Normalises `pkg/.Svc` and `pkg/pkg.Svc` to the same `pkg/pkg.Svc` form. */
    private fun fullName(component: String): String {
        val trimmed = component.trim()
        val slash = trimmed.indexOf('/')
        if (slash < 0) return trimmed
        val pkg = trimmed.substring(0, slash).trim()
        val cls = trimmed.substring(slash + 1).trim()
        return if (cls.startsWith(".")) "$pkg/$pkg$cls" else "$pkg/$cls"
    }
}

/**
 * Thin Android wrappers around [PhoneAccess].
 *
 * Every function here reads (or builds an intent for) the real system state; the only
 * decision logic lives in [ComponentList], which is JVM-tested.
 */
object DeviceAccess {

    // --- notification permission (POST_NOTIFICATIONS, API 33+; always granted below) ---

    fun notificationsGranted(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    /** Runtime permission to request in-app, or null when the OS has no requestable one. */
    fun notificationsRequestPermission(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Manifest.permission.POST_NOTIFICATIONS else null

    /** Fallback page: this app's notification settings. */
    fun notificationsSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

    // --- accessibility service (read-only: the service itself is a later phase) ---

    fun accessibilityEnabled(context: Context): Boolean =
        ComponentList.isPackageListed(
            Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            ),
            context.packageName,
        )

    fun accessibilitySettingsIntent(): Intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)

    // --- overlay (draw over other apps) ---

    fun overlayGranted(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun overlaySettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, packageUri(context))

    // --- battery optimisation exemption ---

    fun ignoringBatteryOptimizations(context: Context): Boolean {
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return power.isIgnoringBatteryOptimizations(context.packageName)
    }

    /** The "unrestricted battery" system dialog for this app. */
    fun batteryOptimizationSettingsIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(context))

    /** The plain battery-optimisation list, for devices that refuse the per-app dialog. */
    fun batteryOptimizationListIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)

    // --- notification-listener access ---

    fun notificationAccessEnabled(context: Context): Boolean {
        val raw = Settings.Secure.getString(
            context.contentResolver,
            // Settings.Secure.ENABLED_NOTIFICATION_LISTENERS is @hide; the key is stable.
            "enabled_notification_listeners",
        )
        if (ComponentList.isPackageListed(raw, context.packageName)) return true
        return runCatching {
            NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)
        }.getOrDefault(false)
    }

    fun notificationAccessSettingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

    // --- default assistant role (ROLE_ASSISTANT, API 29+) ---

    private fun roleManager(context: Context): RoleManager? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.getSystemService(Context.ROLE_SERVICE) as? RoleManager
        } else {
            null
        }

    fun defaultAssistantAvailable(context: Context): Boolean =
        roleManager(context)?.isRoleAvailable(RoleManager.ROLE_ASSISTANT) ?: false

    fun defaultAssistantHeld(context: Context): Boolean =
        roleManager(context)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) ?: false

    /**
     * The role request the user must confirm. Launch it with startActivity (the result
     * callback is optional: re-read [defaultAssistantHeld] in onResume instead), and on
     * devices without the role fall back to the "Default apps" settings page.
     */
    fun defaultAssistantSettingsIntent(context: Context): Intent {
        val roles = roleManager(context)
        if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
            return roles.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
        }
        return Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
    }

    // --- the renderable API ---

    fun supported(context: Context, access: PhoneAccess): Boolean = when (access) {
        PhoneAccess.DefaultAssistant -> defaultAssistantAvailable(context)
        else -> true
    }

    fun granted(context: Context, access: PhoneAccess): Boolean = when (access) {
        PhoneAccess.Notifications -> notificationsGranted(context)
        PhoneAccess.AccessibilityService -> accessibilityEnabled(context)
        PhoneAccess.Overlay -> overlayGranted(context)
        PhoneAccess.UnrestrictedBattery -> ignoringBatteryOptimizations(context)
        PhoneAccess.NotificationAccess -> notificationAccessEnabled(context)
        PhoneAccess.DefaultAssistant -> defaultAssistantHeld(context)
    }

    fun settingsIntent(context: Context, access: PhoneAccess): Intent? = when (access) {
        PhoneAccess.Notifications -> notificationsSettingsIntent(context)
        PhoneAccess.AccessibilityService -> accessibilitySettingsIntent()
        PhoneAccess.Overlay -> overlaySettingsIntent(context)
        PhoneAccess.UnrestrictedBattery -> batteryOptimizationSettingsIntent(context)
        PhoneAccess.NotificationAccess -> notificationAccessSettingsIntent()
        PhoneAccess.DefaultAssistant -> defaultAssistantSettingsIntent(context)
    }

    /**
     * Every row, in screen order, read from the real device state.
     * SettingsScreens renders: label, granted (On/Off), settingsIntent as the tap action,
     * and supported=false as "Not supported".
     */
    fun rows(context: Context): List<AccessRow> = PhoneAccess.entries.map { access ->
        AccessRow(
            access = access,
            label = access.label,
            granted = granted(context, access),
            supported = supported(context, access),
            settingsIntent = settingsIntent(context, access),
            requestPermission = if (access == PhoneAccess.Notifications) notificationsRequestPermission() else null,
        )
    }

    private fun packageUri(context: Context): Uri = Uri.parse("package:${context.packageName}")
}
