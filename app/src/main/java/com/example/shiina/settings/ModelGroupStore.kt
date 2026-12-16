package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.GroupMember
import com.example.shiina.core.model.GroupStrategy
import com.example.shiina.core.model.MemberKey
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelRole
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persisted model groups (P39) over the core [ModelGroup] shape.
 *
 * The core `GroupMember.configId` points at Shiina's `ProviderConfig` id, which
 * Shiina does not have; here a member id is the stable [MemberKey] form
 * `"providerName/model"` ([memberKeyOf]), and [RoleChoices.resolveGroup]
 * reconciles it against the saved [StoredProvider]s (provider by name, model
 * exact). Members whose provider/model is no longer saved simply do not
 * resolve — they are skipped, never invented.
 *
 * [com.example.shiina.core.model.GroupLimits] are not persisted: the core
 * marks them "v1 does not read them", so a loaded group carries the defaults.
 * No secrets live in a group (only provider names and model ids), so the
 * document is plain JSON in SharedPreferences like [ProviderStore]'s shape
 * minus the keys.
 */
object ModelGroupStore {
    private const val PREFS = "shiina_model_groups"
    private const val KEY_GROUPS = "groups_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<ModelGroup> {
        val raw = prefs(context).getString(KEY_GROUPS, null) ?: return emptyList()
        return groupsFromJson(raw)
    }

    /** Upserts [group] by id. */
    fun save(context: Context, group: ModelGroup) {
        if (group.id.isBlank()) return
        writeAll(context, load(context).filterNot { it.id == group.id } + group)
    }

    /** Removes the group with this id. Returns false when nothing matched. */
    fun delete(context: Context, id: String): Boolean {
        val current = load(context)
        val next = current.filterNot { it.id == id }
        if (next.size == current.size) return false
        writeAll(context, next)
        return true
    }

    private fun writeAll(context: Context, groups: List<ModelGroup>) {
        prefs(context).edit().putString(KEY_GROUPS, groupsToJson(groups)).apply()
    }

    /** The stable member id for a saved (provider, model): `"providerName/model"`. */
    fun memberKeyOf(provider: StoredProvider, model: String): String =
        MemberKey(provider.name, model).toString()

    /**
     * A group built from saved [picks] in the given order (priority = index).
     * Pure — the editor groundwork the Models page builds on.
     */
    fun groupFromPicks(
        id: String,
        name: String,
        picks: List<Pair<StoredProvider, String>>,
        strategy: GroupStrategy = GroupStrategy.Failover,
        sticky: Boolean = true,
    ): ModelGroup = ModelGroup(
        id = id,
        name = name,
        strategy = strategy,
        members = picks.mapIndexed { index, (provider, model) ->
            GroupMember(configId = memberKeyOf(provider, model), priority = index)
        },
        sticky = sticky,
    )

    /**
     * Capability gate for [group] under [role] against the saved [providers]:
     * each member id is resolved through [RoleChoices.resolveGroup] and its
     * built capabilities come from [ProviderModelFactory.capabilitiesForModel].
     * Unresolvable members count as "no capabilities" (core `usableFor` rule).
     */
    fun usable(group: ModelGroup, role: ModelRole, providers: List<StoredProvider>): Boolean =
        RoleChoices.groupUsable(group, role) { configId ->
            val probe = ModelGroup(id = "__probe__", name = "", members = listOf(GroupMember(configId)))
            RoleChoices.resolveGroup(probe, providers).firstOrNull()
                ?.let { ProviderModelFactory.capabilitiesForModel(it.provider, it.model) }
        }
}

/** Serializes groups (strategy by wire name; nullable member fields omitted when null). Pure. */
fun groupsToJson(groups: List<ModelGroup>): String {
    val arr = JSONArray()
    for (g in groups) {
        val members = JSONArray()
        for (m in g.members) {
            val o = JSONObject()
                .put("configId", m.configId)
                .put("priority", m.priority)
                .put("weight", m.weight)
                .put("enabled", m.enabled)
            m.reasoningEffort?.let { o.put("reasoningEffort", it) }
            m.costRank?.let { o.put("costRank", it) }
            members.put(o)
        }
        arr.put(
            JSONObject()
                .put("id", g.id)
                .put("name", g.name)
                .put("strategy", g.strategy.wire)
                .put("sticky", g.sticky)
                .put("raceReadOnly", g.raceReadOnly)
                .put("members", members),
        )
    }
    return arr.toString()
}

/** Parses groups defensively: bad entries are skipped, unknown strategies read as failover. Pure. */
fun groupsFromJson(raw: String?): List<ModelGroup> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                val membersArr = o.optJSONArray("members")
                val members = mutableListOf<GroupMember>()
                if (membersArr != null) {
                    for (j in 0 until membersArr.length()) {
                        val m = membersArr.optJSONObject(j) ?: continue
                        val configId = m.optString("configId")
                        if (configId.isEmpty()) continue
                        members += GroupMember(
                            configId = configId,
                            priority = m.optInt("priority", 0),
                            weight = m.optInt("weight", 1),
                            enabled = m.optBoolean("enabled", true),
                            reasoningEffort = m.optString("reasoningEffort").takeIf { it.isNotBlank() },
                            costRank = if (m.has("costRank")) m.optInt("costRank") else null,
                        )
                    }
                }
                add(
                    ModelGroup(
                        id = id,
                        name = o.optString("name"),
                        strategy = GroupStrategy.of(o.optString("strategy")),
                        members = members,
                        sticky = o.optBoolean("sticky", true),
                        raceReadOnly = o.optBoolean("raceReadOnly", false),
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}
