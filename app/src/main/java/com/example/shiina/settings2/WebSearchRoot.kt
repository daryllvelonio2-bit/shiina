package com.example.shiina.settings2

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.shiina.core.search.DeepSeekSearch
import com.example.shiina.core.search.DirectFetch
import com.example.shiina.core.search.ExaSearch
import com.example.shiina.core.search.FallbackFetch
import com.example.shiina.core.search.GoogleGroundingSearch
import com.example.shiina.core.search.JinaSearch
import com.example.shiina.core.search.OllamaFetch
import com.example.shiina.core.search.OllamaSearch
import com.example.shiina.core.search.SearxngSearch
import com.example.shiina.core.search.WebFetch
import com.example.shiina.core.search.WebSearch
import com.example.shiina.core.search.WebSearchProvider
import com.example.shiina.core.search.YouSearch
import com.example.shiina.settings.KeyCipher
import com.example.shiina.settings.KeystoreKeyCipher
import com.example.shiina.settings.DEFAULT_KEY_ALIAS
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.core.secure.SecretEnvelope
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.File

/**
 * P227 WebSearch destination — NEW settings2 root.
 *
 * The provider toggle IS the real persisted choice: [SettingsPrefs.getWebSearch]
 * / `setWebSearch` (values Off / Built-in / Provider, normalised by
 * [com.example.shiina.settings.normalizeWebSearch]) — the same field the
 * existing `Feature.WEB_SEARCH` page edits (`FeaturePages.kt:136-140`), so this
 * root and that page can never disagree. The endpoint field is this page's own
 * persisted value (`filesDir/settings/websearch.json`, org.json): no
 * SettingsPrefs endpoint field exists today (grep: only `webSearch`), so the
 * endpoint lives here and the page says that. "Test" is reachability only — a
 * real HEAD request through the shared proxy-aware client to the endpoint,
 * reporting the HTTP status code or the failure; it never claims results.
 *
 * Mounted 2026-12-16: Feature.WEB_SEARCH routes here (it supersets the old
 * mode-only choice page); ChatLoopRunner builds webSearch/webFetch from
 * [WebSearchStore] (Provider mode only for search, `buildWebFetch` always).
 * Its storage helpers are `internal` so the P240 eval harness can bind them.
 *
 * P49 store: [WebSearchStore] persists the chosen core [WebSearchProvider]
 * (wire name), its endpoint and its API key in the same `websearch.json`
 * document — the key sealed via [SecretEnvelope] / [KeystoreKeyCipher], never
 * plaintext — and builds the real core clients ([WebSearchStore.buildWebSearch]
 * / [WebSearchStore.buildWebFetch]), covering every core provider
 * (Google grounding over a saved Gemini provider, You, Jina, Exa,
 * DeepSeek, SearXNG, Ollama search + Ollama-first fetch). The host passes
 * both into `toolDispatcher` in `chat/ChatLoopRunner.kt`.
 */
internal fun webSearchFile(context: Context): File =
    File(context.applicationContext.filesDir, "settings/websearch.json")

internal fun loadEndpoint(context: Context): String = runCatching {
    val file = webSearchFile(context)
    if (!file.exists()) "" else JSONObject(file.readText()).optString("endpoint")
}.getOrDefault("")

internal fun saveEndpoint(context: Context, endpoint: String) {
    // Merge into the existing document so saving the endpoint alone never
    // drops the stored provider/key fields (P49 store lives in the same file).
    // A legacy plaintext `apiKey` still in that document is sealed in the
    // same write (P236) and the plaintext field removed; if sealing fails
    // nothing is written at all, exactly like WebSearchStore.save.
    runCatching {
        val file = webSearchFile(context)
        file.parentFile?.mkdirs()
        val doc = if (file.exists()) runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject()) else JSONObject()
        if (doc.has("apiKey") && !doc.has("apiKeySealed")) {
            val legacyKey = doc.optString("apiKey")
            val sealedKey = legacyKey.takeIf { it.isNotBlank() }?.let { plain ->
                SecretEnvelope.sealText(KeystoreKeyCipher(DEFAULT_KEY_ALIAS), plain)
            }
            if (legacyKey.isNotBlank() && sealedKey == null) return@runCatching
            doc.remove("apiKey")
            doc.put("apiKeySealed", sealedKey ?: "")
        }
        file.writeText(doc.put("endpoint", endpoint.trim()).toString())
    }
}

