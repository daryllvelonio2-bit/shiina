package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.secure.SecretEnvelope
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
 * The API key is a secret (A41), so the document never holds one: it is sealed
 * with the AndroidKeyStore key [DEFAULT_KEY_ALIAS] and stored as a [SecretEnvelope]
 * text value (base64 of an AES-256-GCM blob) under `apiKeySealed`. The first load
 * of a document written by an older build still carries the plaintext `apiKey`
 * field; that load seals every key, rewrites the document once and drops the
 * plaintext field for good — later loads only ever see sealed values, so the
 * migration happens exactly once.
 *
 * Fails closed throughout: a key that cannot be decrypted (key lost, value
 * tampered with) reads back empty while the ciphertext stays untouched, and a key
 * that cannot be encrypted skips the write entirely. No path here writes a
 * plaintext key.
 */
object ProviderStore {
    private const val PREFS = "shiina_providers"
    private const val KEY_PROVIDERS = "providers_json"
    private const val KEY_MAIN_MODEL = "main_model"

    /** Sealed key field written by this build. */
    private const val FIELD_KEY_SEALED = "apiKeySealed"

    /** Plaintext key field written by builds before A41: read once for the migration, never written. */
    private const val FIELD_KEY_LEGACY = "apiKey"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    fun load(context: Context): List<StoredProvider> {
        val raw = prefs(context).getString(KEY_PROVIDERS, null) ?: return emptyList()
        val doc = runCatching { readDocument(raw, cipher()) }.getOrNull() ?: return emptyList()
        if (doc.legacyKeys) migrateToSealed(context, doc.providers)
        return doc.providers.filter { it.name.isNotBlank() }
    }

    /** Upserts [provider] by name (same display name replaces the old entry). */
    fun save(context: Context, provider: StoredProvider) {
        if (provider.name.isBlank()) return
        writeDocument(context, upsertProvider(load(context), provider), commit = false)
    }

    /**
     * Removes the saved provider with this display name (case-insensitive) and
     * persists the shorter list. Returns false when nothing matched.
     */
    fun delete(context: Context, name: String): Boolean {
        if (name.isBlank()) return false
        val current = load(context)
        val next = removeProvider(current, name)
        if (next.size == current.size) return false
        writeDocument(context, next, commit = false)
        return true
    }

    fun loadMainModel(context: Context): String? =
        prefs(context).getString(KEY_MAIN_MODEL, null)?.takeIf { it.isNotBlank() }

    fun saveMainModel(context: Context, model: String?) {
        val editor = prefs(context).edit()
        if (model.isNullOrBlank()) editor.remove(KEY_MAIN_MODEL) else editor.putString(KEY_MAIN_MODEL, model)
        editor.apply()
    }

    /** One parsed document, plus whether it still carried the pre-A41 plaintext field. */
    private class Document(val providers: List<StoredProvider>, val legacyKeys: Boolean)

    private fun readDocument(raw: String, cipher: KeyCipher): Document {
        val arr = JSONArray(raw)
        var legacyKeys = false
        val providers = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val sealed = o.optString(FIELD_KEY_SEALED).takeIf { it.isNotBlank() }
                // 有旧字段(哪怕值是空的)就算还没迁移:迁移后整份 JSON 重写,那个字段就没了
                val hasLegacy = o.has(FIELD_KEY_LEGACY)
                if (hasLegacy) legacyKeys = true
                val apiKey = when {
                    // Presence of the sealed field wins, even when it will not open:
                    // a tampered/lost-key value must read empty and never silently
                    // fall back to a stale plaintext field in the same document.
                    o.has(FIELD_KEY_SEALED) -> runCatching { SecretEnvelope.openText(cipher, sealed) }.getOrNull().orEmpty()
                    hasLegacy -> o.optString(FIELD_KEY_LEGACY)
                    else -> ""
                }
                val models = mutableListOf<String>()
                val mArr = o.optJSONArray("models")
                if (mArr != null) for (j in 0 until mArr.length()) models += mArr.optString(j)
                add(
                    StoredProvider(
                        name = o.optString("name"),
                        baseUrl = o.optString("baseUrl"),
                        apiKey = apiKey,
                        models = models,
                        kind = o.optString("kind"),
                    )
                )
            }
        }
        return Document(providers, legacyKeys)
    }

    /** 一次性迁移:读完旧明文就把整份文档改写成密文;走 commit,好让这件事立刻落定,下次不再做。 */
    private fun migrateToSealed(context: Context, providers: List<StoredProvider>) {
        writeDocument(context, providers, commit = true)
    }

    /**
     * Seals every key and rewrites the whole document (so no plaintext field survives).
     * Returns false — writing nothing at all — when a key cannot be encrypted: a keystore
     * that is briefly unusable must never turn into a plaintext write, and the previous
     * document (plaintext or sealed) stays in place for the next attempt.
     */
    private fun writeDocument(context: Context, providers: List<StoredProvider>, commit: Boolean): Boolean {
        val cipher = cipher()
        val arr = JSONArray()
        for (p in providers) {
            val sealed = runCatching { SecretEnvelope.sealText(cipher, p.apiKey) }.getOrNull() ?: return false
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("baseUrl", p.baseUrl)
                    .put(FIELD_KEY_SEALED, sealed)
                    .put("models", JSONArray(p.models))
                    .put("kind", p.kind)
            )
        }
        val editor = prefs(context).edit().putString(KEY_PROVIDERS, arr.toString())
        if (commit) editor.commit() else editor.apply()
        return true
    }
}

/**
 * The list arithmetic behind [ProviderStore.save]: the new entry replaces any
 * earlier provider with the same display name (case-insensitive) and keeps its
 * place at the end. Pure on purpose — the JVM tests cover it without Android.
 */
internal fun upsertProvider(providers: List<StoredProvider>, provider: StoredProvider): List<StoredProvider> =
    providers.filterNot { it.name.equals(provider.name, ignoreCase = true) } + provider

/** The list arithmetic behind [ProviderStore.delete]: drop by display name, case-insensitive. */
internal fun removeProvider(providers: List<StoredProvider>, name: String): List<StoredProvider> =
    providers.filterNot { it.name.equals(name, ignoreCase = true) }
