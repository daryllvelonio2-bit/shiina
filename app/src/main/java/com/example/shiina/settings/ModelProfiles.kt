package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.ModelRole
import org.json.JSONArray
import org.json.JSONObject

/**
 * IMP-162 — Model Profiles / Presets: a named snapshot of the role picks
 * (main, vision, light and decision model ids, plus per-role reasoning
 * efforts and the persona) that can be applied in one tap from Settings
 * and from the chat Next-turn sheet.
 *
 * Built-ins (Coding, Fast, Deep, Privacy) are seeded from the models the
 * user already saved — never invented ids. Fast and Privacy prefer a
 * different saved model for the light role when one exists; Deep raises
 * the main role effort; Privacy also clears the decision pick so
 * confirmation asks stay manual. Applying a profile never rewrites a
 * provider, key, endpoint or group binding: it writes only the role
 * picks, the per-role efforts and (when set) the persona, in one pass.
 *
 * Apply semantics: the bundled picks replace the current ones, and the
 * per-role efforts are replaced in full ([effortWrites]): a role the
 * preset leaves unspecified is cleared (so e.g. Deep's xhigh does not
 * leak into a later Coding switch), a role named with a null effort is
 * cleared, and a role named with a level gets that level. Blank
 * main/vision picks keep those roles untouched; a null/blank light or
 * decision pick clears that role; a null persona leaves the persona
 * untouched. A profile with no model picks at all leaves every role
 * alone (only efforts/persona move). Group bindings are cleared for
 * roles whose model pick changes, so a preset never fights a bound
 * group (same rule as RoleChoices).
 */
data class ModelProfile(
    val name: String,
    val mainModel: String? = null,
    val visionModel: String? = null,
    val lightModel: String? = null,
    /** Provider-backed decision pick (SettingsPrefs.decisionModel). */
    val decisionModel: String? = null,
    val efforts: Map<ModelRole, String?> = emptyMap(),
    /** IMP-162 persona name bundled with the preset; null = leave persona. */
    val personaName: String? = null,
    /** True for the shipped Coding/Fast/Deep/Privacy presets. */
    val builtin: Boolean = false,
    /** Short purpose line shown under the preset name. */
    val description: String? = null,
)

/** One offerable saved model: the id and the provider that lists it. */
internal data class SavedModel(val model: String, val providerName: String)

object ModelProfiles {
    private const val PREFS = "shiina_model_profiles"
    private const val KEY = "profiles_v2"
    private const val KEY_ACTIVE_PREFIX = "active:"
    val ACTIVE_NONE = ""

    /** Persisted effort levels the seeded built-ins may raise to (subset of ThinkingChoice.EFFORT_LEVELS). */
    private val EFFORTS_OK = setOf("minimal", "low", "medium", "high", "xhigh", "max")

    /** Saved (provider, model) pairs in [stored] order, de-duplicated by model id. */
    internal fun savedModels(stored: List<StoredProvider>): List<SavedModel> {
        val out = mutableListOf<SavedModel>()
        val seen = mutableSetOf<String>()
        for (p in stored) {
            for (m in p.models) {
                val id = m.trim()
                if (id.isBlank() || !seen.add(id)) continue
                out += SavedModel(id, p.name)
            }
        }
        return out
    }

    /**
     * Another saved model for a light-tier role: the first saved model that
     * is not [main], or null when the user has only one (or none) — callers
     * keep the pick null then, so no id is invented.
     */
    internal fun alternateModel(saved: List<SavedModel>, main: String?): String? =
        saved.firstOrNull { it.model != main }?.model

