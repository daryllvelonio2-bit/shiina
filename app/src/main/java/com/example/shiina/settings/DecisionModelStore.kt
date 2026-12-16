package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.decision.DecisionConfig
import com.example.shiina.core.model.decision.DecisionModel
import com.example.shiina.core.model.decision.DecisionProtocol
import com.example.shiina.core.model.decision.GoogleDecisionModel
import com.example.shiina.core.model.decision.SystemOneDecisionModel
import com.example.shiina.core.secure.SecretEnvelope
import okhttp3.OkHttpClient
import org.json.JSONObject

/**
 * The persisted decision-model setting (P38): a core [DecisionConfig] plus
 * its API key. The key is a secret, so the on-device document seals it with
 * the AndroidKeyStore key [DEFAULT_KEY_ALIAS] via [SecretEnvelope]
 * (`apiKeySealed`), like [ProviderStore]'s keys; the no-cipher JSON helpers
 * keep the plaintext shape for JVM tests only. The first load of a
 * pre-P236 plaintext document opens the legacy `apiKey`, rewrites the
 * whole document sealed once (commit) and drops the plaintext field for
 * good. Fails closed: a seal failure writes nothing.
 */
data class StoredDecisionConfig(
    val enabled: Boolean = false,
    val endpoint: String = DecisionConfig.GOOGLE_ENDPOINT,
    val model: String = DecisionConfig.GOOGLE_MODEL,
    val protocol: DecisionProtocol = DecisionProtocol.Google,
    val apiKey: String = "",
) {
    fun toCoreConfig(): DecisionConfig = DecisionConfig(
        enabled = enabled,
        endpoint = endpoint,
        model = model,
        protocol = protocol,
    )

    companion object {
        fun fromCore(config: DecisionConfig, apiKey: String): StoredDecisionConfig = StoredDecisionConfig(
            enabled = config.enabled,
            endpoint = config.endpoint,
            model = config.model,
            protocol = config.protocol,
            apiKey = apiKey,
        )
    }
}

/** Serializes the setting; with [cipher] the key is written only as `apiKeySealed`. Pure. */
fun decisionConfigToJson(config: StoredDecisionConfig, cipher: KeyCipher? = null): String {
    val o = JSONObject()
        .put("enabled", config.enabled)
        .put("endpoint", config.endpoint)
        .put("model", config.model)
        .put("protocol", config.protocol.name)
    if (cipher == null) {
        o.put("apiKey", config.apiKey)
    } else {
        o.put("apiKeySealed", config.apiKey.takeIf { it.isNotBlank() }?.let { SecretEnvelope.sealText(cipher, it) } ?: "")
    }
    return o.toString()
}

/**
 * Parses the setting defensively (defaults on anything unreadable). With
 * [cipher], `apiKeySealed` wins and opens via [SecretEnvelope]; a plaintext
 * `apiKey` is read only as the migration source. Pure.
 */
fun decisionConfigFromJson(raw: String?, cipher: KeyCipher? = null): StoredDecisionConfig {
    if (raw.isNullOrBlank()) return StoredDecisionConfig()
    return runCatching {
        val o = JSONObject(raw)
        val endpoint = o.optString("endpoint").takeIf { it.isNotBlank() } ?: DecisionConfig.GOOGLE_ENDPOINT
        val model = o.optString("model").takeIf { it.isNotBlank() } ?: DecisionConfig.GOOGLE_MODEL
        val protocol = runCatching { DecisionProtocol.valueOf(o.optString("protocol")) }
            .getOrDefault(DecisionConfig.inferredProtocol(endpoint, model))
        val apiKey = when {
            cipher == null -> o.optString("apiKey")
            o.has("apiKeySealed") ->
                runCatching { SecretEnvelope.openText(cipher, o.optString("apiKeySealed")) }.getOrNull().orEmpty()
            else -> o.optString("apiKey") // legacy plaintext, read once for migration
        }
        StoredDecisionConfig(
            enabled = o.optBoolean("enabled", false),
            endpoint = endpoint,
            model = model,
            protocol = protocol,
            apiKey = apiKey,
        )
    }.getOrDefault(StoredDecisionConfig())
}

/** True when [raw] still carries the pre-P236 plaintext `apiKey` field. Pure. */
fun hasLegacyDecisionApiKey(raw: String?): Boolean = !raw.isNullOrBlank() && runCatching {
    JSONObject(raw).has("apiKey")
}.getOrDefault(false)

/**
 * Persisted decision-model settings (SharedPreferences, sealed key) and the
 * real core builder: [GoogleDecisionModel] for the Google protocol,
 * [SystemOneDecisionModel] otherwise. [build] returns null whenever the
 * setting cannot be used — see [problem] for the human reason — never a
 * client pointed at an invented endpoint.
 */
object DecisionModelStore {
    private const val PREFS = "shiina_decision_model"
    private const val KEY_CONFIG = "decision_json"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    fun load(context: Context): StoredDecisionConfig {
        val raw = prefs(context).getString(KEY_CONFIG, null) ?: return StoredDecisionConfig()
        val config = runCatching { decisionConfigFromJson(raw, cipher()) }.getOrDefault(StoredDecisionConfig())
        if (hasLegacyDecisionApiKey(raw)) migrateToSealed(context, config)
        return config
    }

    /** One-time P236 migration: rewrite a legacy-plaintext document sealed, via commit. */
    private fun migrateToSealed(context: Context, config: StoredDecisionConfig) {
        runCatching { decisionConfigToJson(config, cipher()) }.getOrNull()?.let { sealed ->
            prefs(context).edit().putString(KEY_CONFIG, sealed).commit()
        }
    }

    /** Returns false — writing nothing — when the key cannot be sealed. */
    fun save(context: Context, config: StoredDecisionConfig): Boolean {
        val sealed = runCatching { decisionConfigToJson(config, cipher()) }.getOrNull() ?: return false
        prefs(context).edit().putString(KEY_CONFIG, sealed).apply()
        return true
    }

    /** Why this setting cannot build a client, or null when it can. Pure. */
    fun problem(config: StoredDecisionConfig): String? = when {
        !config.enabled -> "Decision model is off."
        config.apiKey.isBlank() -> "Add the decision-model API key."
        config.model.isBlank() -> "Enter the decision model id."
        !DecisionConfig.isValidEndpoint(config.endpoint) ->
            "Endpoint must be an https address (http only on this device)."
        else -> null
    }

    /** The core client for [config], or null when [problem] names a reason not to. */
    fun build(config: StoredDecisionConfig, http: OkHttpClient): DecisionModel? {
        if (problem(config) != null) return null
        val raw = runCatching {
            when (config.protocol) {
                DecisionProtocol.Google -> GoogleDecisionModel(config.endpoint, config.apiKey, config.model, http)
                DecisionProtocol.SystemOne -> SystemOneDecisionModel(config.endpoint, config.apiKey, config.model, http)
            }
        }.getOrNull() ?: return null
        // P4: decision prompts carry the model's own ids/values (route keys,
        // knowledge ids); wrap so string values are identifier-rendered
        // before sending, exactly like Shiina's factory (core PageValues).
        return com.example.shiina.core.miniapp.PageValues.rendering(raw)
    }

    fun build(context: Context, http: OkHttpClient): DecisionModel? = build(load(context), http)
}
