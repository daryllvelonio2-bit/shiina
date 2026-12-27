package com.example.shiina.settings2

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.speech.SpeechRecognizer
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.companion.CompanionPrefs
import com.example.shiina.core.model.KeyPoolManager
import com.example.shiina.core.model.ModelGroup
import com.example.shiina.core.model.ModelRole
import com.example.shiina.core.model.chatgpt.SignInException
import com.example.shiina.core.model.decision.DecisionConfig
import com.example.shiina.core.model.decision.DecisionProtocol
import com.example.shiina.core.model.oauth.AccountSignInException
import com.example.shiina.settings.AccountModelPick
import com.example.shiina.settings.AccountStore
import com.example.shiina.settings.DecisionModelStore
import com.example.shiina.settings.DeviceExtras
import com.example.shiina.settings.Feature
import com.example.shiina.settings.KeyPoolKeys
import com.example.shiina.settings.FallbackChainBuilder
import com.example.shiina.settings.LatencyBenchmark
import com.example.shiina.settings.ModelGroupStore
import com.example.shiina.settings.ProviderModelFactory
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.settings.StoredDecisionConfig
import com.example.shiina.settings.StoredProvider
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.SecretField
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ShiinaTextField
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P228 — model sub-pages parity root (Shiina `ModelSubPage`).
 *
 * Real today, all read from the persisted stores: Providers list + per-provider
 * detail (P42/P41: editable base URL, kind, the sealed key pool — masked
 * per-key rows, add/remove persisted through `ProviderStore.save`,
 * rejected-key state and reactivation from the core `KeyPoolManager` —
 * models, role badges, rename and delete; the primary key itself is
 * still editable in the host Add-provider form), AllModels, Roles
 * (main/vision/light/image/video/speech/decision
 * picks), Fallbacks
 * (the derived `ProviderStore.fallbackChain`), Groups (`ModelGroupStore`;
 * members resolve as `provider/model`), Decision (P38: the real
 * `DecisionModelStore` setting for the core decision clients) and Accounts
 * (P37: `AccountStore` rows plus the real core sign-in flows — xAI
 * device-code, ChatGPT/OpenRouter loopback). Nothing here invents state:
 * a section with no saved data says so plainly. [onAddProvider] opens the
 * host vendor flow; null = disabled with reason. Checklist #48: this is the
 * one Providers list home (the former simple `ProvidersPage` is gone) —
 * speech row first under its group header, chat providers below, each row's
 * Detail the edit entry, and provider removal behind the one confirm.
 */