    /**
     * The shipped presets seeded from ordered saved models. [main] is the
     * current main pick when still saved, else the first saved model.
     * Efforts are principal-tier only (seeded built-ins never carry a
     * persona; user captures record every role).
     */
    internal fun builtins(main: String?, saved: List<SavedModel>): List<ModelProfile> {
        val resolvedMain = main?.takeIf { m -> saved.any { it.model == m } }
            ?: saved.firstOrNull()?.model
        val light = alternateModel(saved, resolvedMain)
        return listOf(
            ModelProfile(
                name = "Coding",
                mainModel = resolvedMain,
                lightModel = resolvedMain,
                visionModel = "Use main model",
                decisionModel = null,
                efforts = mapOf(ModelRole.Main to "high"),
                builtin = true,
                description = "Main model with high effort for coding work",
            ),
            ModelProfile(
                name = "Fast",
                mainModel = resolvedMain,
                lightModel = light ?: resolvedMain,
                visionModel = "Use main model",
                decisionModel = null,
                efforts = mapOf(
                    ModelRole.Main to "low",
                    ModelRole.Light to "minimal",
                ),
                builtin = true,
                description = "Cheap light tier and low effort for quick replies",
            ),
            ModelProfile(
                name = "Deep",
                mainModel = resolvedMain,
                lightModel = resolvedMain,
                visionModel = "Use main model",
                decisionModel = null,
                efforts = mapOf(ModelRole.Main to "xhigh"),
                builtin = true,
                description = "Maximum reasoning effort on the main model",
            ),
            ModelProfile(
                name = "Privacy",
                mainModel = resolvedMain,
                lightModel = light ?: resolvedMain,
                visionModel = "Use main model",
                decisionModel = null,
                efforts = mapOf(
                    ModelRole.Main to "medium",
                    ModelRole.Light to "low",
                ),
                builtin = true,
                description = "Manual confirmations; no provider decision model",
            ),
        )
    }

    private fun orderedSaved(context: Context): Pair<String?, List<StoredProvider>> =
        ProviderStore.loadMainModel(context) to ProviderStore.load(context)

    /** The shipped presets for [context]'s saved providers. */
    fun builtins(context: Context): List<ModelProfile> {
        val (main, stored) = orderedSaved(context)
        return builtins(main, savedModels(stored))
    }

    /** Static shipped names (empty picks); kept for callers that only need the names. */
    val BUILTIN_NAMES = listOf("Coding", "Fast", "Deep", "Privacy")

    /**
     * The full per-role effort writes applying [profile] performs: every
     * [ModelRole] present once — the preset's level when it names the
     * role, null (clear) otherwise — so no effort from a previously
     * applied preset leaks into this one. An unknown/blank level a
     * profile somehow carries (hand-built; JSON drops them) also
     * clears — the writes are exactly what apply persists.
     * Pure: unit-tested directly.
     */
    internal fun effortWrites(profile: ModelProfile): Map<ModelRole, String?> =
        ModelRole.entries.associateWith { role ->
            profile.efforts[role]?.takeIf { it in EFFORTS_OK }
        }

    /**
     * The next free "Profile N" name among [existing] user profiles:
     * one past the largest "Profile N" in use, so deleting a middle
     * profile never reuses (and silently overwrites) an existing name.
     * Pure: unit-tested directly.
     */
    internal fun nextProfileName(existing: List<ModelProfile>): String {
        val used = existing.mapNotNull { profile ->
            profile.name.removePrefix("Profile ").toIntOrNull()
                ?.takeIf { profile.name == "Profile $it" }
        }
        return "Profile ${(used.maxOrNull() ?: 0) + 1}"
    }