/** The persisted web-search choice (P49): core provider wire name, endpoint, API key. */
data class StoredWebSearchConfig(
    val providerWire: String? = null,
    val endpoint: String = "",
    val apiKey: String = "",
)

/** Serializes the config; with [cipher] the key is written only as `apiKeySealed`. Pure. */
internal fun webSearchConfigToJson(config: StoredWebSearchConfig, cipher: KeyCipher?): String {
    val o = JSONObject()
    config.providerWire?.let { o.put("provider", it) }
    o.put("endpoint", config.endpoint)
    if (cipher == null) {
        o.put("apiKey", config.apiKey)
    } else {
        o.put("apiKeySealed", config.apiKey.takeIf { it.isNotBlank() }?.let { SecretEnvelope.sealText(cipher, it) } ?: "")
    }
    return o.toString()
}

/**
 * Parses the config defensively. With [cipher], `apiKeySealed` wins and opens
 * via [SecretEnvelope]; a plaintext `apiKey` is read only as the migration
 * source. Pure.
 */
internal fun webSearchConfigFromJson(raw: String?, cipher: KeyCipher?): StoredWebSearchConfig {
    if (raw.isNullOrBlank()) return StoredWebSearchConfig()
    return runCatching {
        val o = JSONObject(raw)
        val apiKey = when {
            cipher == null -> o.optString("apiKey")
            o.has("apiKeySealed") ->
                runCatching { SecretEnvelope.openText(cipher, o.optString("apiKeySealed")) }.getOrNull().orEmpty()
            else -> o.optString("apiKey") // legacy plaintext, read once for migration
        }
        StoredWebSearchConfig(
            providerWire = WebSearchProvider.of(o.optString("provider"))?.wire,
            endpoint = o.optString("endpoint"),
            apiKey = apiKey,
        )
    }.getOrDefault(StoredWebSearchConfig())
}

/**
 * The P49 web-search store: persists [StoredWebSearchConfig] in
 * `filesDir/settings/websearch.json` (key sealed, fail-closed) and builds the
 * real core clients. Google grounding needs no key of its own — it rides the
 * first saved Gemini provider's key/model, so it is unavailable (null)
 * until such a provider exists.
 */
object WebSearchStore {
    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    fun load(context: Context): StoredWebSearchConfig {
        val file = webSearchFile(context)
        if (!file.exists()) return StoredWebSearchConfig()
        val raw = runCatching { file.readText() }.getOrNull() ?: return StoredWebSearchConfig()
        val config = runCatching { webSearchConfigFromJson(raw, cipher()) }.getOrDefault(StoredWebSearchConfig())
        if (runCatching { JSONObject(raw).has("apiKey") }.getOrDefault(false)) {
            runCatching { webSearchConfigToJson(config, cipher()) }.getOrNull()?.let { sealed ->
                runCatching { file.parentFile?.mkdirs(); file.writeText(sealed) }
            }
        }
        return config
    }

    /** Returns false — writing nothing — when the key cannot be sealed. */
    fun save(context: Context, config: StoredWebSearchConfig): Boolean {
        val sealed = runCatching { webSearchConfigToJson(config, cipher()) }.getOrNull() ?: return false
        return runCatching {
            val file = webSearchFile(context)
            file.parentFile?.mkdirs()
            file.writeText(sealed)
            true
        }.getOrDefault(false)
    }

    /** Why this config cannot search yet, or null when it can. Pure given [groundingAvailable]. */
    fun problemFor(config: StoredWebSearchConfig, groundingAvailable: Boolean): String? {
        val provider = WebSearchProvider.of(config.providerWire) ?: return "No search provider picked."
        return provider.problem(config.endpoint, config.apiKey, groundingAvailable)?.let { problem ->
            when (problem) {
                WebSearchProvider.Problem.Endpoint -> "Enter the SearXNG instance address (http:// or https://)."
                WebSearchProvider.Problem.Key -> "Add the ${provider.name} API key."
                WebSearchProvider.Problem.UnsupportedProvider ->
                    "Google grounding needs a saved Gemini provider with a key and a model."
            }
        }
    }

    fun problem(context: Context): String? =
        problemFor(load(context), googleGroundingPick(context) != null)

