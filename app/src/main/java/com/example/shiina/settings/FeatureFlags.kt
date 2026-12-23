package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.agent.SpeedFlags

/**
 * P10/P16 app-side: persisted speed flags, stored as [SpeedFlags.describe]
 * text in the same SharedPreferences file as [SettingsPrefs]
 * (`shiina_settings_prefs`). Logic Shiina `FeatureFlags`
 * (speedFlags/setSpeed + SPEED_UPGRADES v2–v6, package swap only): each
 * default upgrade applies once; after that a manual `setSpeed` stands.
 */
object FeatureFlags {

    private const val PREFS = "shiina_settings_prefs"
    private const val SPEED_FLAGS = "speed_flags"

    /** Each not-yet-applied default upgrade (see [SPEED_UPGRADES]) runs once; after the upgrade, a manual user off stays off. */
    fun speedFlags(context: Context): SpeedFlags {
        val prefs = prefs(context)
        val flags = prefs.getString(SPEED_FLAGS, null)
            ?.let { runCatching { SpeedFlags.parse(it) }.getOrNull() } ?: SpeedFlags.OFF
        val pending = SPEED_UPGRADES.filter { (key, _) -> !prefs.getBoolean(key, false) }
        if (pending.isEmpty()) return flags
        val upgraded = pending.fold(flags) { f, (_, upgrade) -> upgrade(f) }
        setSpeed(context, upgraded)
        return upgraded
    }

    fun setSpeed(context: Context, flags: SpeedFlags) {
        // IMP-030: apply() not commit() — this is the one-time default
        // upgrade write on the per-task speedFlags() path; if the process
        // dies before the flush, the pending upgrade simply re-runs
        // (idempotent fold in speedFlags()), never a lost manual choice.
        val edit = prefs(context).edit().putString(SPEED_FLAGS, flags.describe())
        SPEED_UPGRADES.forEach { (key, _) -> edit.putBoolean(key, true) }
        edit.apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * Speed-toggle default upgrades, each applied once in order (the applied flag is recorded).
     * One entry only: v6 sets every graduated switch (tiered screen reading, continuous operation,
     * on-demand image viewing, experience replay, the large/small model split, UI elements as a table),
     * so the older v2-v5 steps that set subsets of the same switches are gone. Afterwards only evals
     * turn them off temporarily via setSpeed for comparison.
     */
    private val SPEED_UPGRADES: List<Pair<String, (SpeedFlags) -> SpeedFlags>> = listOf(
        "speed_defaults_applied_v6" to { f ->
            f.copy(inlineScreen = true, batchSteps = true, adaptiveVision = true, replay = true, lightSteps = true, tablesAtBirth = true)
        },
    )
}
