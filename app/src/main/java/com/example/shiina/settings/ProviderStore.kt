package com.example.shiina.settings

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * One persisted model provider: display name, API kind, base URL, key, and the
 * model names saved for it. [kind] is one of the ProviderModelFactory kinds
 * (OpenAiCompat / Anthropic / Gemini / OpenAiResponses); blank means "infer
 * from [name]/[baseUrl]" at build time.
 */
data class StoredProvider(
    val name: String,
    val baseUrl: String,
    val apiKey: String,
    val models: List<String>,
    val kind: String = "",
)

/**
 * Persisted provider settings in SharedPreferences, same pattern as ThemeStore:
 * a small JSON document under one key, written with apply(). The main-model
 * choice is kept alongside so a restart restores the same chat model.
 *
 * Note: the API key sits in plaintext preferences (matching the ThemeStore
 * level of storage for Phase 1). Mika encrypts keys via the Android keystore;
 * that hardening is a later step, not part of this wiring.
 */
object ProviderStore {
    private const val PREFS = "shiina_providers"
    private const val KEY_PROVIDERS = "providers_json"
    private const val KEY_MAIN_MODEL = "main_model"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): List<StoredProvider> = runCatching {
        val raw = prefs(context).getString(KEY_PROVIDERS, null) ?: return emptyList()
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val models = mutableListOf<String>()
                val mArr = o.optJSONArray("models")
                if (mArr != null) for (j in 0 until mArr.length()) models += mArr.optString(j)
                add(
                    StoredProvider(
                        name = o.optString("name"),
                        baseUrl = o.optString("baseUrl"),
                        apiKey = o.optString("apiKey"),
                        models = models,
                        kind = o.optString("kind"),
                    )
                )
            }
        }
    }.getOrDefault(emptyList()).filter { it.name.isNotBlank() }

    /** Upserts [provider] by name (same display name replaces the old entry). */
    fun save(context: Context, provider: StoredProvider) {
        if (provider.name.isBlank()) return
        val next = load(context).filterNot { it.name.equals(provider.name, ignoreCase = true) } + provider
        persist(context, next)
    }

    private fun persist(context: Context, providers: List<StoredProvider>) {
        val arr = JSONArray()
        providers.forEach { p ->
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("baseUrl", p.baseUrl)
                    .put("apiKey", p.apiKey)
                    .put("models", JSONArray(p.models))
                    .put("kind", p.kind)
            )
        }
        prefs(context).edit().putString(KEY_PROVIDERS, arr.toString()).apply()
    }

    fun loadMainModel(context: Context): String? =
        prefs(context).getString(KEY_MAIN_MODEL, null)?.takeIf { it.isNotBlank() }

    fun saveMainModel(context: Context, model: String?) {
        val editor = prefs(context).edit()
        if (model.isNullOrBlank()) editor.remove(KEY_MAIN_MODEL) else editor.putString(KEY_MAIN_MODEL, model)
        editor.apply()
    }
}
