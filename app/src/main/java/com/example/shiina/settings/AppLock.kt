package com.example.shiina.settings

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

/**
 * IMP-197 app lock prefs: on/off + which areas, persisted in the existing
 * settings prefs file under its own keys (no new store format). Lock uses
 * the system device credential (fingerprint/PIN/pattern via Keyguard
 * confirm intent) — no biometric library dependency is added; devices
 * without a secure lock screen report unavailable honestly.
 */
class AppLockPrefs(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(v) { prefs.edit().putBoolean(KEY_ENABLED, v).apply() }

    /** Comma-separated area keys from [Area]. */
    var areas: Set<String>
        get() = prefs.getStringSet(KEY_AREAS, Area.DEFAULTS)?.toSet() ?: Area.DEFAULTS
        set(v) { prefs.edit().putStringSet(KEY_AREAS, HashSet(v)).apply() }

    companion object {
        const val FILE = "shiina_app_lock"
        private const val KEY_ENABLED = "app_lock_enabled"
        private const val KEY_AREAS = "app_lock_areas"
    }
}

object Area {
    const val MEMORY = "memory"
    const val PROVIDERS = "providers"
    const val PHONE_OPS = "phone_ops"
    const val BACKUP = "backup"

    val DEFAULTS: Set<String> = setOf(MEMORY, PROVIDERS, PHONE_OPS, BACKUP)
    val LABELS: Map<String, String> = mapOf(
        MEMORY to "Memory",
        PROVIDERS to "Providers / API keys",
        PHONE_OPS to "Phone operations",
        BACKUP to "Backup export",
    )

    fun label(key: String): String = LABELS[key] ?: key

    /** Whether [routeKey] (Route name or Feature key) is a protected area. */
    fun isProtected(routeKey: String, areas: Set<String>): Boolean = when (routeKey) {
        MEMORY, "Memory" -> MEMORY in areas
        PROVIDERS, "ModelsParity", "Providers", "Models", "AddProvider" -> PROVIDERS in areas
        PHONE_OPS, "PhoneControl", "PhoneOps", "AppAccess" -> PHONE_OPS in areas
        BACKUP, "Backup & data", "Portable backup" -> BACKUP in areas
        else -> false
    }
}

object AppLockGate {

    /** True when the device has a secure lock screen the confirm intent can use. */
    fun deviceSecure(context: Context): Boolean = runCatching {
        val km = context.getSystemService(KeyguardManager::class.java)
        km?.isDeviceSecure == true
    }.getOrDefault(false)

    /** Intent to confirm the device credential, or null when unavailable/no secure lock. */
    fun confirmIntent(context: Context, title: String, subtitle: String): Intent? {
        if (!deviceSecure(context)) return null
        val km = context.getSystemService(KeyguardManager::class.java) ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val desc = if (subtitle.isBlank()) null else subtitle
                @Suppress("DEPRECATION")
                km.createConfirmDeviceCredentialIntent(title, desc)
            } else null
        }.getOrNull()
    }

    fun secureLockSettingsIntent(): Intent =
        Intent(Settings.ACTION_SECURITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Compose gate: when [enabled] and the area is protected and not yet
 * unlocked this session, launches the system credential prompt. [content]
 * renders only after unlock (or immediately when lock is off/unavailable —
 * availability is reported via [onUnavailable] so the host can say why).
 * Unlocked state is remembered per area key for the composition lifetime.
 */
@Composable
fun AppLockGateHost(
    areaKey: String,
    onUnavailable: (String) -> Unit = {},
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember(context) { AppLockPrefs(context) }
    var unlocked by remember(areaKey) { mutableStateOf(false) }
    val enabled = prefs.enabled
    val protectedArea = Area.isProtected(areaKey, prefs.areas)
    val needsLock = enabled && protectedArea && !unlocked

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            unlocked = true
        }
    }

    if (needsLock) {
        val intent = AppLockGate.confirmIntent(context, "Unlock Shiina", "Confirm your device credential to view ${Area.label(areaKey)}.")
        if (intent == null) {
            // Honest fallback: no secure lock screen — do not fake a prompt.
            androidx.compose.runtime.LaunchedEffect(areaKey) { onUnavailable("No secure lock screen is set — set a PIN, pattern, or fingerprint in system Security settings to enable App Lock.") }
            content()
        } else {
            androidx.compose.runtime.LaunchedEffect(areaKey) { launcher.launch(intent) }
            // Locked placeholder (no sensitive data composed yet).
            androidx.compose.material3.Text(
                "Locked — confirm your device credential to continue.",
                style = com.example.shiina.ui.theme.ShiinaType.Body,
                color = com.example.shiina.ui.theme.LocalShiinaColors.current.ink2,
            )
        }
    } else {
        content()
    }
}
