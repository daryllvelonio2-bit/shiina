package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.ModelRole
import org.json.JSONArray
import org.json.JSONObject

/**
 * IMP-162 — Model Profiles / Presets: a named snapshot of the role picks
 * (main/vision/light model ids + per-role reasoning efforts + persona)
 * that can be applied in one tap. Built-ins ship empty picks (apply =
 * clear to defaults); user profiles capture the current picks.
 */
data class ModelProfile(
    val name: String,
    val mainModel: String? = null,
    val visionModel: String? = null,
    val lightModel: String? = null,
    val efforts: Map<ModelRole, String?> = emptyMap(),
    /** IMP-162 persona name bundled with the preset; null = leave persona. */
    val personaName: String? = null,
)

object ModelProfiles {
    private const val PREFS = "shiina_model_profiles"
    private const val KEY = "profiles"

    val BUILTINS = listOf(
        ModelProfile(name = "Coding"),
        ModelProfile(name = "Fast"),
        ModelProfile(name = "Deep"),
        ModelProfile(name = "Privacy"),
    )

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<ModelProfile> {
        val raw = prefs(context).getString(KEY, null) ?: return BUILTINS
        return runCatching {
            val arr = JSONArray(raw)
            BUILTINS + buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val efforts = mutableMapOf<ModelRole, String?>()
                    val eo = o.optJSONObject("efforts")
                    if (eo != null) {
                        eo.keys().forEach { k ->
                            runCatching { ModelRole.valueOf(k) }.getOrNull()
                                ?.let { efforts[it] = eo.optString(k).takeIf { v -> v.isNotBlank() } }
                        }
                    }
                    add(
                        ModelProfile(
                            name = o.optString("name"),
                            mainModel = o.optString("mainModel").takeIf { it.isNotBlank() },
                            visionModel = o.optString("visionModel").takeIf { it.isNotBlank() },
                            lightModel = o.optString("lightModel").takeIf { it.isNotBlank() },
                            efforts = efforts,
                            personaName = o.optString("personaName").takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
        }.getOrDefault(BUILTINS)
    }

    fun saveCustom(context: Context, profile: ModelProfile): Boolean {
        if (profile.name.isBlank()) return false
        val custom = load(context).filter { it.name !in BUILTINS.map { b -> b.name } }
            .filterNot { it.name.equals(profile.name, ignoreCase = true) } + profile
        val arr = JSONArray()
        custom.forEach { p ->
            val eo = JSONObject()
            p.efforts.forEach { (role, v) -> v?.let { eo.put(role.name, it) } }
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("mainModel", p.mainModel ?: "")
                    .put("visionModel", p.visionModel ?: "")
                    .put("lightModel", p.lightModel ?: "")
                    .put("personaName", p.personaName ?: "")
                    .put("efforts", eo),
            )
        }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
        return true
    }

    /** Capture the current picks/efforts/persona as a new custom profile. */
    fun captureCurrent(context: Context, name: String): Boolean {
        val snapshot = SettingsPrefs.load(context)
        return saveCustom(
            context,
            ModelProfile(
                name = name,
                mainModel = ProviderStore.loadMainModel(context),
                visionModel = snapshot.visionChoice.takeIf { it.isNotBlank() && it != "Use main model" },
                lightModel = snapshot.lightModel,
                efforts = com.example.shiina.chat.ThinkingChoice.effortsByRole(context),
                personaName = snapshot.personaName.takeIf { it.isNotBlank() },
            ),
        )
    }

    /**
     * Apply [profile] atomically: main (ProviderStore), vision+light+
     * persona (one SettingsPrefs save) and per-role efforts land together
     * before this returns, so a 1-tap switch in the model sheet never
     * leaves a half-applied preset. Blank picks clear; a null persona
     * leaves the persona untouched.
     *
     * IMP-030: vision+light+persona land in one SettingsPrefs save (one
     * seal + one editor) instead of separate full-document re-seals; the
     * main model (ProviderStore file) and efforts (ThinkingChoice file)
     * are separate prefs files and stay as their own single-key writes.
     */
    fun apply(context: Context, profile: ModelProfile) {
        profile.mainModel?.takeIf { it.isNotBlank() }?.let { ProviderStore.saveMainModel(context, it) }
        val edits = mutableListOf<(SettingsSnapshot) -> SettingsSnapshot>()
        profile.visionModel?.let { v -> edits += { it.copy(visionChoice = v) } }
        edits += { it.copy(lightModel = profile.lightModel?.takeIf { v -> v.isNotBlank() }) }
        profile.personaName?.takeIf { it.isNotBlank() }?.let { persona ->
            edits += { it.copy(personaName = persona) }
        }
        SettingsPrefs.updateMany(context, edits)
        profile.efforts.forEach { (role, effort) ->
            com.example.shiina.chat.ThinkingChoice.setEffortFor(context, role, effort)
        }
    }
}