    /** Persona `SettingsPrefs` falls back to when none is chosen. */
    private const val DEFAULT_PERSONA = "Default"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * The four built-ins (seeded from saved picks) followed by any
     * user-saved profiles in stored order. A stored profile whose name
     * matches a built-in replaces that built-in's picks (a user override
     * of a shipped preset); other stored entries append after it.
     */
    fun load(context: Context): List<ModelProfile> {
        val seeded = builtins(context)
        val raw = prefs(context).getString(KEY, null) ?: return seeded
        val stored = profilesFromJson(raw)
        if (stored.isEmpty()) return seeded
        val seededNames = seeded.map { it.name }.toSet()
        val overrides = stored.filter { it.name in seededNames }.associateBy { it.name }
        val extras = stored.filter { it.name !in seededNames }
        return seeded.map { overrides[it.name] ?: it } + extras
    }

    fun loadActiveName(context: Context): String? =
        prefs(context).getString(KEY_ACTIVE_PREFIX + "name", null)?.takeIf { it.isNotBlank() }

    fun clearActive(context: Context) {
        prefs(context).edit().remove(KEY_ACTIVE_PREFIX + "name").apply()
    }

    /**
     * True when [profile] fully matches the current picks: every role
     * pick (with a blank profile pick meaning that role is unset, so a
     * no-models-saved built-in is not "active" against a configured
     * main and a blank light/decision pick needs that role unset), the
     * persona (when the preset names one; a blank profile persona means
     * the default persona), and every role's stored effort after
     * replacement semantics ([effortWrites]; the global-effort fallback
     * is not part of a preset, see [ThinkingChoice.storedEffortFor]).
     */
    fun isActive(context: Context, profile: ModelProfile): Boolean {
        val snapshot = SettingsPrefs.load(context)
        if (profile.mainModel?.takeIf { it.isNotBlank() } !=
            ProviderStore.loadMainModel(context)?.takeIf { it.isNotBlank() }
        ) return false
        val vision = profile.visionModel?.takeIf { it.isNotBlank() }
        val currentVision = snapshot.visionChoice.takeIf { it.isNotBlank() }
        if (vision != null && vision != currentVision) return false
        if (profile.lightModel?.takeIf { it.isNotBlank() } != snapshot.lightModel) return false
        if (profile.decisionModel?.takeIf { it.isNotBlank() } != snapshot.decisionModel) return false
        val persona = profile.personaName?.takeIf { it.isNotBlank() }
        // Blank persona means the default persona, matching captureCurrent
        // (which records only a non-blank persona) — a preset captured on
        // the default persona is still active against a default snapshot.
        if ((persona ?: DEFAULT_PERSONA) != snapshot.personaName) return false
        return effortWrites(profile).all { (role, effort) ->
            com.example.shiina.chat.ThinkingChoice.storedEffortFor(context, role) == effort
        }
    }

    /** Persist [custom] user profiles (built-ins are never written). */
    fun saveCustomList(context: Context, profiles: List<ModelProfile>): Boolean {
        val custom = profiles.filter { !it.builtin && it.name.isNotBlank() }
        val raw = profilesToJson(custom)
        return runCatching {
            prefs(context).edit().putString(KEY, raw).apply()
            true
        }.getOrDefault(false)
    }

    /**
     * Save [profile] as a user profile: replaces a stored entry with the
     * same name, or appends. Built-in names stay user-overridable (see
     * [load]) but are written as user entries, seeded built-ins never.
     */
    fun saveCustom(context: Context, profile: ModelProfile): Boolean {
        if (profile.name.isBlank()) return false
        val current = load(context).filter { !it.builtin }
        val next = current.filterNot { it.name == profile.name } + profile.copy(builtin = false)
        return saveCustomList(context, next)
    }

    /** Remove the user profile named [name]; built-ins cannot be deleted. */
    fun deleteCustom(context: Context, name: String): Boolean {
        if (name.isBlank()) return false
        val current = load(context)
        if (current.any { it.builtin && it.name == name }) return false
        val next = current.filterNot { it.name == name }
        if (next.size == current.size) return false
        val saved = saveCustomList(context, next.filter { !it.builtin })
        if (loadActiveName(context) == name) clearActive(context)
        return saved
    }

    /** Capture the current role picks + per-role efforts + persona as a named profile. */
    fun captureCurrent(context: Context, name: String): Boolean {
        val snapshot = SettingsPrefs.load(context)
        return saveCustom(
            context,
            ModelProfile(
                name = name,
                mainModel = ProviderStore.loadMainModel(context),
                visionModel = snapshot.visionChoice.takeIf { it.isNotBlank() },
                lightModel = snapshot.lightModel,
                decisionModel = snapshot.decisionModel,
                efforts = com.example.shiina.chat.ThinkingChoice.effortsByRole(context),
                personaName = snapshot.personaName.takeIf { it.isNotBlank() },
            ),
        )
    }

    /** The stored profiles parsed from [raw]; empty for null/blank/garbage. */
    internal fun profilesFromJson(raw: String?): List<ModelProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val name = o.optString("name").trim()
                    if (name.isBlank()) continue
                    val efforts = mutableMapOf<ModelRole, String?>()
                    val eo = o.optJSONObject("efforts")
                    if (eo != null) {
                        eo.keys().forEach { k ->
                            val role = runCatching { ModelRole.valueOf(k) }.getOrNull() ?: return@forEach
                            eo.optString(k).takeIf { it.isNotBlank() && it in EFFORTS_OK }?.let { v ->
                                efforts[role] = v
                            }
                        }
                    }
                    add(
                        ModelProfile(
                            name = name,
                            mainModel = o.optString("main").takeIf { it.isNotBlank() },
                            visionModel = o.optString("vision").takeIf { it.isNotBlank() },
                            lightModel = o.optString("light").takeIf { it.isNotBlank() },
                            decisionModel = o.optString("decision").takeIf { it.isNotBlank() },
                            efforts = efforts,
                            personaName = o.optString("persona").takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    /** JSON for [profiles]; the pure half of the store, round-tripped by tests. */
    internal fun profilesToJson(profiles: List<ModelProfile>): String {
        val arr = JSONArray()
        for (p in profiles) {
            val o = JSONObject()
            o.put("name", p.name)
            p.mainModel?.takeIf { it.isNotBlank() }?.let { o.put("main", it) }
            p.visionModel?.takeIf { it.isNotBlank() }?.let { o.put("vision", it) }
            p.lightModel?.takeIf { it.isNotBlank() }?.let { o.put("light", it) }
            p.decisionModel?.takeIf { it.isNotBlank() }?.let { o.put("decision", it) }
            p.personaName?.takeIf { it.isNotBlank() }?.let { o.put("persona", it) }
            val eo = JSONObject()
            p.efforts.forEach { (role, effort) ->
                if (effort != null && effort in EFFORTS_OK) eo.put(role.name, effort)
            }
            if (eo.length() > 0) o.put("efforts", eo)
            arr.put(o)
        }
        return arr.toString()
    }

    /**
     * Apply [profile] atomically: main (ProviderStore), vision, light,
     * decision and persona (one SettingsPrefs save) and per-role efforts
     * land together before this returns, so a 1-tap switch in the model
     * sheet never leaves a half-applied preset. Blank main/vision picks
     * keep those roles untouched (a user profile may name only some
     * roles); a null/blank light or decision pick clears that role; a
     * null persona leaves the persona untouched; and efforts are
     * replaced in full ([effortWrites]: roles the preset does not name
     * are cleared). A profile with no model picks at all leaves every
     * role alone (only efforts/persona move).
     *
     * Group bindings are cleared for roles whose model pick changes, so
     * a preset never fights a bound group (same rule as RoleChoices).
     */
    fun apply(context: Context, profile: ModelProfile) {
        val main = profile.mainModel?.takeIf { it.isNotBlank() }
        val vision = profile.visionModel?.takeIf { it.isNotBlank() }
        val light = profile.lightModel?.takeIf { it.isNotBlank() }
        val decision = profile.decisionModel?.takeIf { it.isNotBlank() }
        val persona = profile.personaName?.takeIf { it.isNotBlank() }
        main?.let { ProviderStore.saveMainModel(context, it) }
        val edits = mutableListOf<(SettingsSnapshot) -> SettingsSnapshot>()
        vision?.let { v -> edits += { it.copy(visionChoice = v, visionGroup = null) } }
        edits += { it.copy(lightModel = light, lightGroup = null) }
        edits += { it.copy(decisionModel = decision) }
        persona?.let { p -> edits += { it.copy(personaName = p) } }
        if (main != null) edits += { it.copy(mainGroup = null) }
        SettingsPrefs.updateMany(context, edits)
        com.example.shiina.chat.ThinkingChoice.setEffortsFor(context, effortWrites(profile))
        prefs(context).edit().putString(KEY_ACTIVE_PREFIX + "name", profile.name).apply()
    }
}