    /** The real core search client for the stored config, or null when [problem] names a reason. */
    fun buildWebSearch(context: Context): WebSearch? {
        val config = load(context)
        val provider = WebSearchProvider.of(config.providerWire) ?: return null
        val http = ProviderModelFactory.httpClient()
        return when (provider) {
            WebSearchProvider.Google -> googleGroundingPick(context)?.let { (saved, model) ->
                GoogleGroundingSearch.forGemini(
                    baseUrl = saved.baseUrl.ifBlank { ProviderModelFactory.defaultBaseUrlForKind(ProviderModelFactory.KIND_GEMINI) },
                    apiKey = saved.apiKey,
                    model = model,
                    client = http,
                )
            }
            WebSearchProvider.You -> YouSearch(config.apiKey.ifBlank { null }, http)
            WebSearchProvider.Jina -> if (config.apiKey.isBlank()) null else JinaSearch(config.apiKey, http)
            WebSearchProvider.Exa -> if (config.apiKey.isBlank()) null else ExaSearch(config.apiKey, http)
            WebSearchProvider.DeepSeek -> if (config.apiKey.isBlank()) null else DeepSeekSearch(config.apiKey, http)
            WebSearchProvider.SearXNG -> WebSearch.parseEndpoint(config.endpoint)?.let { SearxngSearch(it, http) }
            WebSearchProvider.Ollama -> if (config.apiKey.isBlank()) null else OllamaSearch(config.apiKey, http)
        }
    }

    /**
     * The fetch client for the stored config: Ollama reads pages through its
     * service first ([FallbackFetch] over [OllamaFetch]/[DirectFetch]);
     * everything else fetches directly, exactly like Shiina's default.
     */
    fun buildWebFetch(context: Context): WebFetch {
        val config = load(context)
        val provider = WebSearchProvider.of(config.providerWire)
        val http = ProviderModelFactory.httpClient()
        return if (provider == WebSearchProvider.Ollama && config.apiKey.isNotBlank()) {
            FallbackFetch(OllamaFetch(config.apiKey, http), DirectFetch(http))
        } else {
            DirectFetch(http)
        }
    }

    /** First saved Gemini-kind provider with a key and at least one model. */
    internal fun googleGroundingPick(context: Context): Pair<com.example.shiina.settings.StoredProvider, String>? =
        ProviderStore.load(context).firstNotNullOfOrNull { saved ->
            if (ProviderModelFactory.kindOf(saved) != ProviderModelFactory.KIND_GEMINI || saved.apiKey.isBlank()) {
                null
            } else {
                saved.models.firstOrNull { it.isNotBlank() }?.let { saved to it }
            }
        }
}

/**
 * Reachability only: returns "HTTP <code>" or a short failure reason. Never
 * throws. Goes through the shared proxy-aware client
 * ([ProviderModelFactory.httpClient], P48) so a configured network proxy is
 * honoured here too, not bypassed by a raw connection.
 */
internal fun probeEndpoint(endpoint: String): String {
    val url = endpoint.trim().toHttpUrlOrNull()
        ?: return "Not a valid URL — enter an http:// or https:// address."
    if (url.scheme != "http" && url.scheme != "https") {
        return "Only http:// and https:// endpoints can be tested."
    }
    return runCatching {
        val request = okhttp3.Request.Builder().url(url).head().build()
        ProviderModelFactory.httpClient().newCall(request).execute().use { response ->
            "Reachable — HTTP ${response.code}"
        }
    }.getOrElse { failure ->
        val message = failure.message?.takeIf { it.isNotBlank() } ?: failure.javaClass.simpleName
        "Not reachable: $message"
    }
}

