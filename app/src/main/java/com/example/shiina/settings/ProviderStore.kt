package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.ModelGroup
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
    /**
     * Every key saved for this provider, primary first (wave 11E key pools).
     * Empty on providers saved before pools existed; readers fall back to
     * [apiKey]. The form writes the primary key into both fields.
     */
    val apiKeys: List<String> = emptyList(),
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

    /** Sealed key-pool field (wave 11E): a JSON-array string of sealed keys, primary first. */
    private const val FIELD_KEYS_SEALED = "apiKeysSealed"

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

    /** The saved provider that lists [modelId], or null when no provider does. */
    fun providerForModel(context: Context, modelId: String?): StoredProvider? =
        providerForModel(load(context), modelId)

    /** [modelId] itself when some saved provider lists it, else null. */
    fun modelFor(context: Context, modelId: String?): String? = modelFor(load(context), modelId)

    /** Persisted main pick when still saved, else the first saved (provider, model). */
    fun primaryModel(context: Context): Pair<StoredProvider, String>? =
        primaryModel(load(context), loadMainModel(context))

    /**
     * The primary (provider, model) for an explicit pick (e.g. a
     * per-conversation override, P43): [modelId] when a saved provider lists
     * it, otherwise the persisted main resolution ([primaryModel]). A stale
     * pick therefore falls back to the user's global main, never to a guess.
     */
    fun primaryModelFor(context: Context, modelId: String?): Pair<StoredProvider, String>? =
        primaryModelFor(load(context), modelId, loadMainModel(context))

    /** Every other saved (provider, model) after [primaryModel], in saved order. */
    fun fallbackChain(context: Context, excludeModelId: String? = null): List<Pair<StoredProvider, String>> =
        fallbackChain(load(context), loadMainModel(context), excludeModelId)

    /**
     * The first saved (provider, model) a model [group] resolves to: enabled
     * members in priority order, first resolvable member wins (same member
     * forms as `RoleChoices.resolveGroup`). Null when no member resolves.
     */
    fun groupModelFor(context: Context, group: ModelGroup): Pair<StoredProvider, String>? =
        groupModelFor(load(context), group)

    /** One parsed document, plus whether it still carried the pre-A41 plaintext field. */
    private class Document(val providers: List<StoredProvider>, val legacyKeys: Boolean)

    private fun readDocument(raw: String, cipher: KeyCipher): Document {
        val arr = JSONArray(raw)
        var legacyKeys = false
        val providers = buildList {
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val sealed = o.optString(FIELD_KEY_SEALED).takeIf { it.isNotBlank() }
                // An old field existing (even with an empty value) means not yet migrated: migration rewrites the whole JSON, so that field disappears.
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
                // Wave 11E key pools: the sealed primary key still drives
                // `apiKey`; `apiKeysSealed` (a JSON array of sealed keys) carries
                // every key, primary first. A tampered entry reads empty and is
                // dropped; an unreadable whole field falls back to the primary.
                val pooledKeys = readPooledKeys(o, cipher)
                add(
                    StoredProvider(
                        name = o.optString("name"),
                        baseUrl = o.optString("baseUrl"),
                        apiKey = apiKey,
                        models = models,
                        kind = o.optString("kind"),
                        apiKeys = if (pooledKeys.isEmpty()) listOf(apiKey) else pooledKeys,
                    )
                )
            }
        }
        return Document(providers, legacyKeys)
    }

    /** Opens the sealed key pool; any failure reads as an empty pool (primary key still applies). */
    private fun readPooledKeys(o: JSONObject, cipher: KeyCipher): List<String> {
        val raw = o.optString(FIELD_KEYS_SEALED).takeIf { it.isNotBlank() } ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val keys = mutableListOf<String>()
        for (j in 0 until arr.length()) {
            val opened = runCatching { SecretEnvelope.openText(cipher, arr.optString(j)) }.getOrNull().orEmpty()
            if (opened.isNotBlank()) keys += opened
        }
        return keys.distinct()
    }

    /** One-time migration: after reading the old plaintext, rewrite the whole document as ciphertext; use commit so it takes effect immediately and never runs again. */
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
            // Key pool (wave 11E): seal every saved key, primary first. A pool
            // that cannot be sealed writes nothing, exactly like the primary.
            val pool = p.apiKeys.ifEmpty { listOf(p.apiKey) }
            val sealedPool = JSONArray()
            for (poolKey in pool) {
                sealedPool.put(
                    runCatching { SecretEnvelope.sealText(cipher, poolKey) }.getOrNull() ?: return false,
                )
            }
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("baseUrl", p.baseUrl)
                    .put(FIELD_KEY_SEALED, sealed)
                    .put(FIELD_KEYS_SEALED, sealedPool.toString())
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