@Composable
fun ModelsParityRoot(
    onBack: () -> Unit,
    onAddProvider: (() -> Unit)? = null,
    /** Checklist #48: the "This phone · free" speech row opens the voice catalogue. */
    onPlaceholder: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()

    var providersVersion by remember { mutableStateOf(0) }
    val providers = remember(context, providersVersion) { ProviderStore.load(context) }
    val mainModel = remember(context, providersVersion) { ProviderStore.loadMainModel(context) }
    val fallbackChain = remember(context, providersVersion) { ProviderStore.fallbackChain(context) }
    var groupsVersion by remember { mutableStateOf(0) }
    val groups = remember(context, groupsVersion) { ModelGroupStore.load(context) }
    val accounts = remember(context, providersVersion) { AccountStore.load(context) }
    // P41: upstream-rejected keys per provider name, live from the core pool.
    val poolRejected by KeyPoolManager.shared.rejected.collectAsState()
    val vision = remember(context) { SettingsPrefs.getVisionChoice(context) }
    val light = remember(context) { SettingsPrefs.getLightModel(context) }
    val imageModel = remember(context) { SettingsPrefs.getImageModel(context) }
    val videoModel = remember(context) { SettingsPrefs.getVideoModel(context) }
    var ttsPick by remember(context, providersVersion) { mutableStateOf(SettingsPrefs.getTtsModel(context)) }

    var selectedProvider by remember { mutableStateOf<String?>(null) }
    // IMP-193: smart chain builder state. Candidates are honest saved picks;
    // results carry measured TTFT, real reported usage and (only where a
    // tariff priced the probe) an estimated cost. Failures stay flagged.
    var latencyBusy by remember { mutableStateOf(false) }
    var latencyResults by remember { mutableStateOf<List<FallbackChainBuilder.Measured>>(emptyList()) }
    var latencyNote by remember { mutableStateOf<String?>(null) }
    // IMP-193: per-group bench results live beside the bench so reordering
    // a group reads its own measurements, never a stale global run.
    var groupLatencyBusyId by remember { mutableStateOf<String?>(null) }
    var groupLatencyResults by remember { mutableStateOf<Map<String, List<FallbackChainBuilder.Measured>>>(emptyMap()) }
    var groupLatencyNote by remember { mutableStateOf<String?>(null) }
    var chainMode by remember { mutableStateOf(FallbackChainBuilder.ChainMode.Balanced) }
    var chainOrder by remember { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    fun runLatency(picks: List<Pair<StoredProvider, String>>) {
        if (latencyBusy || picks.isEmpty()) return
        latencyBusy = true
        latencyNote = null
        scope.launch {
            try {
                val results = withContext(Dispatchers.IO) {
                    val tariffs = picks.mapNotNull { (p, _) ->
                        ProviderModelFactory.costTariffFor(p)?.let { p.name to it }
                    }.toMap()
                    val tables = if (tariffs.isEmpty()) emptyMap() else LatencyBenchmark.priceTablesFor(
                        picks = picks,
                        tariffs = tariffs,
                    ) { tariff ->
                        tariff.source(ProviderModelFactory.httpClient()).table()
                    }
                    LatencyBenchmark.measureAll(picks, tariffs = tariffs, priceTables = tables)
                }
                latencyResults = results
                chainOrder = FallbackChainBuilder.suggestOrder(results, chainMode)
                    .filter { it.ok }
                    .map { it.provider.name to it.model }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A price-table fetch or probe build blew up: say so and
                // leave no half-results. The finally still clears busy so
                // Test latency can never stick "Testing…" forever.
                latencyNote = "Latency test failed before any answer: ${e.javaClass.simpleName}. ${e.message?.take(200).orEmpty()}"
            } finally {
                latencyBusy = false
            }
        }
    }
    fun moveChainAt(from: Int, to: Int) {
        if (from !in chainOrder.indices || to !in chainOrder.indices) return
        chainOrder = chainOrder.toMutableList().apply {
            val item = removeAt(from)
            add(to, item)
        }
    }
    fun rebuildChainFromResults() {
        val byKey = latencyResults.associateBy { it.provider.name to it.model }
        chainOrder = FallbackChainBuilder.suggestOrder(latencyResults, chainMode)
            .filter { it.ok }
            .map { it.provider.name to it.model }
            .plus(
                latencyResults.filter { byKey[it.provider.name to it.model]?.ok != true }
                    .map { it.provider.name to it.model },
            )
            .distinct()
    }
    fun saveBuiltChain() {
        val byKey = latencyResults.associateBy { it.provider.name to it.model }
        val ordered = chainOrder.mapNotNull { byKey[it] }
        val enabled = ordered.filter { it.ok }
        if (enabled.isEmpty()) {
            latencyNote = "Nothing to save: no measured candidate answered."
            return
        }
        val orderedKeys = chainOrder.toSet()
        val group = groupFromChainOrder(
            id = "auto-fallback",
            name = "Auto fallback (${chainMode.label})",
            ordered = ordered,
            rest = latencyResults.filter { (it.provider.name to it.model) !in orderedKeys },
        )
        ModelGroupStore.save(context, group)
        groupsVersion++
        latencyNote = "Saved group “Auto fallback (${chainMode.label})”: ${enabled.size} measured candidate(s) enabled in chain order; failures disabled."
    }
    // IMP-193: bench a saved group and re-order it in place from its own
    // measurements. Only answered members stay enabled, and the stored
    // group is re-read right before saving so a member toggled meanwhile
    // is not silently un-done.
    fun runGroupLatency(group: ModelGroup) {
        if (groupLatencyBusyId != null || latencyBusy) return
        val picks = FallbackChainBuilder.picksForGroup(group, providers)
        if (picks.isEmpty()) {
            groupLatencyNote = "No saved member of “${group.name.ifBlank { group.id }}” can be tested."
            return
        }
        groupLatencyBusyId = group.id
        groupLatencyNote = null
        scope.launch {
            try {
                val results = withContext(Dispatchers.IO) {
                    val tariffs = picks.mapNotNull { (p, _) ->
                        ProviderModelFactory.costTariffFor(p)?.let { p.name to it }
                    }.toMap()
                    val tables = if (tariffs.isEmpty()) emptyMap() else LatencyBenchmark.priceTablesFor(
                        picks = picks,
                        tariffs = tariffs,
                    ) { tariff ->
                        tariff.source(ProviderModelFactory.httpClient()).table()
                    }
                    LatencyBenchmark.measureAll(picks, tariffs = tariffs, priceTables = tables)
                }
                groupLatencyResults = groupLatencyResults + (group.id to results)
                val current = ModelGroupStore.load(context).firstOrNull { it.id == group.id } ?: group
                val reordered = FallbackChainBuilder.reorderGroup(current, results, chainMode, providers)
                ModelGroupStore.save(context, reordered)
                groupsVersion++
                val answered = results.count { it.ok }
                groupLatencyNote = if (answered == 0) {
                    "“${group.name.ifBlank { group.id }}” tested: no member answered, so every measured member is now disabled."
                } else {
                    "“${group.name.ifBlank { group.id }}” reordered: $answered of ${results.size} member(s) answered and lead the group in ${chainMode.label.lowercase()} order."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                groupLatencyNote = "“${group.name.ifBlank { group.id }}” test did not finish: ${e.javaClass.simpleName}. ${e.message?.take(200).orEmpty()}"
            } finally {
                groupLatencyBusyId = null
            }
        }
    }
    // Checklist #48: provider removal kept its confirm (the former
    // ProvidersPage dialog, verbatim) instead of deleting on first tap.
    var pendingDelete by remember { mutableStateOf<StoredProvider?>(null) }
    fun removeProvider(provider: StoredProvider) {
        ProviderStore.delete(context, provider.name)
        // P41: drop the deleted provider's pool registration.
        KeyPoolManager.shared.register(provider.name, emptyList<String>())
        // A main model the removed provider owned is cleared too (former
        // ProvidersPage.remove), never left pointing at a deleted model list.
        if (mainModel != null && mainModel in provider.models) {
            ProviderStore.saveMainModel(context, null)
        }
        if (selectedProvider == provider.name) selectedProvider = null
        providersVersion++
    }
    var renameText by remember(selectedProvider) {
        mutableStateOf(providers.firstOrNull { it.name == selectedProvider }?.name.orEmpty())
    }
    var baseUrlText by remember(selectedProvider) {
        mutableStateOf(providers.firstOrNull { it.name == selectedProvider }?.baseUrl.orEmpty())
    }
    var newPoolKey by remember(selectedProvider) { mutableStateOf("") }

    val storedDecision = remember(context) { DecisionModelStore.load(context) }
    var decisionEnabled by remember { mutableStateOf(storedDecision.enabled) }
    var decisionProtocol by remember { mutableStateOf(storedDecision.protocol) }
    var decisionEndpoint by remember { mutableStateOf(storedDecision.endpoint) }
    var decisionModel by remember { mutableStateOf(storedDecision.model) }
    var decisionKey by remember { mutableStateOf(storedDecision.apiKey) }
    var decisionNote by remember { mutableStateOf<String?>(null) }
    val decisionNow = StoredDecisionConfig(
        enabled = decisionEnabled,
        endpoint = decisionEndpoint,
        model = decisionModel,
        protocol = decisionProtocol,
        apiKey = decisionKey,
    )

    var accountBusy by remember { mutableStateOf(false) }
    var accountStatus by remember { mutableStateOf<String?>(null) }
    var accountPicksVersion by remember { mutableStateOf(0) }
    fun openBrowser(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
    fun signIn(kind: String, run: suspend (onChallenge: (String) -> Unit) -> String) {
        if (accountBusy) return
        accountBusy = true
        accountStatus = "Starting $kind sign-in…"
        scope.launch {
            try {
                val done = withContext(Dispatchers.IO) {
                    run { message -> accountStatus = message }
                }
                providersVersion++
                accountStatus = done
            } catch (e: CancellationException) {
                throw e
            } catch (e: AccountSignInException) {
                accountStatus = "$kind sign-in failed: ${e.reason.name}"
            } catch (e: SignInException) {
                accountStatus = "$kind sign-in failed: ${e.reason.name}"
            } catch (e: Exception) {
                accountStatus = "$kind sign-in failed: ${e.javaClass.simpleName}"
            } finally {
                accountBusy = false
            }
        }
    }

    // P41: keep the shared in-memory pool in step with the saved pool, so
    // the detail rows never show a registration the saved keys no longer
    // back (the factory also re-registers on every build). A pool under
    // two keys is not registered — one key keeps the fixed-key behaviour.
    fun syncKeyPool(providerName: String, keys: List<String>) {
        KeyPoolManager.shared.register(
            providerName,
            if (keys.size >= 2) keys else emptyList<String>(),
        )
    }

    var expanded by remember { mutableStateOf(setOf("Providers", "Roles")) }
    fun toggle(section: String) {
        expanded = if (section in expanded) expanded - section else expanded + section
    }

    PlainPage(title = "Models", onBack = onBack) {
        // Checklist #48: the former ProvidersPage's speech row, first in the
        // one Providers list, under its own group header (chat providers and
        // speech no longer share one undifferentiated row meaning).
        val (listenLabel, speakLabel) = remember(context) {
            val listen = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrNull()
            } else {
                null
            }
            val engines = DeviceExtras.ttsEngines(context)
            val listenText = when (listen) {
                true -> "Listen (on-device)"
                false -> "Listen (network needed)"
                null -> "Listen (unknown on this Android version)"
            }
            val speakText = when {
                engines.isEmpty() -> "No speech engine"
                engines.size == 1 -> "Speak · 1 engine"
                else -> "Speak · ${engines.size} engines"
            }
            listenText to speakText
        }
        GroupLabel("Speech")
        GroupCard {
            ListRow("This phone · free", subtitle = "Can do: $listenLabel · $speakLabel", icon = ShiinaIcons.Phone, first = true) { onPlaceholder(Feature.VOICE) }
        }
        GroupLabel("Chat providers")
        ParitySection("Providers", "Providers" in expanded, { toggle("Providers") }) {
            if (providers.isEmpty()) {
                ListRow(
                    "No providers yet",
                    subtitle = "Add one below; saved providers appear here.",
                    first = true, chevron = false,
                )
            } else {
                providers.forEachIndexed { idx, provider ->
                    val isMain = mainModel != null && mainModel in provider.models
                    ListRow(
                        title = com.example.shiina.settings.FreeProvider.displayName(provider.name),
                        subtitle = listOfNotNull(
                            ProviderModelFactory.kindOf(provider).takeIf { it.isNotBlank() },
                            provider.baseUrl.takeIf { it.isNotBlank() },
                            "${provider.models.size} models",
                            KeyPoolKeys.of(provider).size.takeIf { it > 1 }?.let { "$it saved keys" },
                            if (isMain) "holds the main model" else null,
                        ).joinToString(" · "),
                        first = idx == 0,
                        value = if (selectedProvider == provider.name) "Hide" else "Detail",
                    ) {
                        selectedProvider = if (selectedProvider == provider.name) null else provider.name
                    }
                    if (selectedProvider == provider.name) {
                        // Dedupe (#48 followup): the collapsed row above already
                        // carries kind · base URL in its subtitle; the Detail
                        // shows them once as the editable Base URL field below
                        // instead of repeating two read-only rows here.
                        // P41 key pool: every saved key sealed, shown only
                        // masked (CompanionPrefs.masked); per-key rejected
                        // state and usable counts read live from the shared
                        // core pool (its ledger() is the write side, used by
                        // the factory — status reads are keyCount /
                        // activeKeyCount / rejected). Add/remove persist
                        // through the same ProviderStore.save path as the
                        // rename/base-URL saves below.
                        val poolKeys = KeyPoolKeys.of(provider)
                        val rejectedKeys = poolRejected[provider.name].orEmpty()
                        val poolRegistered = KeyPoolManager.shared.keyCount(provider.name)
                        ListRow(
                            "Keys",
                            subtitle = "Sealed on this device; only masked forms are shown.",
                            value = "${poolKeys.size} saved",
                            chevron = false,
                        )
                        if (poolKeys.size > 1) {
                            ListRow(
                                "Key pool",
                                subtitle = when {
                                    poolRegistered == 0 ->
                                        "Rotation starts on its first chat build."
                                    rejectedKeys.isNotEmpty() ->
                                        "${rejectedKeys.size} rejected by the upstream."
                                    else ->
                                        "Rejected or rate-limited keys rotate out automatically."
                                },
                                value = if (poolRegistered == 0) {
                                    "Not started"
                                } else {
                                    "${KeyPoolManager.shared.activeKeyCount(provider.name)} usable"
                                },
                                chevron = false,
                            )
                            if (rejectedKeys.isNotEmpty()) {
                                ListRow("Reactivate rejected keys", chevron = false) {
                                    KeyPoolManager.shared.reactivate(provider.name)
                                }
                            }
                        }
                        poolKeys.forEachIndexed { keyIdx, poolKey ->
                            val rejected = poolKey in rejectedKeys
                            ListRow(
                                "Key ${keyIdx + 1}",
                                subtitle = CompanionPrefs.masked(poolKey),
                                value = when {
                                    rejected -> "Rejected"
                                    poolKeys.size == 1 -> "Primary"
                                    poolRegistered == 0 -> "Saved"
                                    else -> "In rotation"
                                },
                                valueTone = if (rejected) ValueTone.Bad else ValueTone.Plain,
                                chevron = false,
                            )
                            if (poolKeys.size > 1) {
                                ListRow(
                                    "Remove key ${keyIdx + 1}",
                                    subtitle = CompanionPrefs.masked(poolKey),
                                    danger = true, chevron = false,
                                ) {
                                    val next = KeyPoolKeys.withRemoved(poolKeys, poolKey)
                                    ProviderStore.save(
                                        context,
                                        provider.copy(
                                            apiKey = KeyPoolKeys.primaryOf(next),
                                            apiKeys = next,
                                        ),
                                    )
                                    syncKeyPool(provider.name, next)
                                    providersVersion++
                                }
                            }
                        }
                        // IMP-112: pooled keys are secrets — mask the input.
                        SecretField("Add pooled key", newPoolKey, { newPoolKey = it })
                        ShiinaButton(
                            "Add key to pool",
                            onClick = {
                                val next = KeyPoolKeys.withAdded(poolKeys, newPoolKey)
                                if (next != poolKeys) {
                                    ProviderStore.save(
                                        context,
                                        provider.copy(
                                            apiKey = KeyPoolKeys.primaryOf(next),
                                            apiKeys = next,
                                        ),
                                    )
                                    syncKeyPool(provider.name, next)
                                    newPoolKey = ""
                                    providersVersion++
                                }
                            },
                            enabled = newPoolKey.trim().isNotBlank() && newPoolKey.trim() !in poolKeys,
                            large = false,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        val rolesHeld = listOfNotNull(
                            if (isMain) "Main" else null,
                            if (vision != null && vision in provider.models) "Vision" else null,
                            if (SettingsPrefs.getDecisionModel(context)?.let { it in provider.models } == true) "Decision" else null,
                            if (light != null && light in provider.models) "Light" else null,
                        ).joinToString(" · ").ifBlank { "—" }
                        ListRow("Roles", value = rolesHeld, chevron = false)
                        provider.models.forEach { model ->
                            ListRow(model, subtitle = com.example.shiina.settings.FreeProvider.tag(provider), chevron = false)
                        }
                        // IMP-193: probe just this provider's available models;
                        // per-model TTFT and failures land in Fallbacks below.
                        val providerPicks = remember(provider.name, provider.models, providersVersion) {
                            FallbackChainBuilder.availablePicks(
                                FallbackChainBuilder.candidates(listOf(provider)),
                            )
                        }
                        ShiinaButton(
                            text = when {
                                latencyBusy -> "Testing latency…"
                                providerPicks.isEmpty() -> "No available models to test"
                                else -> "Test latency (${providerPicks.size})"
                            },
                            onClick = { runLatency(providerPicks) },
                            enabled = !latencyBusy && groupLatencyBusyId == null && providerPicks.isNotEmpty(),
                            large = false,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        LabeledField("Rename provider", renameText, provider.name) { renameText = it }
                        ShiinaButton(
                            "Save name",
                            onClick = {
                                val newName = renameText.trim()
                                if (newName.isNotEmpty() && !newName.equals(provider.name, ignoreCase = true)) {
                                    ProviderStore.save(context, provider.copy(name = newName))
                                    ProviderStore.delete(context, provider.name)
                                    // P41: the pool was registered under the old name.
                                    KeyPoolManager.shared.register(provider.name, emptyList<String>())
                                    selectedProvider = newName
                                    providersVersion++
                                }
                            },
                            enabled = renameText.trim().isNotEmpty() &&
                                !renameText.trim().equals(provider.name, ignoreCase = true),
                            large = false,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        LabeledField("Base URL", baseUrlText, ProviderModelFactory.defaultBaseUrlForKind(ProviderModelFactory.kindOf(provider))) { baseUrlText = it }
                        ShiinaButton(
                            "Save base URL",
                            onClick = {
                                ProviderStore.save(context, provider.copy(baseUrl = baseUrlText.trim()))
                                providersVersion++
                            },
                            enabled = baseUrlText.trim() != provider.baseUrl,
                            large = false,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                        ListRow(
                            "Delete provider",
                            subtitle = "Removes its sealed keys and saved models from this device.",
                            danger = true, chevron = false,
                        ) {
                            pendingDelete = provider
                        }
                    }
                }
            }
        }
        ParitySection("All models", "AllModels" in expanded, { toggle("AllModels") }) {
            val allModels = providers.flatMap { provider ->
                provider.models.map { model -> model to com.example.shiina.settings.FreeProvider.tag(provider) }
            }
            if (allModels.isEmpty()) {
                ListRow(
                    "No models saved",
                    subtitle = "Models come from the provider lists you saved.",
                    first = true, chevron = false,
                )
            } else {
                allModels.forEachIndexed { idx, (model, owner) ->
                    ListRow(
                        title = model, subtitle = owner,
                        value = if (model == mainModel) "Main" else null,
                        first = idx == 0, chevron = false,
                    )
                }
            }
        }
        ParitySection("Roles", "Roles" in expanded, { toggle("Roles") }) {
            // M18: with no provider saved there is nothing to pick, so the role rows
            // (main model first) are replaced by the honest "connect one" line —
            // the same rule the onboarding step follows.
            if (providers.isEmpty()) {
                HonestEmptyRow(
                    "No provider yet",
                    "Connect a provider and the main model is picked for you; the other roles stay on the main model until then.",
                )
            }
            ListRow(
                "Main model", value = mainModel ?: "Not set",
                first = providers.isNotEmpty(), chevron = false,
            )
            ListRow("Vision model", value = vision, chevron = false)
            // Decision directly below main/vision, mirroring Models › Model:
            // a provider pick (Settings › Model › Decision model) wins, else
            // the specialized setting below; the Ask/Auto mode rides along.
            ListRow(
                "Decision model",
                value = (
                    SettingsPrefs.getDecisionModel(context)
                        ?: storedDecision.takeIf { it.enabled }?.model
                        ?: "Off"
                    ) + " · " + SettingsPrefs.getApprovalMode(context),
                chevron = false,
            )
            ListRow("Light model", value = light ?: "Use main model", chevron = false)
            ListRow("Image model", value = imageModel ?: "—", chevron = false)
            ListRow("Video model", value = videoModel ?: "—", chevron = false)
            ListRow("Speech (TTS) model", value = ttsPick ?: "Not set", chevron = false)
            RadioRow(
                title = "None",
                subtitle = "No dedicated speech pick; the settings TTS port stays unset.",
                selected = ttsPick == null,
                plain = true,
                first = false,
            ) {
                ttsPick = null
                SettingsPrefs.setTtsModel(context, null)
            }
            providers.flatMap { provider ->
                provider.models.filter { it.isNotBlank() }.map { model -> model to com.example.shiina.settings.FreeProvider.tag(provider) }
            }.forEach { (model, owner) ->
                RadioRow(
                    title = model,
                    subtitle = owner,
                    selected = ttsPick == model,
                    plain = true,
                    first = false,
                ) {
                    ttsPick = model
                    SettingsPrefs.setTtsModel(context, model)
                }
            }
        }
        ParitySection("Fallbacks", "Fallbacks" in expanded, { toggle("Fallbacks") }) {
            ChainBuilderSection(
                providers = providers,
                chainMode = chainMode,
                onModeChange = { mode ->
                    chainMode = mode
                    if (latencyResults.isNotEmpty()) rebuildChainFromResults()
                },
                latencyBusy = latencyBusy,
                latencyResults = latencyResults,
                chainOrder = chainOrder,
                latencyNote = latencyNote,
                onBenchmark = { picks -> runLatency(picks) },
                onMove = { from, to -> moveChainAt(from, to) },
                onResort = { rebuildChainFromResults() },
                onSave = { saveBuiltChain() },
            )
            if (fallbackChain.isEmpty()) {
                HonestEmptyRow(
                    "No fallback models",
                    "Every other saved model follows the main pick here, in saved order.",
                )
            } else {
                fallbackChain.forEachIndexed { idx, (provider, model) ->
                    ListRow(model, subtitle = com.example.shiina.settings.FreeProvider.tag(provider), first = idx == 0, chevron = false)
                }
            }
        }
        ParitySection("Groups", "Groups" in expanded, { toggle("Groups") }) {
            if (groups.isEmpty()) {
                HonestEmptyRow(
                    "No model groups stored",
                    "Create one below from your saved models; members resolve as provider/model.",
                )
            } else {
                groups.forEach { group ->
                    ListRow(
                        group.name.ifBlank { group.id },
                        subtitle = "${group.strategy.wire} · sticky ${if (group.sticky) "on" else "off"} · " +
                            "${group.members.count { it.enabled }} enabled members",
                        first = group == groups.first(), chevron = false,
                    )
                    group.members.forEach { member ->
                        ListRow(
                            member.configId,
                            subtitle = "priority ${member.priority}" +
                                (member.reasoningEffort?.let { " · effort $it" } ?: "") +
                                " · tap to " + if (member.enabled) "disable" else "enable",
                            value = if (member.enabled) "On" else "Off",
                            chevron = false,
                        ) {
                            ModelGroupStore.save(
                                context,
                                group.copy(
                                    members = group.members.map {
                                        if (it == member) it.copy(enabled = !it.enabled) else it
                                    },
                                ),
                            )
                            groupsVersion++
                        }
                    }
                    val usableRoles = listOfNotNull(
                        if (ModelGroupStore.usable(group, ModelRole.Main, providers)) "Main" else null,
                        if (ModelGroupStore.usable(group, ModelRole.Vision, providers)) "Vision" else null,
                        if (ModelGroupStore.usable(group, ModelRole.Light, providers)) "Light" else null,
                    ).joinToString(" · ").ifBlank { "None" }
                    ListRow("Usable for", value = usableRoles, chevron = false)
                    // IMP-193: bench this group's members and re-order the
                    // group from the measurements (answered first, failures
                    // disabled). Skipped here when nothing resolves.
                    val groupPicks = remember(group.id, providers) {
                        FallbackChainBuilder.picksForGroup(group, providers)
                    }
                    val groupResults = groupLatencyResults[group.id].orEmpty()
                    if (groupResults.isNotEmpty()) {
                        groupResults.forEachIndexed { resultIdx, measured ->
                            val member = group.members.firstOrNull {
                                FallbackChainBuilder.resolveMember(it.configId, providers) ==
                                    (measured.provider to measured.model)
                            }
                            val ttft = measured.ttftMs
                            ListRow(
                                FallbackChainBuilder.summaryLine(measured),
                                subtitle = listOfNotNull(
                                    usageSummary(measured),
                                    member?.let { "now ${if (it.enabled) "enabled" else "disabled"} at priority ${it.priority}" },
                                ).joinToString(" · ").ifBlank { null },
                                first = resultIdx == 0,
                                value = when {
                                    ttft != null -> "$ttft ms"
                                    measured.timedOut -> "Timed out"
                                    else -> "Failed"
                                },
                                valueTone = if (measured.ok) ValueTone.Ok else ValueTone.Bad,
                                chevron = false,
                            )
                        }
                    }
                    ShiinaButton(
                        text = when {
                            groupLatencyBusyId == group.id -> "Testing latency…"
                            groupResults.isNotEmpty() -> "Test latency again"
                            else -> "Test latency"
                        },
                        onClick = { runGroupLatency(group) },
                        enabled = groupLatencyBusyId == null && !latencyBusy && groupPicks.isNotEmpty(),
                        large = false,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    if (groupPicks.isEmpty()) {
                        ListRow(
                            "No saved member to test",
                            subtitle = "Group members whose provider/model is no longer saved cannot be probed.",
                            chevron = false,
                        )
                    }
                    ListRow("Delete group", danger = true, chevron = false) {
                        ModelGroupStore.delete(context, group.id)
                        groupLatencyResults = groupLatencyResults - group.id
                        groupsVersion++
                    }
                }
            }
            if (providers.any { it.models.isNotEmpty() }) {
                ShiinaButton(
                    "New group from all saved models",
                    onClick = {
                        val picks = providers.flatMap { provider ->
                            provider.models.filter { it.isNotBlank() }.map { provider to it }
                        }
                        ModelGroupStore.save(
                            context,
                            ModelGroupStore.groupFromPicks(
                                id = "all-saved",
                                name = "All saved models",
                                picks = picks,
                            ),
                        )
                        groupsVersion++
                    },
                    large = false,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            if (groupLatencyNote != null) {
                Text(
                    groupLatencyNote.orEmpty(),
                    style = ShiinaType.Caption,
                    color = c.ink2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        ParitySection("Decision", "Decision" in expanded, { toggle("Decision") }) {
            ListRow(
                "Enabled",
                subtitle = DecisionModelStore.problem(decisionNow)
                    ?: "Ready — endpoint and key are saved.",
                first = true, chevron = false,
                trailing = {
                    ShiinaSwitch(decisionEnabled, onCheckedChange = {
                        decisionEnabled = it
                        decisionNote = null
                    })
                },
            )
            DecisionProtocol.entries.forEach { entry ->
                RadioRow(
                    title = if (entry == DecisionProtocol.Google) "Google" else "SystemOne",
                    subtitle = if (entry == DecisionProtocol.Google) {
                        "Google decision models (gemini-decision-1)."
                    } else {
                        "TypeSafe / OpenRouter / Aliyun SystemOne endpoints."
                    },
                    selected = decisionProtocol == entry,
                    plain = true,
                    first = false,
                ) {
                    if (decisionProtocol != entry) {
                        decisionProtocol = entry
                        decisionNote = null
                        val knownDefaults = setOf(
                            DecisionConfig.GOOGLE_ENDPOINT,
                            DecisionConfig.TYPE_SAFE_ENDPOINT,
                            DecisionConfig.OPEN_ROUTER_ENDPOINT,
                            DecisionConfig.ALIYUN_TOKEN_PLAN_ENDPOINT,
                        )
                        if (decisionEndpoint in knownDefaults) {
                            when (entry) {
                                DecisionProtocol.Google -> {
                                    decisionEndpoint = DecisionConfig.GOOGLE_ENDPOINT
                                    decisionModel = DecisionConfig.GOOGLE_MODEL
                                }
                                DecisionProtocol.SystemOne -> {
                                    decisionEndpoint = DecisionConfig.TYPE_SAFE_ENDPOINT
                                    decisionModel = DecisionConfig.TYPE_SAFE_MODEL
                                }
                            }
                        }
                    }
                }
            }
            LabeledField("Endpoint", decisionEndpoint, DecisionConfig.GOOGLE_ENDPOINT) {
                decisionEndpoint = it
                decisionNote = null
            }
            LabeledField("Model", decisionModel, DecisionConfig.GOOGLE_MODEL) {
                decisionModel = it
                decisionNote = null
            }
            // IMP-112: the decision key is a secret — mask it like WebSearchRoot does.
            SecretField("API key", decisionKey, {
                decisionKey = it
                decisionNote = null
            })
            ShiinaButton(
                "Save decision model",
                onClick = {
                    val ok = DecisionModelStore.save(context, decisionNow)
                    decisionNote = if (ok) {
                        DecisionModelStore.problem(decisionNow) ?: "Saved — decision model ready."
                    } else {
                        "Could not seal the key (keystore unavailable) — nothing was written."
                    }
                },
                large = false,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (decisionNote != null) {
                Text(
                    decisionNote!!, style = ShiinaType.Caption, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        ParitySection("Accounts", "Accounts" in expanded, { toggle("Accounts") }) {
            if (accounts.isEmpty()) {
                ListRow(
                    "No accounts signed in",
                    subtitle = "Sign in below; tokens stay sealed on this device.",
                    first = true, chevron = false,
                )
            } else {
                accounts.forEachIndexed { idx, account ->
                    ListRow(
                        account.label.ifBlank { account.provider },
                        subtitle = account.provider +
                            if (account.signedIn) " · signed in" else " · signed out",
                        value = if (account.signedIn) "Signed in" else "Signed out",
                        first = idx == 0, chevron = false,
                    )
                    if (account.signedIn) {
                        // P37 model pick: candidates come read-only from
                        // the bundled core catalogue at this account's
                        // base URL (AccountModelPick.candidatesFor) —
                        // never invented ids. The pick is a saved
                        // preference; it is consumed when chat asks for
                        // that model (resolveAccountFallback / the loop's
                        // account takeover) and, via resolveAccount's
                        // blank-id fallback, when chat asks for no model
                        // and no saved provider exists — so the label does
                        // not claim it is active on its own. Empty catalogue = an
                        // honest empty state, no pick offered.
                        val candidates = remember(account.provider, account.apiBase) {
                            AccountModelPick.candidatesFor(account)
                        }
                        val pick = remember(account.provider, accountPicksVersion) {
                            AccountModelPick.load(context, account.provider)
                        }
                        ListRow(
                            "Account model",
                            subtitle = if (pick != null) {
                                "Saved pick; used when chat asks for this model."
                            } else {
                                "No pick saved for this account."
                            },
                            value = pick ?: "None",
                            chevron = false,
                        )
                        if (candidates.isEmpty()) {
                            ListRow(
                                "No catalogue models",
                                subtitle = "The bundled model catalogue lists none for this account's address, so nothing can be picked.",
                                chevron = false,
                            )
                        } else {
                            candidates.forEach { model ->
                                RadioRow(
                                    title = model,
                                    subtitle = account.provider,
                                    selected = pick == model,
                                    plain = true,
                                    first = false,
                                ) {
                                    AccountModelPick.save(context, account.provider, model)
                                    accountPicksVersion++
                                }
                            }
                            if (pick != null) {
                                ListRow("Clear account model pick", chevron = false) {
                                    AccountModelPick.clear(context, account.provider)
                                    accountPicksVersion++
                                }
                            }
                        }
                        ListRow("Sign out", danger = true, chevron = false) {
                            AccountModelPick.clear(context, account.provider)
                            AccountStore.signOut(context, account.provider)
                            providersVersion++
                        }
                    }
                }
            }
            ShiinaButton(
                if (accountBusy) "Signing in…" else "Sign in with xAI (device code)",
                onClick = {
                    signIn("xAI") { onChallenge ->
                        val session = AccountStore.signInXai(
                            context,
                            ProviderModelFactory.httpClient(),
                            openBrowser = { openBrowser(it) },
                            onChallenge = { challenge ->
                                onChallenge(
                                    "xAI: open " +
                                        (challenge.verificationUriComplete ?: challenge.verificationUri) +
                                        " and enter code ${challenge.userCode}",
                                )
                            },
                        )
                        "Signed in to xAI (${session.label.ifBlank { session.accountId }})."
                    }
                },
                enabled = !accountBusy,
                large = false,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ShiinaButton(
                if (accountBusy) "Signing in…" else "Sign in with ChatGPT",
                onClick = {
                    signIn("ChatGPT") {
                        val session = AccountStore.signInChatGpt(
                            context,
                            ProviderModelFactory.httpClient(),
                            openBrowser = { openBrowser(it) },
                        )
                        "Signed in to ChatGPT (${session.label})."
                    }
                },
                enabled = !accountBusy,
                large = false,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ShiinaButton(
                if (accountBusy) "Signing in…" else "Sign in with OpenRouter",
                onClick = {
                    signIn("OpenRouter") {
                        AccountStore.signInOpenRouter(
                            context,
                            ProviderModelFactory.httpClient(),
                            openBrowser = { openBrowser(it) },
                        )
                        "OpenRouter key obtained and saved (sealed)."
                    }
                },
                enabled = !accountBusy,
                large = false,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            if (accountStatus != null) {
                Text(
                    accountStatus!!, style = ShiinaType.Caption, color = c.ink2,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        ParitySection("Context & reasoning", "Context" in expanded, { toggle("Context") }) {
            HonestEmptyRow(
                "No per-model context stored",
                "ProviderStore has no context/reasoning setting in this tree, so there is nothing to show.",
            )
        }
        if (onAddProvider != null) {
            GroupCard {
                ListRow("+ Add provider", first = true) { onAddProvider() }
            }
        } else {
            Text(
                "Add provider — not wired in this host. The host opens the vendor form through this callback.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            GroupCard {
                ListRow("+ Add provider", first = true, enabled = false, chevron = false)
            }
        }
        Text(
            "Provider keys are edited in the Add provider form or the key pool in a provider's detail; " +
                "this page also handles base-URL edits, rename and delete. Account tokens and the decision key stay sealed on device.",
            style = ShiinaType.Caption, color = c.ink3,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }

    // Checklist #48: the former ProvidersPage remove confirm, verbatim —
    // removal of sealed keys keeps an explicit confirm before anything is
    // deleted; confirming runs the one remove path above.
    val target = pendingDelete
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(com.example.shiina.settings.FreeProvider.displayName(target.name), style = ShiinaType.BodyStrong, color = c.ink) },
            text = {
                Column {
                    Text("Can do: ${ProviderModelFactory.canDoFor(target)}", style = ShiinaType.Caption, color = c.ink3)
                    Text("${target.models.size} models saved", style = ShiinaType.Caption, color = c.ink3)
                    if (target.baseUrl.isNotBlank()) {
                        Text(target.baseUrl, style = ShiinaType.Caption, color = c.ink3)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Removing it deletes the saved key and its model list from this phone.",
                        style = ShiinaType.Caption, color = c.ink2,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { removeProvider(target); pendingDelete = null }) {
                    Text("Remove", color = c.bad)
                }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Close", color = c.ink) } },
        )
    }
}

private fun groupFromChainOrder(
    id: String,
    name: String,
    ordered: List<FallbackChainBuilder.Measured>,
    rest: List<FallbackChainBuilder.Measured>,
): com.example.shiina.core.model.ModelGroup {
    val all = ordered + rest
    val costRanks = FallbackChainBuilder.costRanksOf(all)
    return com.example.shiina.core.model.ModelGroup(
        id = id,
        name = name,
        strategy = com.example.shiina.core.model.GroupStrategy.Failover,
        members = all.mapIndexed { index, m ->
            com.example.shiina.core.model.GroupMember(
                configId = ModelGroupStore.memberKeyOf(m.provider, m.model),
                priority = index,
                enabled = m.ok,
                costRank = costRanks[m.provider.name to m.model],
            )
        },
        sticky = true,
    )
}

@Composable
private fun ChainBuilderSection(
    providers: List<StoredProvider>,
    chainMode: FallbackChainBuilder.ChainMode,
    onModeChange: (FallbackChainBuilder.ChainMode) -> Unit,
    latencyBusy: Boolean,
    latencyResults: List<FallbackChainBuilder.Measured>,
    chainOrder: List<Pair<String, String>>,
    latencyNote: String?,
    onBenchmark: (List<Pair<StoredProvider, String>>) -> Unit,
    onMove: (Int, Int) -> Unit,
    onResort: () -> Unit,
    onSave: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val candidates = remember(providers) { FallbackChainBuilder.candidates(providers) }
    val picks = remember(candidates) { FallbackChainBuilder.availablePicks(candidates) }
    val byKey = remember(latencyResults) { latencyResults.associateBy { it.provider.name to it.model } }

    Text(
        "Build an ordered fallback chain from saved models. Only rows with a key (or the free/local route) can be tested; the rest stay listed with the reason. The test sends one tiny probe per candidate and reports its real first-token time, the usage the provider reported, and — only where Shiina has a real price table for that provider — an estimated probe cost. Free and on-device routes report zero. Any other provider shows no cost rather than an invented one.",
        style = ShiinaType.Caption,
        color = c.ink2,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )

    if (candidates.isEmpty()) {
        ListRow(
            "No saved models",
            subtitle = "Add a provider first; nothing here is guessed.",
            first = true,
            chevron = false,
        )
    } else {
        GroupLabel("Candidates")
        GroupCard {
            candidates.forEachIndexed { idx, candidate ->
                val reason = candidate.excludedReason
                ListRow(
                    candidate.model.ifBlank { "(blank model name)" },
                    subtitle = buildString {
                        append(com.example.shiina.settings.FreeProvider.tag(candidate.provider))
                        if (!candidate.available) append(" · excluded: $reason")
                    },
                    first = idx == 0,
                    value = if (candidate.available) "Available" else "Excluded",
                    valueTone = if (candidate.available) ValueTone.Ok else ValueTone.Warn,
                    chevron = false,
                )
            }
        }
    }

    GroupLabel("Ordering")
    GroupCard {
        FallbackChainBuilder.ChainMode.entries.forEachIndexed { idx, mode ->
            RadioRow(
                title = mode.label,
                subtitle = when (mode) {
                    FallbackChainBuilder.ChainMode.FastestFirst -> "Lowest measured TTFT first; failures last."
                    FallbackChainBuilder.ChainMode.CheapestFirst -> "Lowest priced probe cost first where a real price exists; unknown-cost candidates after priced ones."
                    FallbackChainBuilder.ChainMode.Balanced -> "Scores measured latency with priced cost when available."
                },
                selected = chainMode == mode,
                plain = true,
                first = idx == 0,
            ) {
                onModeChange(mode)
            }
        }
    }

    ShiinaButton(
        text = when {
            latencyBusy -> "Testing latency and cost…"
            picks.isEmpty() -> "No available candidates to test"
            else -> "Test latency & cost (${picks.size})"
        },
        onClick = { onBenchmark(picks) },
        enabled = !latencyBusy && picks.isNotEmpty(),
        large = false,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )

    if (latencyResults.isNotEmpty()) {
        GroupLabel("Measured results")
        GroupCard {
            latencyResults.forEachIndexed { idx, measured ->
                ListRow(
                    FallbackChainBuilder.summaryLine(measured),
                    subtitle = usageSummary(measured),
                    first = idx == 0,
                    value = when {
                        !measured.ok && measured.timedOut -> "Timed out"
                        !measured.ok -> "Failed"
                        measured.costEstimate != null -> "Answered"
                        else -> "Answered · cost unknown"
                    },
                    valueTone = if (measured.ok) ValueTone.Ok else ValueTone.Bad,
                    chevron = false,
                )
            }
        }

        if (chainOrder.isNotEmpty()) {
            GroupLabel("Chain order")
            GroupCard(
                note = "Save writes this exact order as group priorities. Failed candidates stay disabled at the end; manual moves are kept until you tap Re-sort.",
            ) {
                chainOrder.forEachIndexed { idx, key ->
                    val measured = byKey[key]
                    ChainRow(
                        index = idx,
                        title = measured?.let { FallbackChainBuilder.summaryLine(it) } ?: key.second,
                        subtitle = measured?.let { usageSummary(it) }
                            ?: com.example.shiina.settings.FreeProvider.tag(
                                providers.firstOrNull { it.name == key.first }
                                    ?: StoredProvider(key.first, "", "", emptyList()),
                            ),
                        canMoveUp = idx > 0,
                        canMoveDown = idx < chainOrder.lastIndex,
                        onMoveUp = { onMove(idx, idx - 1) },
                        onMoveDown = { onMove(idx, idx + 1) },
                    )
                }
            }

            ShiinaButton(
                "Re-sort by ${chainMode.label}",
                onClick = onResort,
                enabled = !latencyBusy,
                large = false,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            ShiinaButton(
                "Save fallback chain group",
                onClick = onSave,
                enabled = !latencyBusy && chainOrder.any { byKey[it]?.ok == true },
                large = false,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        } else {
            ListRow(
                "No candidate answered",
                subtitle = "Nothing can be saved as an enabled fallback yet. Fix the flagged key or endpoint, then test again.",
                chevron = false,
            )
        }
    }

    if (latencyNote != null) {
        Text(
            latencyNote,
            style = ShiinaType.Caption,
            color = c.ink2,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun ChainRow(
    index: Int,
    title: String,
    subtitle: String?,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
) {
    val c = LocalShiinaColors.current
    ListRow(
        title = "#${index + 1} · $title",
        subtitle = subtitle,
        first = index == 0,
        chevron = false,
        trailing = {
            IconButton(onClick = onMoveUp, enabled = canMoveUp, modifier = Modifier.size(40.dp)) {
                Icon(
                    ShiinaIcons.ChevronUp,
                    contentDescription = "Move #${index + 1} up",
                    tint = if (canMoveUp) c.ink2 else c.ink3.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onMoveDown, enabled = canMoveDown, modifier = Modifier.size(40.dp)) {
                Icon(
                    ShiinaIcons.ChevronDown,
                    contentDescription = "Move #${index + 1} down",
                    tint = if (canMoveDown) c.ink2 else c.ink3.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp),
                )
            }
        },
    )
}

private fun usageSummary(measured: FallbackChainBuilder.Measured): String? {
    val parts = mutableListOf<String>()
    if (measured.usageInputTokens != null || measured.usageOutputTokens != null) {
        parts += "usage ${measured.usageInputTokens ?: 0} in · ${measured.usageOutputTokens ?: 0} out tokens"
    }
    FallbackChainBuilder.costText(measured)?.let { parts += it }
    if (measured.ok && measured.costEstimate == null) parts += "cost unknown (no tariff for this provider)"
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun LabeledField(
    label: String,
    value: String,
    placeholder: String,
    onChange: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        ShiinaTextField(
            value = value, onValueChange = onChange, monospace = true,
            placeholder = placeholder,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun HonestEmptyRow(title: String, subtitle: String) {
    ListRow(title, subtitle = subtitle, first = true, chevron = false)
}

@Composable
private fun ParitySection(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable () -> Unit,
) {
    GroupLabel(title)
    GroupCard {
        ListRow(
            title = title,
            value = if (expanded) "Hide" else "Show",
            first = true,
        ) { onToggle() }
        AnimatedVisibility(visible = expanded) { Column(Modifier.fillMaxWidth()) { content() } }
    }
}
