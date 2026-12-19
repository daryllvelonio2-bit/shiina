package com.example.shiina.settings

import android.content.Context
import android.content.SharedPreferences
import com.example.shiina.core.secure.SecretEnvelope
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Persisted phone-control preferences behind the PhoneOps page (P103/P104).
 *
 * One small SharedPreferences document (`shiina_phone_ops_prefs`) holds:
 * - the screen-off group switches (wake-for-task, auto-unlock credential
 *   kind + sealed credential, recovery mode),
 * - the app-access block/allow lists (consumed by [AppAccessStore.policy]
 *   feeding core's `ScreenPort.appAccess`),
 * - per-app operating-pace overrides (consumed by [AppPaceStore.plan]).
 *
 * The unlock credential is sealed with the same AndroidKeyStore cipher as
 * provider keys ([KeystoreKeyCipher] / [SecretEnvelope]) and stored only as
 * `unlockCredentialSealed`; a value that does not open reads back as none.
 * Everything here writes with apply() and reads defensively: a malformed
 * document yields defaults, never a throw.
 */

/** How Shiina recovers when a screen-off/locked task cannot proceed. */
enum class RecoveryMode { PAUSE_ASK, SKIP_BLOCKED, ABORT_RUN }

/** Per-app pace override keyed by package name (P104); absent = follow global. */
data class AppPaceOverride(val pkg: String, val pace: String)

object PhoneOpsPrefs {
    const val PREFS_NAME = "shiina_phone_ops_prefs"

    private const val KEY_WAKE_FOR_TASK = "wake_for_task"
    private const val KEY_UNLOCK_KIND = "unlock_credential_kind"
    private const val KEY_UNLOCK_SEALED = "unlock_credential_sealed"
    private const val KEY_RECOVERY = "recovery_mode"
    private const val KEY_BLOCKED = "blocked_packages"
    private const val KEY_SHARE_ALLOWED = "share_allowed_packages"
    private const val KEY_PACE_OVERRIDES = "pace_overrides_json"

    /** Pace labels shared with [SettingsPrefs] ("Standard"/"Careful"/"Slow"). */
    val PACE_LABELS: List<String> = listOf("Standard", "Careful", "Slow")

    fun prefs(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    // ---- screen-off group -------------------------------------------------

    /** Whether a task may wake the screen (P103 screen-off group). */
    fun getWakeForTask(context: Context): Boolean = prefs(context).getBoolean(KEY_WAKE_FOR_TASK, false)

    fun setWakeForTask(context: Context, value: Boolean) {
        prefs(context).edit().putBoolean(KEY_WAKE_FOR_TASK, value).apply()
    }

    /** Stored unlock-credential kind ("pin"/"password"), or null when none is set. */
    fun getUnlockKind(context: Context): String? =
        prefs(context).getString(KEY_UNLOCK_KIND, null)?.takeIf { it.isNotBlank() }

    /** True when a sealed unlock credential is stored (never returns the secret itself). */
    fun hasUnlockCredential(context: Context): Boolean =
        !prefs(context).getString(KEY_UNLOCK_SEALED, null).isNullOrBlank()

    /**
     * Stores the user's lock credential sealed. A blank value clears it.
     * Sealing happens before prefs are touched; a keystore failure leaves
     * the previous value in place.
     */
    fun setUnlockCredential(context: Context, kind: String, value: String) {
        val p = prefs(context)
        if (value.isBlank()) {
            p.edit().remove(KEY_UNLOCK_KIND).remove(KEY_UNLOCK_SEALED).apply()
            return
        }
        val sealed = runCatching { SecretEnvelope.sealText(cipher(), value) }.getOrNull()
            ?: return
        p.edit()
            .putString(KEY_UNLOCK_KIND, kind.trim().lowercase(Locale.ROOT))
            .putString(KEY_UNLOCK_SEALED, sealed)
            .apply()
    }

    fun clearUnlockCredential(context: Context) {
        prefs(context).edit().remove(KEY_UNLOCK_KIND).remove(KEY_UNLOCK_SEALED).apply()
    }

    /** Opens the sealed credential for the unlock flow; null when none/unopenable. */
    fun unlockCredentialValue(context: Context): String? {
        val sealed = prefs(context).getString(KEY_UNLOCK_SEALED, null)?.takeIf { it.isNotBlank() }
            ?: return null
        return runCatching { SecretEnvelope.openText(cipher(), sealed) }.getOrNull()
    }

    fun getRecoveryMode(context: Context): RecoveryMode =
        RecoveryMode.entries.firstOrNull {
            it.name.equals(prefs(context).getString(KEY_RECOVERY, null), ignoreCase = true)
        } ?: RecoveryMode.PAUSE_ASK

    fun setRecoveryMode(context: Context, mode: RecoveryMode) {
        prefs(context).edit().putString(KEY_RECOVERY, mode.name).apply()
    }

    // ---- launch destination ------------------------------------------------

    private const val KEY_LAUNCH_DESTINATION = "launch_destination"

    /** Where Shiina opens apps: "agent" (virtual screen) or "main" (user's screen); null = not chosen yet, ask on first open. */
    fun getLaunchDestination(context: Context): String? =
        prefs(context).getString(KEY_LAUNCH_DESTINATION, null)?.takeIf { it == "agent" || it == "main" }

    /** Stores the remembered destination; null clears it so the next open asks again. */
    fun setLaunchDestination(context: Context, destination: String?) {
        val p = prefs(context).edit()
        if (destination == "agent" || destination == "main") p.putString(KEY_LAUNCH_DESTINATION, destination) else p.remove(KEY_LAUNCH_DESTINATION)
        p.apply()
    }

    // ---- app access (P104 block/allow) ------------------------------------

    fun getBlockedPackages(context: Context): Set<String> =
        stringSetOrEmpty(prefs(context).getStringSet(KEY_BLOCKED, null))

    fun setBlockedPackages(context: Context, blocked: Set<String>) {
        prefs(context).edit().putStringSet(KEY_BLOCKED, blocked.filter { it.isNotBlank() }.toSet()).apply()
    }

    /** Packages allowed to receive shares even while blocked (core `canShare`). */
    fun getShareAllowedPackages(context: Context): Set<String> =
        stringSetOrEmpty(prefs(context).getStringSet(KEY_SHARE_ALLOWED, null))

    fun setShareAllowedPackages(context: Context, allowed: Set<String>) {
        prefs(context).edit().putStringSet(KEY_SHARE_ALLOWED, allowed.filter { it.isNotBlank() }.toSet()).apply()
    }

    fun setAppBlocked(context: Context, pkg: String, blocked: Boolean) {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return
        val next = getBlockedPackages(context).toMutableSet()
        if (blocked) next += trimmed else next -= trimmed
        setBlockedPackages(context, next)
    }

    // ---- per-app pace overrides (P104) ------------------------------------

    fun getPaceOverrides(context: Context): List<AppPaceOverride> =
        parsePaceOverrides(prefs(context).getString(KEY_PACE_OVERRIDES, null))

    /** Sets (or with a blank/unknown pace, clears) one app's override. */
    fun setAppPace(context: Context, pkg: String, pace: String?) {
        val trimmed = pkg.trim()
        if (trimmed.isEmpty()) return
        val normalized = pace?.let { normalizePaceLabel(it) }
        val next = getPaceOverrides(context).filterNot { it.pkg == trimmed }
        val saved = if (normalized == null) next else next + AppPaceOverride(trimmed, normalized)
        prefs(context).edit().putString(KEY_PACE_OVERRIDES, paceOverridesJson(saved)).apply()
    }

    private fun stringSetOrEmpty(raw: Set<String>?): Set<String> =
        raw.orEmpty().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** Pure: normalizes a pace label case-insensitively; null when not a known label. */
    fun normalizePaceLabel(value: String): String? =
        PACE_LABELS.firstOrNull { it.equals(value.trim(), ignoreCase = true) }

    /** Pure: serializes pace overrides (sorted by package for stable storage). */
    fun paceOverridesJson(overrides: List<AppPaceOverride>): String {
        val arr = JSONArray()
        overrides.sortedBy { it.pkg }.forEach { o ->
            arr.put(JSONObject().apply { put("pkg", o.pkg); put("pace", o.pace) })
        }
        return arr.toString()
    }

    /** Pure: parses pace overrides defensively; unknown paces and blanks drop out. */
    fun parsePaceOverrides(raw: String?): List<AppPaceOverride> = runCatching {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val pkg = o.optString("pkg").trim()
            val pace = normalizePaceLabel(o.optString("pace")) ?: return@mapNotNull null
            if (pkg.isEmpty()) null else AppPaceOverride(pkg, pace)
        }.distinctBy { it.pkg }
    }.getOrDefault(emptyList())
}
