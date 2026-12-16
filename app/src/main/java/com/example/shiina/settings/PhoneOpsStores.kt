package com.example.shiina.settings

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import com.example.shiina.core.cap.phone.AppPacePlan
import com.example.shiina.core.cap.phone.OperatingPace
import com.example.shiina.core.device.access.AppAccessPolicy
import com.example.shiina.device.UnlockSwitch
import com.example.shiina.core.device.access.AppAccessState

/**
 * The screen-off / locked readiness facts the PhoneOps page shows (P104
 * `ScreenOffSetup` rows). Every read is a real device call; the row text is
 * produced by pure functions so it is JVM-testable.
 *
 * - [interactive] / [keyguardShowing] / [deviceLocked]: live
 *   `PowerManager.isInteractive` + `KeyguardManager` state.
 * - [secure]: a credential (PIN/pattern/password/biometric) is set, so
 *   screen-off work needs the stored unlock credential.
 * - [wakeForTask] / [recovery] / [unlockConfigured]: the persisted P103
 *   screen-off group switches from [PhoneOpsPrefs].
 */
data class ScreenOffReadiness(
    val interactive: Boolean,
    val keyguardShowing: Boolean,
    val deviceLocked: Boolean,
    val secure: Boolean,
    val wakeForTask: Boolean,
    val recovery: RecoveryMode,
    val unlockConfigured: Boolean,
) {
    /** Screen-off work can proceed without asking the user. */
    val ready: Boolean
        get() = !secure || (wakeForTask && unlockConfigured)
}

object ScreenOffChecker {

    fun read(context: Context): ScreenOffReadiness {
        val app = context.applicationContext
        val power = app.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val keyguard = app.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
        return ScreenOffReadiness(
            interactive = runCatching { power?.isInteractive ?: false }.getOrDefault(false),
            keyguardShowing = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) keyguard?.isKeyguardLocked ?: false
                else keyguard?.inKeyguardRestrictedInputMode() ?: false
            }.getOrDefault(false),
            deviceLocked = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) keyguard?.isDeviceLocked ?: false else false
            }.getOrDefault(false),
            secure = runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) keyguard?.isDeviceSecure ?: false else false
            }.getOrDefault(false),
            wakeForTask = UnlockSwitch.enabled(app),
            recovery = PhoneOpsPrefs.getRecoveryMode(app),
            unlockConfigured = PhoneOpsPrefs.hasUnlockCredential(app),
        )
    }

    /** Opens the system lock-screen security page where the credential is set. */
    fun securitySettingsIntent(): android.content.Intent =
        android.content.Intent(Settings.ACTION_SECURITY_SETTINGS)

    // ---- pure row text (JVM-tested) ---------------------------------------

    /** Pure: "Ready" / "Not set" / "Off" for the auto-unlock row. */
    fun unlockLabel(secure: Boolean, wakeForTask: Boolean, unlockConfigured: Boolean): String = when {
        !secure -> "No lock set"
        wakeForTask && unlockConfigured -> "Ready"
        !unlockConfigured -> "Not set"
        else -> "Wake is off"
    }

    /** Pure: "Ready" / "Set battery" / "Turn on" style value for a readiness row. */
    fun readinessLabel(ready: Boolean, blockedLabel: String): String =
        if (ready) "Ready" else blockedLabel

    /** Pure: short status line for the screen-off group header. */
    fun summaryLine(state: ScreenOffReadiness): String = when {
        state.ready && state.interactive -> "Screen on; off-screen work is ready."
        !state.secure -> "No lock screen is set, so screen-off work needs no credential."
        state.ready -> "Screen off work is ready."
        !state.unlockConfigured -> "Set an unlock credential so locked work can continue."
        !state.wakeForTask -> "Wake-for-task is off: Shiina will not wake the screen."
        else -> "A lock credential is stored and wake is on."
    }
}

/**
 * P104 app-access policy over [PhoneOpsPrefs]: every read is fresh (core
 * re-reads `current()` per operation, never frozen at task start), so
 * toggling a package on the AppAccess page takes effect immediately.
 */
object AppAccessStore {
    fun policy(context: Context): AppAccessPolicy {
        val app = context.applicationContext
        return AppAccessPolicy { state(app) }
    }

    fun state(context: Context): AppAccessState {
        val app = context.applicationContext
        return AppAccessState(
            blocked = PhoneOpsPrefs.getBlockedPackages(app),
            shareAllowed = PhoneOpsPrefs.getShareAllowedPackages(app),
        )
    }

    /** Pure: maps a stored snapshot onto core's state (JVM-tested seam). */
    fun fromStored(blocked: Set<String>, shareAllowed: Set<String>): AppAccessState =
        AppAccessState(
            blocked = blocked.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
            shareAllowed = shareAllowed.map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
        )
}

/**
 * P104 per-app pace over [PhoneOpsPrefs]: the global label maps onto core's
 * [OperatingPace] (Standard→STANDARD, Careful→HUMAN, Slow→HUMAN with the
 * careful limits applied by [OperatingPace.tempo]; FAST is the un-paced
 * default when nothing slower was chosen), and each stored override wins
 * for its package.
 */
object AppPaceStore {

    /** Pure: settings label → core pace. "Slow" chooses the careful plan too. */
    fun toCorePace(label: String?): OperatingPace = when (normalizePaceLabel(label)) {
        "Standard" -> OperatingPace.STANDARD
        "Careful", "Slow" -> OperatingPace.HUMAN
        else -> OperatingPace.FAST
    }

    /** Pure: core pace → settings label. */
    fun toLabel(pace: OperatingPace): String = when (pace) {
        OperatingPace.FAST -> "Fast"
        OperatingPace.STANDARD -> "Standard"
        OperatingPace.HUMAN -> "Careful"
    }

    /** The run plan for the global pace + stored per-app overrides. */
    fun plan(context: Context, globalLabel: String): AppPacePlan {
        val app = context.applicationContext
        val overrides = PhoneOpsPrefs.getPaceOverrides(app)
            .associate { it.pkg to toCorePace(it.pace) }
        return AppPacePlan(global = toCorePace(globalLabel), overrides = overrides)
    }

    private fun normalizePaceLabel(label: String?): String? =
        label?.let { PhoneOpsPrefs.normalizePaceLabel(it) }
}

/** One installed app for the access/pace pickers (label + package). */
data class InstalledApp(val pkg: String, val label: String)

/** Thin Android wrapper: user-installed apps with display labels, sorted. */
object InstalledApps {
    fun list(context: Context): List<InstalledApp> = runCatching {
        val pm = context.applicationContext.packageManager
        @Suppress("DEPRECATION")
        pm.getInstalledApplications(PackageManager.GET_META_DATA)
            .filter { (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { info ->
                InstalledApp(
                    pkg = info.packageName,
                    label = info.loadLabel(pm).toString().ifBlank { info.packageName },
                )
            }
            .sortedBy { it.label.lowercase() }
    }.getOrDefault(emptyList())
}
