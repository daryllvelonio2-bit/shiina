package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.usage.AllowanceSource
import com.example.shiina.core.net.LocalHosts
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

/**
 * P43 app-side allowance/choice types, adapted from Mika's chat settings to
 * the picks Shiina actually persists (a saved main model id, per-conversation
 * overrides, model groups). [TaskModelSnapshot] itself lives with the role
 * resolution in [RoleChoices]; this file holds the display/route half:
 * [CurrentModelAllowance], [ConversationSettings] and [AllowanceRoute].
 */

/**
 * What the usage surface shows for "current model": the label plus the
 * providers an allowance lookup would ask (one for a concrete model, the
 * distinct member providers for a group).
 */
data class CurrentModelAllowance(
    val modelLabel: String,
    val providers: List<StoredProvider>,
)

/**
 * The current main allowance over explicit inputs, matching Mika's order:
 * the concrete main pick when [mainModelId] is a saved model, else the first
 * group with a resolvable member, else the implicit first-saved resolution,
 * else null (nothing to show). Pure; never invents a model.
 */
fun currentModelAllowance(
    providers: List<StoredProvider>,
    mainModelId: String?,
    groups: List<ModelGroup> = emptyList(),
): CurrentModelAllowance? {
    modelFor(providers, mainModelId)?.let { model ->
        providerForModel(providers, model)?.let { provider ->
            return CurrentModelAllowance(modelLabel = model, providers = listOf(provider))
        }
    }
    val group = groups.firstOrNull { groupModelFor(providers, it) != null }
    if (group != null) {
        val owners = RoleChoices.resolveGroup(group, providers).map { it.provider }.distinctBy { it.name }
        if (group.name.isNotBlank() || owners.isNotEmpty()) {
            return CurrentModelAllowance(modelLabel = group.name, providers = owners)
        }
    }
    return primaryModel(providers, mainModelId)?.let { (provider, model) ->
        CurrentModelAllowance(modelLabel = model, providers = listOf(provider))
    }
}

/**
 * One conversation's own model choice: [mainOverride] is a saved model id or
 * null (follow the global main pick); [effort] is a reasoning effort or null
 * (follow the global setting). It only affects the next run.
 */
data class ConversationSettings(
    val mainOverride: String? = null,
    val effort: String? = null,
)

/** Serializes conversation settings. Pure. */
fun conversationSettingsToJson(settings: ConversationSettings): String {
    val o = JSONObject()
    settings.mainOverride?.let { o.put("main", it) }
    settings.effort?.let { o.put("effort", it) }
    return o.toString()
}

/** Parses conversation settings defensively (defaults on anything unreadable). Pure. */
fun conversationSettingsFromJson(raw: String?): ConversationSettings {
    if (raw.isNullOrBlank()) return ConversationSettings()
    return runCatching {
        val o = JSONObject(raw)
        ConversationSettings(
            mainOverride = o.optString("main").takeIf { it.isNotBlank() },
            effort = o.optString("effort").takeIf { it.isNotBlank() },
        )
    }.getOrDefault(ConversationSettings())
}

/**
 * Per-conversation settings persisted in SharedPreferences (one small JSON
 * document per conversation id), plus the effective-main resolution: a saved
 * override that no provider lists anymore falls back to the global main
 * pick, exactly like the role picker treats stale picks.
 */
object ConversationSettingsStore {
    private const val PREFS = "shiina_conversation_settings"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context, conversationId: String): ConversationSettings =
        conversationSettingsFromJson(prefs(context).getString(conversationId, null))

    fun save(context: Context, conversationId: String, settings: ConversationSettings) {
        if (conversationId.isBlank()) return
        prefs(context).edit().putString(conversationId, conversationSettingsToJson(settings)).apply()
    }

    fun clear(context: Context, conversationId: String) {
        prefs(context).edit().remove(conversationId).apply()
    }

    /**
     * The main pick this conversation would run with: its saved override when
     * a provider still lists it, otherwise the global main resolution
     * ([ProviderStore.primaryModelFor] with no override).
     */
    fun effectiveMain(context: Context, conversationId: String): RolePick? {
        val providers = ProviderStore.load(context)
        val override = load(context, conversationId).mainOverride
        val pair = override?.let { providerForModel(providers, it)?.let { p -> p to it } }
            ?: ProviderStore.primaryModelFor(context, null)
        return pair?.let { (provider, model) -> RolePick(provider, model) }
    }
}

/**
 * Where a provider's usage/allowance can be looked up: a core
 * [AllowanceSource] that can be queried with the provider's key, and/or the
 * dashboard page a person opens. Honest subset of Mika's table — only the
 * providers Shiina's presets actually name; anything else is the empty route.
 */
data class AllowanceRoute(
    val source: AllowanceSource? = null,
    val dashboard: String? = null,
    val selfHosted: Boolean = false,
)

/** The allowance route for one saved [provider], matched on its kind/base URL/name. Pure. */
fun allowanceRouteFor(provider: StoredProvider): AllowanceRoute {
    val kind = ProviderModelFactory.kindOf(provider).lowercase()
    val url = provider.baseUrl.trim().toHttpUrlOrNull()
    val host = url?.host.orEmpty()
    val haystack = "$kind ${provider.name.lowercase()} $host ${provider.baseUrl.lowercase()}"
    if (url != null && LocalHosts.bypassesProxy(host)) return AllowanceRoute(selfHosted = true)
    return when {
        "deepseek" in haystack -> AllowanceRoute(
            AllowanceSource.DeepSeek, "https://platform.deepseek.com/usage",
        )
        "openrouter" in haystack -> AllowanceRoute(
            AllowanceSource.OpenRouter, "https://openrouter.ai/settings/credits",
        )
        "moonshot" in haystack || "kimi" in haystack -> AllowanceRoute(
            AllowanceSource.Kimi, "https://platform.kimi.com/console/account",
        )
        "siliconflow" in haystack -> AllowanceRoute(
            AllowanceSource.SiliconFlow, "https://cloud.siliconflow.cn/expensebill",
        )
        "anthropic" in haystack -> AllowanceRoute(dashboard = "https://platform.claude.com/cost")
        "generativelanguage" in haystack || "gemini" in haystack -> AllowanceRoute(
            dashboard = "https://aistudio.google.com/usage",
        )
        "api.openai.com" in haystack -> AllowanceRoute(
            dashboard = "https://platform.openai.com/settings/organization/billing/overview",
        )
        "api.x.ai" in haystack -> AllowanceRoute(dashboard = "https://console.x.ai/")
        else -> AllowanceRoute()
    }
}
