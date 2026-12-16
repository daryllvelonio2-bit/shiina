package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.ListedModel
import com.example.shiina.core.model.ModelFacts

/**
 * P37 per-account model pick (providerId -> modelId), persisted
 * non-secret in plain SharedPreferences and loadable synchronously.
 *
 * Shiina's pattern is sign-in-time listing: after ChatGPT/xAI/OpenRouter
 * sign-in it lists the account's models (`ModelCatalog`) and stores
 * them on the account provider, which then feeds the normal role
 * pickers and an automatic main pick when none exists. Shiina's
 * [AccountStore] sign-in flows do not fetch a model list and
 * `ProviderModelFactory.accountProvider` carries `models = emptyList()`,
 * so candidates here come read-only from the bundled core catalogue
 * ([ModelFacts.listed] at the account's base URL — the same built-in
 * list Shiina falls back to when a provider lists none). A catalogue
 * with no entry for the base URL yields no candidates; ids are never
 * invented (in particular the Responses-kind defaults are NOT offered
 * for xAI/OpenRouter accounts, whose ids they are not).
 *
 * Consumption: `ProviderModelFactory.resolveAccountFallback` builds a
 * signed-in account's model when chat asks for the wanted id, and a
 * blank wanted id falls back to this pick (`resolveAccount` loads it),
 * so the pick drives resolution when no main model is set and no saved
 * provider exists. Two host guards still sit in front of that path and
 * are reported with the slice (the loop's implicit-model check and
 * ShiinaApp's main-pick guard).
 */
object AccountModelPick {
    private const val PREFS = "shiina_account_model_picks"
    private const val KEY_PREFIX = "model_"

    private val KNOWN_PROVIDERS = setOf(PROVIDER_CHATGPT, PROVIDER_XAI, PROVIDER_OPENROUTER)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Pure: the known account provider id [providerId] names (trimmed, lowercased), or null. */
    fun normalizeProviderId(providerId: String?): String? =
        providerId?.trim()?.lowercase()?.takeIf { it in KNOWN_PROVIDERS }

    /** Pure: [modelId] trimmed, or null when blank. */
    fun normalizeModelId(modelId: String?): String? =
        modelId?.trim()?.takeIf { it.isNotBlank() }

    /**
     * Pure: chat-usable candidate ids from a catalogue [listed] —
     * [ProviderModelFactory.usableChatModels] (usable, not explicitly
     * non-chat, deduped), additionally dropping ids the catalogue says
     * cannot call tools (`toolCalls == false`: image/video/embedding
     * rows), since the chat loop requires tool calling.
     */
    fun candidateModels(listed: List<ListedModel>): List<String> =
        ProviderModelFactory.usableChatModels(
            listed.filter { it.id.isNotBlank() && it.toolCalls != false },
        )

    /**
     * Catalogue candidates for [account]'s base URL; empty when that
     * base is blank or the bundled catalogue lists nothing for it —
     * callers show an honest empty state instead of guessing an id.
     */
    fun candidatesFor(account: StoredAccountSession): List<String> {
        val baseUrl = ProviderModelFactory.accountBaseUrl(account)
        if (baseUrl.isBlank()) return emptyList()
        return candidateModels(ModelFacts.listed(baseUrl).orEmpty())
    }

    /** The saved pick for [providerId], synchronously; null when none saved or provider unknown. */
    fun load(context: Context, providerId: String): String? {
        val id = normalizeProviderId(providerId) ?: return null
        return normalizeModelId(prefs(context).getString(KEY_PREFIX + id, null))
    }

    /** Saves [modelId] as [providerId]'s pick; a blank/null model clears it. Unknown providers are ignored. */
    fun save(context: Context, providerId: String, modelId: String?) {
        val id = normalizeProviderId(providerId) ?: return
        val editor = prefs(context).edit()
        val model = normalizeModelId(modelId)
        if (model == null) editor.remove(KEY_PREFIX + id) else editor.putString(KEY_PREFIX + id, model)
        editor.apply()
    }

    /** Clears [providerId]'s saved pick (also the sign-out cleanup). */
    fun clear(context: Context, providerId: String) = save(context, providerId, null)
}

/**
 * P41 pooled-key list arithmetic behind the provider-detail key-pool
 * UI in `ModelsParityRoot`. Pure on purpose (JVM-tested without
 * Android); the UI persists results through the existing
 * [ProviderStore.save] path (`provider.copy(apiKey = primaryOf(pool),
 * apiKeys = pool)`), which seals every key exactly like the
 * Add-provider form and rename/base-URL saves on that page.
 */
object KeyPoolKeys {

    /** [provider]'s pool as rotation sees it: saved pool, primary first, blank-free, deduped. */
    fun of(provider: StoredProvider): List<String> = ProviderModelFactory.keyPoolKeys(provider)

    /** Pool after adding [newKey]: trimmed; a blank or already-present key changes nothing. */
    fun withAdded(pool: List<String>, newKey: String): List<String> {
        val key = newKey.trim()
        if (key.isBlank() || key in pool) return pool
        return pool + key
    }

    /** Pool after removing [key] (trimmed); an absent key changes nothing. */
    fun withRemoved(pool: List<String>, key: String): List<String> =
        pool.filterNot { it == key.trim() }

    /** Primary key to save alongside [pool]: the first key, or blank for a keyless provider. */
    fun primaryOf(pool: List<String>): String = pool.firstOrNull().orEmpty()
}