@Composable
fun WebSearchRoot(onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var provider by remember(context) { mutableStateOf(SettingsPrefs.getWebSearch(context)) }
    var endpoint by remember(context) { mutableStateOf(loadEndpoint(context)) }
    val storedSearch = remember(context) { WebSearchStore.load(context) }
    var searchProvider by remember(context) { mutableStateOf(storedSearch.providerWire) }
    var searchKey by remember(context) { mutableStateOf(storedSearch.apiKey) }
    var savedNote by remember { mutableStateOf<String?>(null) }
    val groundingAvailable = remember(context) { WebSearchStore.googleGroundingPick(context) != null }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var showKey by remember { mutableStateOf(false) }
    val pickedProvider = WebSearchProvider.of(searchProvider)

    PlainPage(title = "Web search", onBack = onBack) {
        GroupLabel("Provider")
        GroupCard {
            listOf("Off", "Built-in", "Provider").forEachIndexed { idx, option ->
                RadioRow(
                    title = option,
                    selected = provider == option,
                    plain = true,
                ) {
                    provider = option
                    SettingsPrefs.setWebSearch(context, option)
                    result = null
                }
            }
        }
        // Checklist #80: the Search-service group (provider radios, its
        // key field and the save below) only applies in Provider mode —
        // ChatLoopRunner builds web_search only then. Off/Built-in show
        // just the mode choice (FooterNote still explains the test).
        // Hiding never clears state: endpoint/searchKey/searchProvider
        // stay in memory and every save writes the same StoredWebSearchConfig.
        if (provider == "Provider") {
            GroupLabel("Endpoint")
            GroupCard {
                // Checklist #80: the endpoint field exists only for the
                // provider that needs one (SearXNG). Every other provider
                // has a fixed address in core; the saved row and the
                // Test button below still work for any saved endpoint.
                if (pickedProvider?.needsEndpoint == true) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text("Endpoint URL", style = ShiinaType.Caption, color = c.ink3)
                        BasicTextField(
                            value = endpoint, onValueChange = { endpoint = it; result = null }, singleLine = true,
                            cursorBrush = SolidColor(c.accent),
                            textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                                .clip(RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 10.dp),
                            decorationBox = { inner ->
                                androidx.compose.foundation.layout.Box {
                                    if (endpoint.isEmpty()) {
                                        Text("https://…", style = ShiinaType.Body, color = c.ink3)
                                    }
                                    inner()
                                }
                            },
                        )
                    }
                }
                ListRow(
                    "Saved endpoint",
                    subtitle = "Stored on this device (filesDir/settings/websearch.json); the provider toggle above is the shared SettingsPrefs choice.",
                    first = false, chevron = false,
                )
            }
            GroupLabel("Search service")
            GroupCard {
                WebSearchProvider.entries.forEachIndexed { idx, entry ->
                    RadioRow(
                        title = entry.name,
                        subtitle = when {
                            entry.needsEndpoint -> "Self-hosted instance — enter its address above; no key."
                            entry == WebSearchProvider.Google -> "Rides your saved Gemini provider key/model."
                            entry == WebSearchProvider.You -> "Key optional (keyless free tier also works)."
                            else -> "Needs an API key, stored sealed on this device."
                        },
                        selected = searchProvider == entry.wire,
                        plain = true,
                    ) {
                        searchProvider = entry.wire
                        savedNote = null
                    }
                }
                // Checklist #80 (+ #51): the key field exists only for
                // providers that take a key (not SearXNG, not Google
                // grounding). Masked by default with a Show/Hide toggle,
                // like the vendor form's API Key field.
                if (pickedProvider?.takesKey == true) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("API key", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.weight(1f))
                            Text(
                                if (showKey) "Hide" else "Show",
                                style = ShiinaType.Caption, color = c.accent,
                                modifier = Modifier.clickable { showKey = !showKey }.padding(4.dp),
                            )
                        }
                        BasicTextField(
                            value = searchKey, onValueChange = { searchKey = it; savedNote = null }, singleLine = true,
                            cursorBrush = SolidColor(c.accent),
                            textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                            visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                                .clip(RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 10.dp),
                            decorationBox = { inner ->
                                androidx.compose.foundation.layout.Box {
                                    if (searchKey.isEmpty()) {
                                        Text("Paste the provider key", style = ShiinaType.Body, color = c.ink3)
                                    }
                                    inner()
                                }
                            },
                        )
                    }
                }
                ListRow(
                    "Saved search service",
                    subtitle = WebSearchStore.problemFor(
                        StoredWebSearchConfig(searchProvider, endpoint, searchKey),
                        groundingAvailable = groundingAvailable,
                    ) ?: "Configured — the key is sealed on this device.",
                    first = false, chevron = false,
                )
            }
            ShiinaButton(
                "Save search service",
                onClick = {
                    val ok = WebSearchStore.save(
                        context,
                        StoredWebSearchConfig(searchProvider, endpoint, searchKey),
                    )
                    savedNote = if (ok) "Saved." else "Could not seal the key (keystore unavailable) — nothing was written."
                },
                enabled = searchProvider != null,
                large = false,
            )
            if (savedNote != null) {
                Text(savedNote!!, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        ShiinaButton(
            if (testing) "Testing…" else "Test endpoint",
            onClick = {
                if (testing || endpoint.isBlank()) return@ShiinaButton
                saveEndpoint(context, endpoint)
                testing = true
                result = null
                scope.launch {
                    val outcome = withContext(Dispatchers.IO) { probeEndpoint(endpoint) }
                    testing = false
                    result = outcome
                }
            },
            enabled = !testing && endpoint.isNotBlank(),
            large = false,
        )
        if (result != null) {
            Text(result!!, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        FooterNote("The test checks reachability only — it never claims search results.")
    }
}