/** Pure: the first saved provider listing [modelId] (exact model name), or null. */
internal fun providerForModel(providers: List<StoredProvider>, modelId: String?): StoredProvider? {
    val wanted = modelId?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return providers.firstOrNull { wanted in it.models }
}

/** Pure: [modelId] when a saved provider lists it, else null. Never invents a model. */
internal fun modelFor(providers: List<StoredProvider>, modelId: String?): String? {
    val wanted = modelId?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return wanted.takeIf { providers.any { wanted in it.models } }
}

/**
 * Pure: the primary (provider, model) — the persisted main pick when some
 * saved provider still lists it, otherwise the first saved model in saved
 * order. Null when no provider lists any model (callers may still fall back
 * to a kind default, as `ProviderModelFactory.resolve` does).
 */
internal fun primaryModel(
    providers: List<StoredProvider>,
    mainModelId: String?,
): Pair<StoredProvider, String>? {
    val main = modelFor(providers, mainModelId)
    if (main != null) {
        val provider = providerForModel(providers, main) ?: return null
        return provider to main
    }
    for (provider in providers) {
        val model = provider.models.firstOrNull { it.isNotBlank() } ?: continue
        return provider to model
    }
    return null
}

/**
 * Pure: the primary (provider, model) for an explicit [modelId] pick — the
 * pick when some saved provider lists it, otherwise [primaryModel] over
 * [providers]/[mainModelId]. The context half of `ProviderStore.primaryModelFor`.
 */
internal fun primaryModelFor(
    providers: List<StoredProvider>,
    modelId: String?,
    mainModelId: String?,
): Pair<StoredProvider, String>? {
    val wanted = modelFor(providers, modelId)
    if (wanted != null) {
        val provider = providerForModel(providers, wanted) ?: return null
        return provider to wanted
    }
    return primaryModel(providers, mainModelId)
}

/**
 * Pure: every saved (provider, model) except the [primaryModel] pair and
 * [excludeModelId] on its own provider, in saved order, de-duplicated.
 * This is the ordered backup chain `ModelCaller` failover walks; providers
 * with no saved models contribute nothing.
 */
internal fun fallbackChain(
    providers: List<StoredProvider>,
    mainModelId: String?,
    excludeModelId: String? = null,
): List<Pair<StoredProvider, String>> {
    val primary = primaryModel(providers, mainModelId)
    val exclude = excludeModelId?.trim()?.takeIf { it.isNotBlank() }
    val out = mutableListOf<Pair<StoredProvider, String>>()
    for (provider in providers) {
        for (model in provider.models) {
            if (model.isBlank()) continue
            if (primary != null && primary.first.name.equals(provider.name, ignoreCase = true) &&
                primary.second == model
            ) continue
            if (exclude != null && exclude == model &&
                providerForModel(providers, exclude)?.name.equals(provider.name, ignoreCase = true)
            ) continue
            val pair = provider to model
            if (pair !in out) out += pair
        }
    }
    return out
}

/**
 * Pure: the first saved (provider, model) [group] resolves to — enabled
 * members in (priority, list order), skipping members no saved provider
 * resolves (see `RoleChoices.resolveMember` for the member id forms).
 * Null when the group has no resolvable member; never invents a model.
 */
internal fun groupModelFor(
    providers: List<StoredProvider>,
    group: ModelGroup,
): Pair<StoredProvider, String>? =
    RoleChoices.orderedMembers(group)
        .firstNotNullOfOrNull { RoleChoices.resolveMember(it.configId, providers) }
