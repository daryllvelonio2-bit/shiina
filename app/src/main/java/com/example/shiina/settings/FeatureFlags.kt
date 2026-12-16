package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.agent.SpeedFlags

/**
 * P10/P16 app-side: persisted speed flags, stored as [SpeedFlags.describe]
 * text in the same SharedPreferences file as [SettingsPrefs]
 * (`shiina_settings_prefs`). Logic copied from Mika `FeatureFlags`
 * (speedFlags/setSpeed + SPEED_UPGRADES v2–v6, package swap only): each
 * default upgrade applies once; after that a manual `setSpeed` stands.
 */
object FeatureFlags {

    private const val PREFS = "shiina_settings_prefs"
    private const val SPEED_FLAGS = "speed_flags"

    /** 还没做过的默认值升级(见 [SPEED_UPGRADES])各做一次;升级之后用户手动关掉就保持关闭。 */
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
        val edit = prefs(context).edit().putString(SPEED_FLAGS, flags.describe())
        SPEED_UPGRADES.forEach { (key, _) -> edit.putBoolean(key, true) }
        edit.commit()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 提速开关默认值的升级,按先后各做一次(键记下做过没有):v2 打开分级读屏、连续操作、按需看图;
     * v3 打开经验回放;v4 打开大小模型分工;v5 打开界面元素压成表;
     * v6 这六项转正(直接打开页面不动,仍在实验)。之后只有评测经 setSpeed 临时关掉它们做对比。
     */
    private val SPEED_UPGRADES: List<Pair<String, (SpeedFlags) -> SpeedFlags>> = listOf(
        "speed_defaults_applied_v2" to { f -> f.copy(inlineScreen = true, batchSteps = true, adaptiveVision = true) },
        "speed_defaults_applied_v3" to { f -> f.copy(replay = true) },
        "speed_defaults_applied_v4" to { f -> f.copy(lightSteps = true) },
        "speed_defaults_applied_v5" to { f -> f.copy(tablesAtBirth = true) },
        "speed_defaults_applied_v6" to { f ->
            f.copy(inlineScreen = true, batchSteps = true, adaptiveVision = true, replay = true, lightSteps = true, tablesAtBirth = true)
        },
    )
}
