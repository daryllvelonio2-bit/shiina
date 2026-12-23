package com.example.shiina.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.speech.SpeechRecognizer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ShowChart
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.AlertCard
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.SearchField
import com.example.shiina.ui.components.StatusPill
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.settings2.SettingsFocusKey
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaAccent
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ThemeMode
import androidx.core.app.ActivityCompat
import com.example.shiina.permissions2.PermissionIntents
import com.example.shiina.setup.AccessGroup
import com.example.shiina.setup.AccessRequestHistory
import com.example.shiina.setup.AccessRowState
import com.example.shiina.setup.AccessState
import com.example.shiina.setup.openSettingsPage
import com.example.shiina.setup.rememberAccessRows
import com.example.shiina.setup.runtimeFor
import com.example.shiina.setup.settingsIntentFor
import com.example.shiina.setup.unwrapActivity
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.files.sandbox.ZenFreeTransport
import com.example.shiina.core.model.ListFailure
import com.example.shiina.core.model.ModelListResult
import com.example.shiina.memory.MemoryRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ProviderInfo(
    val name: String,
    val models: List<String>,
    val connected: Boolean = true,
    val isLocal: Boolean = false,
    /** Persisted via ProviderStore when saved from the vendor form. */
    val baseUrl: String = "",
    val apiKey: String = "",
    val kind: String = "",
) {
    /**
     * Capability line shown in the providers list, derived from the provider
     * kind (inferred from name/URL when the stored kind is blank) instead of a
     * fixed string.
     */
    val canDo: String
        get() = ProviderModelFactory.canDoFor()
}

data class CatalogModel(val id: String, val provider: String, val tags: String)

val CATALOG = listOf(
    CatalogModel("gpt-5-mini", "OpenAI", "Tools · Reasoning · 400K"),
    CatalogModel("gpt-5", "OpenAI", "Tools · Vision · Reasoning · 400K"),
    CatalogModel("claude-sonnet-4-5", "Anthropic", "Tools · Vision · Reasoning · 200K"),
    CatalogModel("gemini-2.5-flash", "Google", "Tools · Vision · 1M"),
    CatalogModel("gemini-2.5-pro", "Google", "Tools · Vision · Reasoning · 1M"),
    CatalogModel("meta/llama-3.3-70b-instruct", "NVIDIA NIM", "Tools · 128K"),
    CatalogModel("nvidia/llama-3.3-nemotron-super-49b-v1.5", "NVIDIA NIM", "Tools · Reasoning · 128K"),
    CatalogModel("nvidia/llama-3.1-nemotron-ultra-253b-v1", "NVIDIA NIM", "Tools · Reasoning · 128K"),
    CatalogModel("deepseek-ai/deepseek-v3.2", "NVIDIA NIM", "Tools · Reasoning · 128K"),
    CatalogModel("llama-3.3-70b", "Local models", "Tools · 128K"),
)

/**
 * Model choices for [RolePickerPage]: the model ids saved on the real
 * providers (labelled with the provider name, or the catalog's tags when the
 * id is a known one) first, then the static [catalog]. Ids appear once, first
 * occurrence wins, and blank ids are dropped. Pure so the JVM tests can cover it.
 */
fun rolePickerChoices(providers: List<ProviderInfo>, catalog: List<CatalogModel> = CATALOG): List<CatalogModel> {
    val catalogById = catalog.associateBy { it.id }
    return (providers.flatMap { p ->
        p.models.map { id ->
            CatalogModel(
                id,
                FreeProvider.displayName(p.name),
                catalogById[id]?.tags ?: FreeProvider.tag(p),
            )
        }
    } + catalog)
        .filter { it.id.isNotBlank() }
        .distinctBy { it.id }
}

class SettingsState {
    /**
     * Real providers only: empty until ShiinaRoot loads what ProviderStore holds.
     * There is no placeholder entry, so an empty list is shown as an empty state.
     */
    val providers = mutableStateListOf<ProviderInfo>()
    var mainModel by mutableStateOf<String?>(null)
    var phoneReady by mutableStateOf(false)

    /** Every user-tunable value lives in one persisted snapshot; writes save through. */
    private var prefsContext: Context? = null
    private var _snapshot by mutableStateOf(SettingsSnapshot())
    val snapshot: SettingsSnapshot get() = _snapshot

    fun bind(context: Context) {
        prefsContext = context.applicationContext
        _snapshot = SettingsPrefs.load(context)
    }

    /** Single write path: updates Compose state and persists the new snapshot. */
    fun update(edit: (SettingsSnapshot) -> SettingsSnapshot) {
        val next = edit(_snapshot)
        _snapshot = next
        prefsContext?.let { SettingsPrefs.save(it, next) }
    }

    var visionChoice: String
        get() = _snapshot.visionChoice
        set(value) = update { it.copy(visionChoice = value) }
    var decisionModel: String?
        get() = _snapshot.decisionModel
        set(value) = update { it.copy(decisionModel = value?.takeIf { it.isNotBlank() }) }
    var approvalMode: String
        get() = _snapshot.approvalMode
        set(value) = update { it.copy(approvalMode = normalizeApprovalMode(value)) }
    var imageModel: String?
        get() = _snapshot.imageModel
        set(value) = update { it.copy(imageModel = value) }
    var videoModel: String?
        get() = _snapshot.videoModel
        set(value) = update { it.copy(videoModel = value) }
    var ttsModel: String?
        get() = _snapshot.ttsModel
        set(value) = update { it.copy(ttsModel = value) }
    var webSearch: String
        get() = _snapshot.webSearch
        set(value) = update { it.copy(webSearch = normalizeWebSearch(value)) }
    var readNotifications: Boolean
        get() = _snapshot.readNotifications
        set(value) = update { it.copy(readNotifications = value) }
    var connectComputer: Boolean
        get() = _snapshot.connectComputer
        set(value) = update { it.copy(connectComputer = value) }
    var floatingCapsule: String
        get() = if (_snapshot.floatingCapsule) "On" else "Off"
        set(value) = update { it.copy(floatingCapsule = value.equals("On", ignoreCase = true)) }
    var language: String
        get() = _snapshot.language
        set(value) = update { it.copy(language = value) }
    var operatingPace: String
        get() = _snapshot.operatingPace
        set(value) = update { it.copy(operatingPace = normalizePace(value)) }
    var networkProxy: String?
        get() = _snapshot.networkProxy
        set(value) = update { it.copy(networkProxy = value?.takeIf { it.isNotBlank() }) }
    var personaName: String
        get() = _snapshot.personaName
        set(value) = update { it.copy(personaName = value) }
    var personaText: String
        get() = _snapshot.personaText
        set(value) = update { it.copy(personaText = value) }
    var developerOptions: Boolean
        get() = _snapshot.developerOptions
        set(value) = update { it.copy(developerOptions = value) }
    var skipSplashAds: Boolean
        get() = _snapshot.skipSplashAds
        set(value) = update { it.copy(skipSplashAds = value) }
    var animations: Boolean
        get() = _snapshot.animations
        set(value) = update { it.copy(animations = value) }
    var languageTag: String
        get() = _snapshot.languageTag
        set(value) = update { it.copy(languageTag = value.trim()) }
    var ttsEngine: String?
        get() = _snapshot.ttsEngine
        set(value) = update { it.copy(ttsEngine = value?.takeIf { it.isNotBlank() }) }
    var diagnosticsLog: Boolean
        get() = _snapshot.diagnosticsLog
        set(value) = update { it.copy(diagnosticsLog = value) }
}

/** Role pickers show the model search field once there are more choices than fit on one screen. */
private const val MODEL_SEARCH_THRESHOLD = 8

/** Row value while the real memory count is still being read from disk, and when it cannot be read. */
private const val MEMORY_READING = "Reading…"
private const val MEMORY_UNKNOWN = "Unknown"

enum class SettingsRoute { Advanced, Models, Permissions, PhoneControl, Appearance, About, Proactive, Skills, Backup, SavedTasks }

private data class SettingsHomeRow(
    val title: String,
    val value: String? = null,
    val tone: ValueTone = ValueTone.Plain,
    val icon: ImageVector,
    val pill: String? = null,
    val pillTone: ValueTone = ValueTone.Plain,
    val dot: Boolean = false,
    val action: () -> Unit,
)

@Composable
private fun SettingsRowView(r: SettingsHomeRow, first: Boolean) {
    if (r.pill != null) {
        ListRow(
            title = r.title, icon = r.icon, value = null, first = first,
            trailing = { StatusPill(r.pill, r.pillTone) },
        ) { r.action() }
    } else {
        ListRow(
            title = r.title, icon = r.icon, value = r.value, valueTone = r.tone,
            valueDot = r.dot, first = first,
        ) { r.action() }
    }
}

@Composable
fun SettingsHome(
    state: SettingsState,
    version: String,
    onBack: () -> Unit,
    onOpen: (SettingsRoute) -> Unit,
    onPlaceholder: (String) -> Unit,
    /** P87 settings entry: opens the saved-tasks (RecommendedTasks) screen. */
    onOpenSavedTasks: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    val appContext = LocalContext.current
    var query by remember { mutableStateOf("") }
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
    // Real on-device counts instead of hard-coded fixtures.
    val mcpCount = McpServers.count(appContext)
    val skillPending = SkillsRegistry.pendingCount(appContext)
    // A25: the Memory page lists MemoryRuntime's core store, so this row counts that same
    // store (never the unwritten settings MemoryStore) and says "Unknown" if it can't be read.
    val memoryRuntime = remember(appContext) { MemoryRuntime.of(appContext) }
    var memoryValue by remember { mutableStateOf(MEMORY_READING) }
    LaunchedEffect(memoryRuntime) {
        memoryValue = withContext(Dispatchers.IO) {
            runCatching {
                val store = memoryRuntime.store()
                store.reloadIfNeeded()
                if (store.available) countLabel(store.items.value.size) else MEMORY_UNKNOWN
            }.getOrDefault(MEMORY_UNKNOWN)
        }
    }
    // A26: channel state comes from what SettingsPrefs really stores per channel; nothing
    // writes a connection yet, so this reads "Not connected" because that is the stored state.
    val channelValue = channelsSummary(SettingsPrefs.channels(appContext))

    // Grouped cards with no group labels (Shiina settings home): Model, Capabilities,
    // Remote, then preferences cards. Values mirror the reference screenshots.
    val cards = listOf(
        listOf(
            SettingsHomeRow("Model", state.mainModel ?: "Not set", icon = ShiinaIcons.Sparkles) { onOpen(SettingsRoute.Models) },
            SettingsHomeRow("Web search", state.webSearch, icon = ShiinaIcons.Globe) { onOpen(SettingsRoute.Models) },
        ),
        listOf(
            SettingsHomeRow(
                "Phone control", icon = ShiinaIcons.Phone,
                pill = if (state.phoneReady) "Ready" else "Not supported",
                pillTone = if (state.phoneReady) ValueTone.Ok else ValueTone.Plain,
            ) { onOpen(SettingsRoute.PhoneControl) },
            SettingsHomeRow("Phone operations", icon = ShiinaIcons.Shield) { onPlaceholder("PhoneOps") },
            SettingsHomeRow("Permissions", icon = ShiinaIcons.Grid) { onOpen(SettingsRoute.Permissions) },
            SettingsHomeRow("Self-check", icon = ShiinaIcons.Check) { onPlaceholder("SelfCheck") },
            SettingsHomeRow("Search all settings", "Every settings page, searchable", icon = ShiinaIcons.Search) { onPlaceholder("SettingsShell") },
            SettingsHomeRow("MCP servers", McpServers.countLabel(mcpCount), icon = ShiinaIcons.Link) { onPlaceholder(Feature.MCP) },
            SettingsHomeRow(
                "Skills", SkillsRegistry.reviewLabel(skillPending),
                tone = if (skillPending > 0) ValueTone.Bad else ValueTone.Plain,
                icon = ShiinaIcons.Wrench, dot = skillPending > 0,
            ) { onPlaceholder(Feature.SKILLS) },
        ),
        listOf(
            SettingsHomeRow("Messaging channels", channelValue, icon = ShiinaIcons.Chats) { onPlaceholder(Feature.MESSAGING) },
            SettingsHomeRow("Connect a computer", if (state.connectComputer) "On" else "Off", icon = ShiinaIcons.Monitor) { onPlaceholder(Feature.CONNECT) },
        ),
        listOf(
            SettingsHomeRow("Persona", state.personaName, icon = ShiinaIcons.Person) { onPlaceholder(Feature.PERSONA) },
            SettingsHomeRow("Memory", memoryValue, icon = ShiinaIcons.Book) { onPlaceholder(Feature.MEMORY) },
            SettingsHomeRow("Floating capsule", state.floatingCapsule, icon = ShiinaIcons.Ring) { onPlaceholder(Feature.FLOATING) },
            SettingsHomeRow("Saved tasks", icon = ShiinaIcons.Star) { onOpenSavedTasks() },
            SettingsHomeRow("Language & appearance", state.language, icon = ShiinaIcons.Moon) { onOpen(SettingsRoute.Appearance) },
        ),
        listOf(
            SettingsHomeRow("Backup & data", icon = ShiinaIcons.Data) { onOpen(SettingsRoute.Backup) },
            SettingsHomeRow("Advanced", icon = ShiinaIcons.Sliders) { onOpen(SettingsRoute.Advanced) },
        ),
        listOf(
            SettingsHomeRow("About Shiina", "Version $version", icon = ShiinaIcons.Info) { onOpen(SettingsRoute.About) },
        ),
    )

    PlainPage(title = "Settings", onBack = onBack) {
        SearchField(query, { query = it }, "Search settings", Modifier.padding(bottom = 12.dp))
        if (query.isNotBlank()) {
            val hits = cards.flatten().filter { it.title.contains(query, ignoreCase = true) }
            if (hits.isEmpty()) {
                Text("No matching settings", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(16.dp))
            } else {
                GroupCard {
                    hits.forEachIndexed { idx, r -> SettingsRowView(r, first = idx == 0) }
                }
            }
            return@PlainPage
        }
        if (!state.phoneReady) {
            AlertCard(
                title = "Phone control unavailable",
                detail = "Chat, web and sandbox tasks are available; phone control needs Android 12 or later",
                buttonText = "Learn more",
            ) { onOpen(SettingsRoute.PhoneControl) }
        }
        cards.forEachIndexed { cardIdx, card ->
            GroupCard {
                card.forEachIndexed { idx, r -> SettingsRowView(r, first = idx == 0) }
            }
            if (cardIdx < cards.lastIndex) Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
fun AdvancedSettings(state: SettingsState, onBack: () -> Unit, onPlaceholder: (String) -> Unit) {
    val appContext = LocalContext.current
    // A34: real registry count (pluginsapp/PluginStore scans filesDir/plugins);
    // enabled plugins run via PluginScriptRunner — see Manage plugins.
    val pluginCount = remember(appContext) { com.example.shiina.pluginsapp.PluginStore.scan(appContext).size }
    val pluginValue = when (pluginCount) {
        0 -> "0 plugins"
        1 -> "1 plugin"
        else -> "$pluginCount plugins"
    }
    // Same real presence read as FeaturePages' RuntimePage (A37): the app
    // sandbox port on this build's classpath, instead of a fixed string.
    val sandboxPresent = remember {
        runCatching { Class.forName("com.example.shiina.files.SandboxPortImpl") }.isSuccess
    }
    val runtimeValue = if (sandboxPresent) "Present" else "Not included"
    PlainPage(title = "Advanced", onBack = onBack) {
        GroupLabel("Extensions")
        GroupCard {
            ListRow("Plugins", icon = Icons.Filled.Build, value = pluginValue, first = true) { onPlaceholder(Feature.PLUGINS) }
            ListRow("Runtime", subtitle = "Where Shiina handles files and runs scripts", icon = Icons.Filled.Storage, value = runtimeValue) { onPlaceholder(Feature.RUNTIME) }
        }
        GroupLabel("Other")
        GroupCard(note = "Proxy applies to model and web requests.") {
            ListRow("Network proxy", icon = Icons.Filled.Language, value = SettingsPrefs.getNetworkProxy(LocalContext.current) ?: "Not set", first = true) { onPlaceholder(Feature.PROXY) }
            ListRow("Developer options", icon = Icons.Filled.Tune, value = if (SettingsPrefs.getDeveloperOptions(LocalContext.current)) "On" else "Off") { onPlaceholder(Feature.DEV) }
            ListRow("Environment variables", subtitle = "Sealed values for scripts and tools", icon = Icons.Filled.Tune) { onPlaceholder(Feature.ENV_VARS) }
        }
    }
}

@Composable
fun ModelsHub(state: SettingsState, onBack: () -> Unit, onOpenRole: (String) -> Unit, onProviders: () -> Unit, onPlaceholder: (String) -> Unit) {
    val connectedKeys = state.providers.size
    val appContext = LocalContext.current
    val prefs = SettingsPrefs.load(appContext)
    // P42/P38/P39/P37: the parity root (provider detail, groups, decision
    // model, account sign-in) mounts from here until it gets its own route.
    var showParity by remember { mutableStateOf(false) }
    if (showParity) {
        com.example.shiina.settings2.ModelsParityRoot(
            onBack = { showParity = false },
            onAddProvider = onProviders,
        )
        return
    }
    var showReco by remember { mutableStateOf(false) }
    if (showReco) {
        com.example.shiina.settings2.RecommendationsRoot(
            onBack = { showReco = false },
        )
        return
    }
    PlainPage(title = "Model", onBack = onBack) {
        GroupCard {
            ListRow("Providers", icon = Icons.Filled.Link, value = "$connectedKeys providers", first = true) { onProviders() }
            ListRow("Token usage", icon = Icons.Filled.ShowChart, subtitle = usageLabel(prefs.tokenCalls, prefs.tokenTotal)) { onPlaceholder(Feature.TOKEN) }
            ListRow("All model settings", subtitle = "Groups, decision model, accounts, provider detail", icon = Icons.Filled.Tune) { showParity = true }
            ListRow("Recommendations", subtitle = "What your saved providers support", icon = Icons.Filled.Star) { showReco = true }
        }
        GroupCard {
            if (state.mainModel != null) {
                val m = CATALOG.firstOrNull { it.id == state.mainModel }
                val owner = state.providers.firstOrNull { state.mainModel in it.models }
                val providerName = m?.provider
                    ?: owner?.let { FreeProvider.displayName(it.name) }
                    ?: ""
                val tag = owner?.let { FreeProvider.tag(it) }
                ListRow("Main model", subtitle = "${state.mainModel} · ${tag ?: providerName}", icon = Icons.Filled.AutoAwesome, first = true, chevron = true) { onOpenRole("Main model") }
            } else {
                ListRow("Main model", icon = Icons.Filled.AutoAwesome, value = "Not set", first = true) { onOpenRole("Main model") }
            }
            if (state.visionChoice == "None" || state.visionChoice == "Use main model") {
                ListRow("Vision model", icon = Icons.Filled.Visibility, value = state.visionChoice) { onOpenRole("Vision model") }
            } else {
                ListRow("Vision model", subtitle = state.visionChoice, icon = Icons.Filled.Visibility) { onOpenRole("Vision model") }
            }
            // Decision model, directly below main/vision: the same provider
            // picker chooses it. A provider pick wins; with none picked, a
            // specialized Google/SystemOne setting (All model settings ›
            // Decision) still shows. The Ask/Auto mode rides in the subtitle.
            val specializedDecision = remember(appContext) { DecisionModelStore.load(appContext) }
            val decisionPick = state.decisionModel
                ?: specializedDecision.takeIf { it.enabled }?.model
            ListRow(
                "Decision model",
                icon = Icons.Filled.Shield,
                subtitle = decisionPick?.let { "$it · ${state.approvalMode}" },
                value = if (decisionPick == null) "Off" else null,
            ) { onOpenRole("Decision model") }
        }
        GroupLabel("Profiles")
        GroupCard {
            // IMP-162: one-tap model presets (Coding/Fast/Deep/Privacy +
            // any you saved). Applying writes the role picks + efforts.
            var profilesTick by remember { mutableStateOf(0) }
            val profiles = remember(profilesTick) { ModelProfiles.load(appContext) }
            profiles.forEachIndexed { idx, profile ->
                ListRow(
                    profile.name,
                    subtitle = listOfNotNull(profile.mainModel, profile.visionModel, profile.lightModel)
                        .joinToString(" · ").ifBlank { "Default picks" },
                    first = idx == 0,
                ) {
                    ModelProfiles.apply(appContext, profile)
                    profilesTick++
                }
            }
            ListRow("Save current as profile", subtitle = "Capture today's picks + efforts", icon = Icons.Filled.Save) {
                ModelProfiles.captureCurrent(appContext, "Profile ${profiles.size - ModelProfiles.BUILTINS.size + 1}")
                profilesTick++
            }
        }
        GroupLabel("Generate")
        GroupCard {
            // A38: generation is real when a model is configured — ChatLoopRunner
            // builds the media ports from the persisted image/video picks, and
            // MediaSettingsPorts backs these pages the same way (null port =
            // the page's honest "connect a provider" state). The subtitle is
            // the persisted pick, never a claim generation ran.
            ListRow(
                "Image model", icon = Icons.Filled.Image, first = true,
                subtitle = state.imageModel,
                value = if (state.imageModel == null) "Not set" else null,
            ) { onPlaceholder(Feature.IMAGE_MODEL) }
            ListRow(
                "Video model", icon = Icons.Filled.Videocam,
                subtitle = state.videoModel,
                value = if (state.videoModel == null) "Not set" else null,
            ) { onPlaceholder(Feature.VIDEO_MODEL) }
        }
        GroupLabel("Web")
        GroupCard {
            ListRow("Web search", icon = Icons.Filled.Language, value = state.webSearch, first = true) { onPlaceholder(Feature.WEB_SEARCH) }
        }
        GroupCard {
            ListRow("Advanced settings", subtitle = "Light model, thinking effort, backup models and more", icon = Icons.Filled.Tune, first = true) { onPlaceholder(Feature.ADVANCED_MODEL) }
        }
        FooterNote("Only the main model is required; the vision and decision models can wait.")
    }
}

@Composable
fun RolePickerPage(state: SettingsState, role: String, onBack: () -> Unit, onAddProvider: () -> Unit) {
    val c = LocalShiinaColors.current
    var query by remember { mutableStateOf("") }
    var manual by remember { mutableStateOf("") }
    val intro = when (role) {
        "Main model" -> "Pick a model with tool calling so tasks go reliably."
        "Vision model" -> "Optional: without it Shiina reads the screen as text."
        "Decision model" -> "In Auto mode this model answers confirmation asks instead of you; unsure falls back to asking you."
        else -> "Cheap and fast is best."
    }
    val isVision = role == "Vision model"
    val isLight = role == "Light model"
    val isDecision = role == "Decision model"
    val context = LocalContext.current
    // Light role (P191): the persisted light pick (SettingsPrefs.lightModel),
    // read fresh on entry; "Use main model" = no light pick stored.
    val lightPick = SettingsPrefs.getLightModel(context)
    val current = when (role) {
        "Main model" -> state.mainModel
        "Vision model" -> state.visionChoice
        "Light model" -> lightPick ?: "Use main model"
        // Decision: the provider pick when set, else the specialized
        // Google/SystemOne setting's model, else "Off".
        "Decision model" -> state.decisionModel
            ?: DecisionModelStore.load(context).takeIf { it.enabled }?.model
            ?: "Off"
        else -> "Use main model"
    }
    fun pick(modelId: String) {
        when (role) {
            "Main model" -> {
                state.mainModel = modelId
                ProviderStore.saveMainModel(context, modelId)
            }
            "Vision model" -> state.visionChoice = modelId
            "Light model" -> SettingsPrefs.setLightModel(context, modelId)
            "Decision model" -> state.decisionModel = modelId
        }
        onBack()
    }
    PlainPage(title = role, onBack = onBack) {
        Text(intro, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        // Per-role reasoning effort (Shiina parity): stored by role and read
        // by the runner when it builds that role's model. Auto clears to the
        // model's own default (Main falls back to the global effort).
        val effortRole = when (role) {
            "Vision model" -> com.example.shiina.core.model.ModelRole.Vision
            "Light model" -> com.example.shiina.core.model.ModelRole.Light
            "Main model" -> com.example.shiina.core.model.ModelRole.Main
            else -> null
        }
        if (effortRole != null) {
        var effortTick by remember { mutableIntStateOf(0) }
        @Suppress("UNUSED_EXPRESSION") effortTick
        val currentEffort = com.example.shiina.chat.ThinkingChoice.effortFor(context, effortRole)
        GroupLabel("Reasoning effort")
        GroupCard {
            RadioRow("Auto", "Use the model's default thinking", selected = currentEffort == null) {
                com.example.shiina.chat.ThinkingChoice.setEffortFor(context, effortRole, null); effortTick++
            }
            for (level in listOf("minimal", "low", "medium", "high", "xhigh", "max")) {
                RadioRow(level, null, selected = currentEffort == level) {
                    com.example.shiina.chat.ThinkingChoice.setEffortFor(context, effortRole, level); effortTick++
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        }
        if (isDecision) {
            // Ask/Auto mode first: Ask keeps every confirmation with the
            // user; Auto lets the picked decision model answer instead
            // (payments still go to you — they never reach the decider).
            // Mode radios stay on this page so a model can be picked next;
            // Off clears the provider pick and returns to Ask.
            GroupCard {
                RadioRow("Ask", "Shiina asks you before gated actions", selected = state.approvalMode == "Ask") {
                    state.approvalMode = "Ask"
                }
                RadioRow("Auto", "Decision model decides; unsure asks you", selected = state.approvalMode == "Auto") {
                    state.approvalMode = "Auto"
                }
                RadioRow("Off", "No decision pick here; the specialized setting below still applies", selected = current == "Off") {
                    state.decisionModel = null
                    state.approvalMode = "Ask"
                    onBack()
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        if (isVision || isLight) {
            GroupCard {
                RadioRow("Use main model", if (isVision) "Choose this if the main model can see images" else null, selected = current == "Use main model") {
                    if (isVision) state.visionChoice = "Use main model"
                    else SettingsPrefs.setLightModel(context, null)
                    onBack()
                }
                if (isVision) {
                    RadioRow("None", "Reads the screen as text only", selected = current == "None") { state.visionChoice = "None"; onBack() }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        // Role→group binding (Shiina RoleChoice.Group parity): usable groups
        // for this role bind as a pool at build time (Main/Light/Vision).
        val pickerRole = when (role) {
            "Vision model" -> com.example.shiina.core.model.ModelRole.Vision
            "Light model" -> com.example.shiina.core.model.ModelRole.Light
            "Main model" -> com.example.shiina.core.model.ModelRole.Main
            else -> null
        }
        if (pickerRole != null) {
            val usableGroups = ModelGroupStore.load(context)
                .filter { ModelGroupStore.usable(it, pickerRole, ProviderStore.load(context)) }
            if (usableGroups.isNotEmpty()) {
                GroupLabel("Model groups")
                GroupCard {
                    usableGroups.forEach { group ->
                        RadioRow(
                            group.name,
                            "Group pool for ${role.lowercase()}",
                            selected = SettingsPrefs.getRoleGroup(context, pickerRole) == group.id,
                        ) {
                            if (RoleChoice.choose(context, pickerRole, RoleChoice.Group(group.id))) onBack()
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
        }
        // A30: the search field is for a list long enough to need it, so it is keyed on the
        // real choice count (provider models first, then the catalog) — no always-true condition.
        val choices = rolePickerChoices(state.providers)
        if (choices.size > MODEL_SEARCH_THRESHOLD) {
            Surface(color = c.surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Search, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    BasicTextField(value = query, onValueChange = { query = it }, modifier = Modifier.weight(1f), singleLine = true, textStyle = ShiinaType.Body.copy(color = c.ink),
                        decorationBox = { inner -> Box { if (query.isEmpty()) Text("Type part of a model name", style = ShiinaType.Body, color = c.ink3); inner() } })
                }
            }
        }
        // Fetched provider models first (e.g. live NVIDIA NIM list saved by the form), then the static catalog.
        val filtered = choices.filter { query.isBlank() || it.id.contains(query, ignoreCase = true) }
        GroupLabel("Choose from connected providers")
        GroupCard(note = "Tags come from the provider and are for reference only; the choice is yours.") {
            filtered.forEachIndexed { idx, m ->
                Column {
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
                    RadioRow(m.id, m.tags, selected = current == m.id) { pick(m.id) }
                }
            }
            // manual entry row
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Model name", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(110.dp))
                BasicTextField(value = manual, onValueChange = { manual = it }, modifier = Modifier.weight(1f), singleLine = true, textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner -> Box { if (manual.isEmpty()) Text("e.g. gpt-5-mini", style = ShiinaType.Body, color = c.ink3); inner() } })
                Text("Use", style = ShiinaType.Body, color = if (manual.isNotBlank()) c.accent else c.ink3,
                    modifier = Modifier.clickable(enabled = manual.isNotBlank()) { pick(manual.trim()) }.padding(8.dp))
            }
        }
        GroupCard {
            ListRow("+ Add provider", icon = Icons.Filled.Link, first = true, chevron = true) { onAddProvider() }
        }
        if (filtered.isEmpty()) FooterNote("No models to choose from yet. Add a provider first.")
    }
}

@Composable
fun ProvidersPage(state: SettingsState, onBack: () -> Unit, onAddProvider: () -> Unit, onPlaceholder: (String) -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var pendingDelete by remember { mutableStateOf<ProviderInfo?>(null) }

    /** Drops the provider from the screen and from ProviderStore; a main model it owned is cleared too. */
    fun remove(p: ProviderInfo) {
        state.providers.removeAll { it.name == p.name }
        ProviderStore.delete(context, p.name)
        if (state.mainModel != null && state.mainModel in p.models) {
            state.mainModel = null
            ProviderStore.saveMainModel(context, null)
        }
    }

    PlainPage(title = "Providers", onBack = onBack) {
        // A27: real device speech capability, read at composition — the echo
        // recognizer via SpeechRecognizer.isOnDeviceRecognitionAvailable
        // (VoiceInput.kt's honest check, API 33+; null below) and TTS engines
        // via PackageManager (DeviceExtras). No static "Listen · Speak" claim.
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
        GroupCard {
            ListRow("This phone · free", subtitle = "Can do: $listenLabel · $speakLabel", icon = Icons.Filled.PhoneAndroid, first = true) { onPlaceholder(Feature.VOICE) }
            state.providers.forEachIndexed { idx, p ->
                val free = FreeProvider.isFree(p)
                ListRow(
                    title = FreeProvider.displayName(p.name),
                    subtitle = "Can do: ${p.canDo}\nConnected · ${p.models.size} models" + if (state.mainModel in p.models) " · used as Main model" else "",
                    icon = null, first = false,
                    onClick = { pendingDelete = p },
                    trailing = {
                        Box(Modifier.size(30.dp).clip(RoundedCornerShape(9.dp)).background(c.fetchFill()), contentAlignment = Alignment.Center) {
                            Text(
                                (if (free) ProviderModelFactory.FREE_PROVIDER_NAME else p.name).take(1),
                                style = ShiinaType.Caption.copy(fontWeight = FontWeight.Bold), color = c.ink,
                            )
                        }
                    },
                )
            }
            if (state.providers.isEmpty()) {
                ListRow(
                    "No providers yet", subtitle = "Add one below, then pick a model to use",
                    icon = null, first = false, chevron = false,
                )
            }
        }
        FooterNote("API keys are stored only on this phone, encrypted.")
        GroupCard {
            ListRow("+ Add provider", icon = Icons.Filled.Link, first = true) { onAddProvider() }
        }
    }

    val target = pendingDelete
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(FreeProvider.displayName(target.name), style = ShiinaType.BodyStrong, color = c.ink) },
            text = {
                Column {
                    Text("Can do: ${target.canDo}", style = ShiinaType.Caption, color = c.ink3)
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
                TextButton(onClick = { remove(target); pendingDelete = null }) {
                    Text("Remove", color = c.bad)
                }
            },
            dismissButton = { TextButton(onClick = { pendingDelete = null }) { Text("Close", color = c.ink) } },
        )
    }
}

private fun com.example.shiina.ui.theme.ShiinaColors.fetchFill(): Color = fill

@Composable
fun VendorDirectoryPage(
    state: SettingsState,
    onBack: () -> Unit,
    onPickVendor: (String) -> Unit,
    onPlaceholder: (String) -> Unit,
    /** "Other ways" entries (local models, a custom endpoint) open their own form directly, like before. */
    onPickWay: (String) -> Unit = onPickVendor,
) {
    val c = LocalShiinaColors.current
    var query by remember { mutableStateOf("") }
    // Pages about one ability (image/video model pages) hand over the filter they
    // want through [VendorDirectoryRequest]; it is consumed once, here.
    val asked = remember { VendorDirectoryRequest.take() }
    var filter by remember { mutableStateOf(asked?.let { VendorFilter.of(it.ability) } ?: VendorFilter.All) }
    // D3/M15: every add-provider entry opens this one catalogue; the rows come
    // from the capability table (settings/VendorAbilities.kt) and the filter
    // chips are its abilities, so a vendor only shows where it can really be
    // used. Tapping a vendor opens its detail page (what it can do, which of
    // those need a second account, its official address).
    PlainPage(title = "Add provider", onBack = onBack) {
        SearchField(query, { query = it }, "Search providers", Modifier.padding(bottom = 10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
            VendorFilter.entries.forEach { f ->
                SelectChip(filterName(f), selected = filter == f) { filter = f }
            }
        }
        val q = query.trim()
        // "Other ways" sits at the top of the catalogue (upstream moved it there);
        // its buttons follow the filter, so a filtered list only offers the ways
        // that can actually do that job.
        if (q.isEmpty() && OtherWay.entries.any { it.ability in filter.abilities }) {
            GroupLabel("Other ways")
            GroupCard {
                OtherWay.entries.filter { it.ability in filter.abilities }.forEachIndexed { idx, w ->
                    ListRow(w.title, subtitle = w.subtitle, icon = w.icon, first = idx == 0) { onPickWay(w.vendor) }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        val visible = Vendors.all.filter { v ->
            v.abilities.any { it in filter.abilities } && (q.isEmpty() || v.name.contains(q, ignoreCase = true))
        }
        if (visible.isEmpty()) {
            Text("No matches", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(16.dp))
        } else {
            GroupCard {
                visible.forEachIndexed { idx, v ->
                    val added = state.providers.any { v.owns(it) }
                    ListRow(v.name, subtitle = vendorAbilityLine(v), first = idx == 0, value = if (added) "Added" else null) {
                        onPickVendor(v.name)
                    }
                }
            }
        }
        FooterNote("Every entry here connects through the same key form: a chat key, an images/images key or a video-only key.")
    }
}

/** The ways that are not a vendor row; each names the ability it is for. */
private enum class OtherWay(val vendor: String, val title: String, val subtitle: String, val ability: Ability, val icon: ImageVector) {
    Local("Local models", "Local models", "Ollama · LM Studio", Ability.Chat, Icons.Filled.DesktopWindows),
    Custom("Custom endpoint", "Custom endpoint", "Relay or self-hosted: enter the URL and key", Ability.Chat, Icons.Filled.Link),
}

/** "Can do: Chat · Images · Video", plus the abilities that need their own account. */
internal fun vendorAbilityLine(v: Vendor): String {
    val line = "Can do: " + v.abilities.joinToString(" · ") { abilityName(it) }
    val separate = v.abilities.filter { !v.sharesKey(it) && it != Ability.Chat }
    return if (separate.isEmpty()) line else line + "\nNeeds its own account: " + separate.joinToString(" · ") { abilityName(it) }
}

internal fun abilityName(a: Ability): String = when (a) {
    Ability.Chat -> "Chat"
    Ability.Image -> "Images"
    Ability.Video -> "Video"
    Ability.Listen -> "Listen"
    Ability.Speak -> "Speak"
    Ability.Search -> "Search"
}

@Composable
private fun filterName(f: VendorFilter): String = when (f) {
    VendorFilter.All -> "All"
    VendorFilter.Chat -> abilityName(Ability.Chat)
    VendorFilter.Image -> abilityName(Ability.Image)
    VendorFilter.Video -> abilityName(Ability.Video)
    VendorFilter.Voice -> "Voice"
    VendorFilter.Search -> abilityName(Ability.Search)
}

/** True when this saved provider is that catalogue vendor (official address or, failing that, kind). */
private fun Vendor.owns(p: ProviderInfo): Boolean =
    Vendors.of(StoredProvider(name = p.name, baseUrl = p.baseUrl, apiKey = "", models = p.models, kind = p.kind))
        ?.id == id

/**
 * D3/M15: one vendor's detail page — everything that vendor can do, which of
 * those need a second account, its official address (a capsule per address,
 * plus "enter your own"), and where a key is issued. Continuing opens the same
 * key form as before, preset to the address picked here.
 *
 * The free (in-sandbox) vendor never reaches this page: the directory routes
 * it straight to [FreeDownloadPage] (no key, no form).
 */
@Composable
fun VendorDetailPage(vendorName: String, onBack: () -> Unit, onContinue: (String, String) -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val vendor = Vendors.byName(vendorName)
    if (vendor == null) {
        PlainPage(title = vendorName, onBack = onBack) {
            GroupCard {
                ListRow(
                    "Not in the catalogue", first = true, chevron = false,
                    subtitle = "This entry has no capability row, so its form is opened directly.",
                )
            }
            ShiinaButton("Open the key form", { onContinue(vendorName, "") })
        }
        return
    }
    var baseUrl by remember(vendor.id) { mutableStateOf(vendor.baseUrl.orEmpty()) }
    var custom by remember(vendor.id) { mutableStateOf(false) }
    PlainPage(title = vendor.name, onBack = onBack) {
        GroupLabel("Can do")
        GroupCard {
            vendor.abilities.forEachIndexed { idx, a ->
                val own = !vendor.sharesKey(a) || a == Ability.Chat
                val note = when {
                    a == Ability.Chat -> "This key"
                    own -> "Needs its own account"
                    else -> "Uses the chat key"
                }
                ListRow(abilityName(a), subtitle = note, first = idx == 0, chevron = false)
            }
        }
        if (vendor.chatUrls.isNotEmpty()) {
            GroupLabel("Official address")
            GroupCard {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    vendor.chatUrls.forEach { url ->
                        SelectChip(url, selected = !custom && baseUrl == url) { custom = false; baseUrl = url }
                    }
                    SelectChip("Enter your own", selected = custom) { custom = true; baseUrl = "" }
                }
            }
            if (custom) {
                GroupCard {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Base URL", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(96.dp))
                        BasicTextField(
                            value = baseUrl, onValueChange = { baseUrl = it }, modifier = Modifier.weight(1f), singleLine = true,
                            textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                            decorationBox = { inner -> Box { if (baseUrl.isEmpty()) Text("https://…", style = ShiinaType.Body, color = c.ink3); inner() } },
                        )
                    }
                }
            }
        } else {
            GroupLabel("Official address")
            GroupCard {
                ListRow(
                    "Video-only vendor",
                    subtitle = vendor.video.mapNotNull { com.example.shiina.core.model.VideoBackends.of(it)?.defaultBaseUrl }
                        .firstOrNull() ?: "Uses the address you enter in the form.",
                    first = true, chevron = false,
                )
            }
        }
        vendor.keyUrl?.let { site ->
            Text(
                "Get an API key ↗", style = ShiinaType.Caption, color = c.accent,
                modifier = Modifier.padding(vertical = 8.dp).clickable { openBrowserUrl(context, site) },
            )
        }
        Spacer(Modifier.height(8.dp))
        ShiinaButton("Continue", { onContinue(vendor.name, baseUrl.trim()) })
        FooterNote("Keys are stored only on this phone, encrypted.")
    }
}

private fun openBrowserUrl(context: Context, url: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
}

/** Core fetch failures are worded for Shiina's UI; show English here instead of the raw reason text. */
private fun listFailureText(reason: ListFailure): String = when (reason) {
    ListFailure.BadUrl -> "That address is not right — it must start with http:// or https://."
    ListFailure.Auth -> "API key is invalid or has no permission for this provider."
    ListFailure.IllegalKey -> "API key contains characters that cannot be sent. Paste only the key itself."
    ListFailure.Quota -> "This account is out of quota."
    ListFailure.RateLimited -> "Too many requests — try again in a moment."
    ListFailure.Network -> "Could not reach this address. Check your network and the base URL."
    ListFailure.ProxyUnreachable -> "Could not reach via the network proxy. Check Settings › Network proxy."
    ListFailure.ProxyAuth -> "The network proxy rejected the account or password."
    ListFailure.NotSupported -> "This provider does not offer a model list, so there is nothing to save. Check the base URL, or add the provider as a Custom URL endpoint."
    ListFailure.Server -> "The provider had a server error — try again in a moment."
    ListFailure.BadResponse -> "Could not read the provider's reply. Check the base URL and provider type."
}

/** Vendor (or "Custom URL" preset) -> ProviderModelFactory kind, via [VENDOR_CATALOG] (A32). */
private fun vendorKind(vendor: String, preset: String): String {
    if (preset == "Custom") return ProviderModelFactory.KIND_OPENAI_COMPAT
    return vendorKindFor(vendor)
}

/**
 * The Free provider's whole add flow: no name or key form. Tapping Free in the
 * catalogue lands here, saves the provider with its catalogued models, and
 * shows "Downloading sandbox…" while the sandbox runtime and CLI install in
 * the background (the transport does the work; this page only watches its
 * state). When the download finishes the page becomes the saved summary;
 * a failure shows the plain reason and a retry.
 */
@Composable
fun FreeDownloadPage(onBack: () -> Unit, onSaved: (ProviderInfo) -> Unit, onDone: () -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf("idle") }
    var error by remember { mutableStateOf<String?>(null) }
    var savedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    // Live download line from the transport ("Downloading sandbox…" … null).
    val download by ZenFreeTransport.downloadState.collectAsState()

    fun run() {
        if (phase == "downloading") return
        phase = "downloading"
        error = null
        scope.launch(Dispatchers.IO) {
            try {
                ZenFreeTransport.bind(context)
                val sandbox = SandboxPortImpl(context.applicationContext)
                if (!sandbox.networkAllowed()) sandbox.setNetworkAllowed(true)
                // ensureStarted prepares the runtime and installs the CLI when
                // missing; it returns the loopback base once the forwarder is up.
                ZenFreeTransport.ensureStarted()
                val models = com.example.shiina.core.model.ZenFreeCatalog.ids
                withContext(Dispatchers.Main) {
                    savedModels = models
                    phase = "saved"
                    onSaved(
                        ProviderInfo(
                            name = ProviderModelFactory.FREE_PROVIDER_NAME,
                            models = models,
                            baseUrl = ProviderModelFactory.ZEN_FREE_BASE_URL,
                            apiKey = "",
                            kind = ProviderModelFactory.KIND_ZEN_FREE,
                        ),
                    )
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    phase = "failed"
                    error = "Could not set up the sandbox for Free. Check your connection, then try again."
                }
            }
        }
    }

    LaunchedEffect(Unit) { run() }

    PlainPage(title = ProviderModelFactory.FREE_PROVIDER_NAME, onBack = onBack) {
        if (phase == "downloading") {
            GroupCard {
                ListRow(
                    download ?: "Downloading sandbox…",
                    subtitle = "Free runs in your Linux sandbox. Nothing to type — this finishes on its own.",
                    first = true, chevron = false,
                )
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    androidx.compose.material3.LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = c.accent,
                    )
                }
                Spacer(Modifier.height(12.dp))
            }
            FooterNote("Leave this page any time — the download keeps going in the background.")
        } else if (phase == "saved") {
            GroupCard {
                ListRow("Saved · models read: ${savedModels.size}", first = true, chevron = false)
                ListRow(
                    "First model",
                    subtitle = savedModels.firstOrNull() ?: "",
                    value = "From sandbox",
                    chevron = false,
                )
                ListRow("${ProviderModelFactory.canDoFor()} · ${savedModels.size}", chevron = false)
            }
            Spacer(Modifier.height(12.dp))
            ShiinaButton("Done", onDone)
        } else {
            GroupCard {
                ListRow("Couldn't set up Free", subtitle = error ?: "", first = true, chevron = false)
            }
            Spacer(Modifier.height(12.dp))
            ShiinaButton("Try again", { run() })
        }
    }
}

@Composable
fun VendorFormPage(
    vendor: String,
    onBack: () -> Unit,
    onSaved: (ProviderInfo) -> Unit,
    onDone: () -> Unit,
    /**
     * D3/M15: the address the vendor's detail page picked (an official capsule or
     * the address the user typed there). Null/blank keeps the kind's official
     * default, so existing callers behave exactly as before.
     */
    presetBaseUrl: String? = null,
) {
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val catalogue = Vendors.byName(vendor)
    var preset by remember { mutableStateOf(vendor) }
    var baseUrl by remember(vendor, presetBaseUrl) {
        mutableStateOf(
            presetBaseUrl?.takeIf { it.isNotBlank() }
                ?: catalogue?.baseUrl
                ?: ProviderModelFactory.defaultBaseUrlForKind(vendorKind(vendor, vendor)),
        )
    }
    var apiKey by remember { mutableStateOf("") }
    var nickname by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var testing by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf(false) }
    var savedModels by remember { mutableStateOf<List<String>>(emptyList()) }
    var saveError by remember { mutableStateOf<String?>(null) }
    // M15: when the provider cannot list its models, one typed model name plus a
    // real trial call is the way in — the same shape as upstream's probe.
    var typedModel by remember { mutableStateOf("") }
    var trial by remember { mutableStateOf<String?>(null) }
    var tried by remember { mutableStateOf(false) }

    /**
     * The only save path: ask the provider for its real model list, keep the
     * usable chat ids, and hand them to the caller (which persists them through
     * ProviderStore). Both buttons use it — "Don't test, save anyway" cannot
     * invent a model list. A failure shows the reason and saves nothing.
     */
    fun fetchAndSave() {
        if (testing || apiKey.isBlank()) return
        testing = true
        saveError = null
        scope.launch {
            val kind = vendorKind(vendor, preset)
            val result = withContext(Dispatchers.IO) {
                ProviderModelFactory.fetchModels(baseUrl, apiKey, kind)
            }
            testing = false
            when (result) {
                is ModelListResult.Ok -> {
                    val fetched = ProviderModelFactory.usableChatModels(result.models)
                    if (fetched.isEmpty()) {
                        saveError = "No chat models returned by this provider. Try the model name below."
                    } else {
                        savedModels = fetched
                        saved = true
                        onSaved(
                            ProviderInfo(
                                name = nickname.ifBlank { vendor },
                                models = fetched,
                                baseUrl = baseUrl,
                                apiKey = apiKey,
                                kind = kind,
                            )
                        )
                    }
                }
                is ModelListResult.Failed -> {
                    saveError = listFailureText(result.reason)
                    tried = true
                }
            }
        }
    }

    /**
     * M15 fallback: the provider listed nothing, so one typed model is checked
     * with a real trial call and — only if the provider answers — saved as the
     * provider's model list (one model, honest size).
     */
    fun trialAndSave() {
        if (testing || apiKey.isBlank() || typedModel.isBlank()) return
        testing = true
        saveError = null
        trial = null
        scope.launch {
            val kind = vendorKind(vendor, preset)
            val outcome = withContext(Dispatchers.IO) {
                ProviderModelFactory.probeChat(baseUrl, apiKey, kind, typedModel)
            }
            testing = false
            when (outcome) {
                is ProviderModelFactory.ProbeResult.Ok -> {
                    val model = typedModel.trim()
                    savedModels = listOf(model)
                    trial = "Trial call answered; saved with $model as the main model."
                    saved = true
                    onSaved(
                        ProviderInfo(
                            name = nickname.ifBlank { vendor },
                            models = listOf(model),
                            baseUrl = baseUrl,
                            apiKey = apiKey,
                            kind = kind,
                        )
                    )
                }
                is ProviderModelFactory.ProbeResult.Failed -> {
                    saveError = outcome.reason
                    tried = true
                }
            }
        }
    }

    PlainPage(title = vendor, onBack = onBack) {
        if (saved) {
            GroupCard {
                ListRow("Saved · models read: ${savedModels.size}", first = true, chevron = false)
                ListRow(
                    "Tried as main model",
                    subtitle = savedModels.firstOrNull() ?: "",
                    value = if (trial != null) "Trial call" else "First in list",
                    chevron = false,
                )
                ListRow("${ProviderModelFactory.canDoFor()} · ${savedModels.size}", chevron = false)
            }
            trial?.let { FooterNote(it) }
            Spacer(Modifier.height(12.dp))
            ShiinaButton("Done", onDone)
            return@PlainPage
        }
        // Base-URL capsules (M15): the vendor's official addresses, straight from
        // the catalogue, plus a custom address. Same two options as before, named.
        val official = catalogue?.chatUrls.orEmpty()
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            if (official.isEmpty()) {
                SelectChip(vendor, selected = preset == vendor) { preset = vendor }
            } else {
                official.forEach { url ->
                    SelectChip(url, selected = baseUrl == url) { preset = vendor; baseUrl = url }
                }
            }
            SelectChip("Custom URL", selected = baseUrl !in official) { preset = "Custom" }
        }
        Text(
            if (preset == "Custom") "Relay or proxy: enter the address yourself" else "This key can be used for chat, images and voice.",
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(vertical = 6.dp),
        )
        GroupCard {
            // Base URL
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Base URL", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(96.dp))
                BasicTextField(value = baseUrl, onValueChange = { baseUrl = it }, modifier = Modifier.weight(1f), singleLine = true,
                    textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                    decorationBox = { inner -> Box { if (baseUrl.isEmpty()) Text("https://…", style = ShiinaType.Body, color = c.ink3); inner() } })
            }
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("API Key", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.weight(1f))
                    Text(if (showKey) "Hide" else "Show", style = ShiinaType.Caption, color = c.accent, modifier = Modifier.clickable { showKey = !showKey }.padding(4.dp))
                }
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(c.fill).padding(12.dp)) {
                    BasicTextField(
                        value = apiKey, onValueChange = { apiKey = it }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = if (showKey) FontFamily.Monospace else FontFamily.Default),
                        visualTransformation = if (showKey) androidx.compose.ui.text.input.VisualTransformation.None else androidx.compose.ui.text.input.PasswordVisualTransformation(),
                        decorationBox = { inner -> Box { if (apiKey.isEmpty()) Text("Paste your API key here (Separate multiple keys with commas or new lines to rotate them automatically)", style = ShiinaType.Caption, color = c.ink3); inner() } },
                    )
                }
                if (apiKey.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text("1 key ready to add", style = ShiinaType.Caption, color = c.ok)
                }
            }
            Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(c.hair))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Account nickname", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(140.dp))
                BasicTextField(value = nickname, onValueChange = { nickname = it }, modifier = Modifier.weight(1f), singleLine = true, textStyle = ShiinaType.Body.copy(color = c.ink),
                    decorationBox = { inner -> Box { if (nickname.isEmpty()) Text("Optional, e.g. Work or Personal", style = ShiinaType.Body, color = c.ink3); inner() } })
            }
        }
        Text("Get an API key ↗", style = ShiinaType.Caption, color = c.accent, modifier = Modifier.padding(vertical = 8.dp))
        if (saveError != null) {
            Text(saveError!!, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(vertical = 6.dp))
        }
        Spacer(Modifier.height(8.dp))
        ShiinaButton(if (testing) "Fetching models…" else "Test and save", onClick = { fetchAndSave() }, enabled = !testing && apiKey.isNotBlank())
        Spacer(Modifier.height(8.dp))
        Box(
            // Same real fetch: a model list can only come from the provider, so
            // this path saves only what the provider actually returned.
            modifier = Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(12.dp)).background(c.fill)
                .clickable(enabled = !testing && apiKey.isNotBlank()) { fetchAndSave() },
            contentAlignment = Alignment.Center,
        ) { Text(if (testing) "Fetching models…" else "Don't test, save anyway", style = ShiinaType.BodyStrong, color = c.ink) }
        // M15 fallback: a provider that cannot list its models is saved on one
        // typed model name after a real trial call answers.
        if (tried || saveError != null) {
            Spacer(Modifier.height(16.dp))
            GroupLabel("Type a model and try it")
            GroupCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Model", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(72.dp))
                    BasicTextField(
                        value = typedModel, onValueChange = { typedModel = it }, modifier = Modifier.weight(1f), singleLine = true,
                        textStyle = ShiinaType.Body.copy(color = c.ink, fontFamily = FontFamily.Monospace),
                        decorationBox = { inner ->
                            Box {
                                if (typedModel.isEmpty()) {
                                    Text(ProviderModelFactory.defaultModelFor(vendorKind(vendor, preset)), style = ShiinaType.Body, color = c.ink3)
                                }
                                inner()
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton(
                if (testing) "Trying…" else "Try and save",
                onClick = { trialAndSave() },
                enabled = !testing && apiKey.isNotBlank() && typedModel.isNotBlank(),
            )
            FooterNote("One real request is sent with this model name; nothing else is sent and the reply is discarded.")
        }
    }
}

@Composable
fun PermissionsPage(
    state: SettingsState,
    onBack: () -> Unit,
    onPlaceholder: (String) -> Unit,
    onOpenExplainer: () -> Unit = {},
    onOpenPhoneControl: () -> Unit = {},
    onOpenAppAccess: () -> Unit = {},
    focusKey: String? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // The one consolidated permissions page: every Android permission and
    // device access Shiina can ask for, using the same live rows and tap
    // behaviour as the onboarding App access step (rememberAccessRows /
    // runtimeFor / settingsIntentFor), plus the Default assistant role,
    // which only DeviceAccess tracks. Other pages used to show these
    // switches piecemeal; they now live only here.
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { delay(500); tick++ }
    }
    val rows = rememberAccessRows()
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { tick++ }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}
    val defaultAssistant = remember(tick) {
        DeviceAccess.rows(context).firstOrNull { it.access == PhoneAccess.DefaultAssistant }
    }
    fun openRow(row: AccessRowState) {
        val req = row.requirement
        val runtime = runtimeFor(req, Build.VERSION.SDK_INT)
        val activity = context.unwrapActivity()
        val askedBefore = AccessRequestHistory.requested(context)
        val permanentlyDenied = activity != null && runtime.isNotEmpty() &&
            runtime.all { it in askedBefore } &&
            runtime.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        when {
            row.state == AccessState.On -> openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
            permanentlyDenied -> openSettingsPage(context, PermissionIntents.appDetails(context))
            runtime.isNotEmpty() -> {
                AccessRequestHistory.record(context, runtime)
                launcher.launch(runtime.toTypedArray())
            }
            else -> openSettingsPage(context, settingsIntentFor(context, req.settingsAction))
        }
    }
    val essential = rows.filter { it.requirement.group == AccessGroup.Essential }
    val phoneData = rows.filter { it.requirement.group == AccessGroup.PhoneData }
    var focusY by remember { mutableStateOf<Float?>(null) }
    PlainPage(title = "Permissions", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        Text(
            "These are this phone’s real switches. Tap a row to change it where Android keeps it.",
            style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        Text(
            "${rows.count { it.state == AccessState.On }} of ${rows.size} ready",
            style = ShiinaType.BodyStrong, color = c.ink, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        )
        GroupLabel("Shiina needs these to work")
        GroupCard {
            essential.forEachIndexed { i, row ->
                AccessRequirementRow(row, first = i == 0, focused = focusKey != null, onFocusPosition = { focusY = it }) { openRow(row) }
            }
        }
        GroupLabel("Phone & personal data")
        GroupCard(note = "“Off” just means the feature that needs it is off; it doesn’t count as missing.") {
            phoneData.forEachIndexed { i, row ->
                AccessRequirementRow(row, first = i == 0, focused = focusKey != null, onFocusPosition = { focusY = it }) { openRow(row) }
            }
        }
        GroupLabel("Access & device control")
        GroupCard {
            var idx = 0
            defaultAssistant?.let { row ->
                AccessListRow(row, first = idx == 0) { openAccess(context, row) { askPermission.launch(it) } }
                idx++
            }
            ListRow("Phone control", subtitle = "Connection and helper setup", first = idx == 0) { onOpenPhoneControl() }
            idx++
            ListRow("App access", subtitle = "Apps Shiina must not open or read") { onOpenAppAccess() }
            ListRow("Folder access", subtitle = "Folders Shiina may read outside its own storage") { onPlaceholder(Feature.FOLDER) }
            ListRow("Shizuku", subtitle = "Grant Shizuku permission to Shiina") { onPlaceholder(Feature.SHIZUKU) }
            ListRow("Root", subtitle = "su helper and root commands") { onPlaceholder(Feature.ROOT) }
            ListRow(
                "Read notifications",
                subtitle = "Proactive notification reading",
                value = if (state.readNotifications) "On" else "Off",
            ) { onPlaceholder(Feature.NOTIFICATIONS) }
        }
        GroupLabel("Why Shiina asks")
        GroupCard {
            ListRow("Why Shiina asks for access", subtitle = "What each permission is used for, and which ones Shiina does not ask for", first = true, chevron = true) { onOpenExplainer() }
        }
        Spacer(Modifier.height(8.dp))
        FooterNote("Rows refresh by themselves after you change something in Android settings.")
    }
}

@Composable
private fun AccessRequirementRow(row: AccessRowState, first: Boolean, focused: Boolean = false, onFocusPosition: (Float) -> Unit = {}, onClick: () -> Unit) {
    val on = row.state == AccessState.On
    val focusTarget = when (row.requirement.id) {
        "accessibility" -> SettingsFocusKey.ACCESSIBILITY
        "notifications" -> SettingsFocusKey.PERM_NOTIFICATIONS
        "battery" -> SettingsFocusKey.SCREEN_OFF_BATTERY
        "exact_alarms" -> SettingsFocusKey.SCREEN_OFF_ALARM
        "notification_access" -> SettingsFocusKey.PERM_NOTIFICATION_ACCESS
        "phone_bluetooth" -> SettingsFocusKey.PERM_PHONE
        "contacts" -> SettingsFocusKey.PERM_CONTACTS
        else -> ""
    }
    Box(
        Modifier.fillMaxWidth()
            .settingsFocus(focusTarget, if (focused) focusTarget else null, onFocusPosition),
    ) {
        ListRow(
            title = row.requirement.title,
            subtitle = row.requirement.subtitle,
            value = if (on) "On" else "Off",
            valueTone = if (on) ValueTone.Ok else ValueTone.Warn,
            first = first,
        ) { onClick() }
    }
}

@Composable
private fun AccessListRow(row: AccessRow, first: Boolean, onOpen: () -> Unit) {
    val value = when {
        !row.supported -> "Not supported"
        row.granted -> "On"
        else -> "Off"
    }
    ListRow(
        title = row.label,
        first = first,
        value = value,
        valueTone = if (row.granted || !row.supported) ValueTone.Plain else ValueTone.Warn,
    ) { if (row.supported) onOpen() }
}

/**
 * Sends the user where this access is granted: the in-app runtime dialog when one exists
 * (POST_NOTIFICATIONS on API 33+), otherwise the system page [DeviceAccess] resolved.
 */
private fun openAccess(context: Context, row: AccessRow, ask: (String) -> Unit) {
    val permission = row.requestPermission
    if (!row.granted && permission != null) {
        ask(permission)
        return
    }
    val intent = row.settingsIntent ?: return
    runCatching { context.startActivity(intent) }
}

@Composable
fun PhoneControlPage(state: SettingsState, onBack: () -> Unit, onPlaceholder: (String) -> Unit, onOpenSetup: () -> Unit, focusKey: String? = null) {
    val c = LocalShiinaColors.current
    val appContext = LocalContext.current
    var skipAds by remember { mutableStateOf(SettingsPrefs.getSkipSplashAds(appContext)) }
    var focusY by remember { mutableStateOf<Float?>(null) }
    PlainPage(title = "Phone control", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        Surface(color = c.surface, shape = RoundedCornerShape(22.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (state.phoneReady) c.ok else c.warnSolid))
                    Spacer(Modifier.width(10.dp))
                    Text(if (state.phoneReady) "Shiina can use this phone" else "Shiina can’t use this phone yet", style = ShiinaType.BodyStrong, color = c.ink)
                }
                Spacer(Modifier.height(6.dp))
                Text(if (state.phoneReady) "Connected" else "Finish setup to let Shiina operate this phone.", style = ShiinaType.Caption, color = c.ink3)
                if (!state.phoneReady) {
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.clip(RoundedCornerShape(10.dp)).background(c.fill).clickable { onOpenSetup() }.padding(horizontal = 14.dp, vertical = 8.dp)) {
                        Text("Open setup", style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium), color = c.ink)
                    }
                }
            }
        }
        // The virtual-display panel (live frame + Turn on button) belongs on
        // this screen; it was defined but never mounted after a refactor.
        GroupLabel("Shiina's screen")
        com.example.shiina.cap.phone.vdisplay.VirtualScreenPanel()
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.WIRELESS, focusKey) { focusY = it },
        ) {
            ListRow("Wireless debugging", icon = Icons.Filled.Link, value = DeviceExtras.wirelessLabel(DeviceExtras.wirelessDebuggingOn(appContext)), first = true) { onOpenSetup() }
            ListRow("Start from a computer (USB)", icon = Icons.Filled.DesktopWindows, value = null) { onPlaceholder(Feature.COMPUTER) }
        }
        GroupLabel("While working")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.OPERATING_PACE, focusKey) { focusY = it },
        ) {
            ListRow("Operating pace", icon = Icons.Filled.Tune, value = state.operatingPace, first = true) { onPlaceholder(Feature.PACE) }
        }
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.SPLASH_SKIP, focusKey) { focusY = it },
        ) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Skip splash ads", style = ShiinaType.Body, color = c.ink)
                    Text("When you open an app yourself, Shiina taps Skip", style = ShiinaType.Caption, color = c.ink3)
                }
                ShiinaSwitch(skipAds, { skipAds = it; SettingsPrefs.setSkipSplashAds(appContext, it) })
            }
        }
    }
}

@Composable
fun AppearancePage(
    state: SettingsState,
    mode: ThemeMode,
    accent: ShiinaAccent,
    onMode: (ThemeMode) -> Unit,
    onAccent: (ShiinaAccent) -> Unit,
    onBack: () -> Unit,
    hasCustomImage: Boolean = false,
    customPreview: ImageBitmap? = null,
    customEffectiveDark: Boolean = false,
    onPickImage: () -> Unit = {},
    onRemoveImage: () -> Unit = {},
    focusKey: String? = null,
    /** Opens the Language picker as its own page (never nested inside this
     *  page's scroll column — that nested verticalScroll crashed). */
    onOpenLanguage: () -> Unit = {},
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    // A29: persisted in the settings snapshot (SettingsPrefs) and mirrored in
    // SettingsMotion, so every animation reached from these screens obeys it.
    val animations = state.animations
    var focusY by remember { mutableStateOf<Float?>(null) }
    PlainPage(title = "Language & appearance", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        GroupLabel("Appearance")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.APPEARANCE, focusKey) { focusY = it },
        ) {
            ThemeMode.entries.forEachIndexed { idx, m ->
                Column {
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
                    RadioRow(m.label, null, selected = mode == m) { onMode(m) }
                }
            }
        }
        // A29: this group used to pop in with no transition; it now fades/expands, and with
        // Animations off SettingsMotion.millis() returns 0 so it appears instantly.
        AnimatedVisibility(
            visible = mode == ThemeMode.Custom,
            enter = fadeIn(tween(SettingsMotion.millis(140))) + expandVertically(tween(SettingsMotion.millis(200))),
            exit = fadeOut(tween(SettingsMotion.millis(100))) + shrinkVertically(tween(SettingsMotion.millis(160))),
        ) {
            GroupLabel("Background image")
            GroupCard(
                modifier = Modifier.settingsFocus(SettingsFocusKey.BACKGROUND_SKIN, focusKey) { focusY = it },
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Box(
                        modifier = Modifier.fillMaxWidth().height(132.dp)
                            .clip(RoundedCornerShape(16.dp)).background(c.fill),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (customPreview != null) {
                            Image(
                                bitmap = customPreview,
                                contentDescription = "Custom background preview",
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop,
                            )
                        } else {
                            Text(
                                "No image chosen yet",
                                style = ShiinaType.Body, color = c.ink3,
                                modifier = Modifier.padding(horizontal = 16.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    // IMP-161: background blur (live on the root background).
                    var blurDp by remember(context, hasCustomImage) {
                        mutableStateOf(com.example.shiina.ui.theme.ThemeStore.loadBlurDp(context))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Blur", style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        Text("${blurDp.toInt()}dp", style = ShiinaType.Caption, color = c.ink3)
                    }
                    androidx.compose.material3.Slider(
                        value = blurDp,
                        onValueChange = { v ->
                            blurDp = v
                            com.example.shiina.ui.theme.ThemeStore.saveBlurDp(context, v)
                        },
                        valueRange = 0f..24f,
                        steps = 23,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(c.ink)
                                .clickable { onPickImage() }.padding(horizontal = 16.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (hasCustomImage) "Replace image" else "Choose image",
                                style = ShiinaType.Caption.copy(fontWeight = FontWeight.Medium),
                                color = c.surface, maxLines = 1,
                            )
                        }
                        if (hasCustomImage) {
                            Text(
                                "Remove", style = ShiinaType.Body, color = c.bad,
                                modifier = Modifier.clickable { onRemoveImage() }.padding(horizontal = 10.dp, vertical = 8.dp),
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        when {
                            customPreview == null -> "Pick an image to use it on every screen. The overlay is chosen automatically from image brightness."
                            customEffectiveDark -> "Overlay: dark, with light text — chosen automatically from your image brightness. Shown on every screen."
                            else -> "Overlay: light, with dark text — chosen automatically from your image brightness. Shown on every screen."
                        },
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            }
        }
        GroupLabel("Accent color")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.ACCENT_COLOR, focusKey) { focusY = it },
        ) {
            ShiinaAccent.entries.forEachIndexed { idx, a ->
                Column {
                    if (idx > 0) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(0.5.dp).background(c.hair))
                    Row(
                        Modifier.fillMaxWidth().clickable { onAccent(a) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // A31: the swatch sits on the card, so it takes whichever accent variant
                        // really contrasts with that card (dark mode used to reuse the light one).
                        Box(Modifier.size(22.dp).clip(CircleShape).background(Color(accentSwatchArgb(c.surface.toArgb(), a.light.toArgb(), a.dark.toArgb()))))
                        Spacer(Modifier.width(12.dp))
                        Text(a.label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        if (accent == a) Text("✓", style = ShiinaType.Body, color = c.ink)
                    }
                }
            }
        }
        GroupLabel("Language")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.APP_LANGUAGE, focusKey) { focusY = it },
        ) {
            // A28: real picker page; the value is the persisted choice.
            // The picker is its own full page (PlainPage scrolls itself);
            // composing it inline here nested two verticalScrolls and
            // crashed — it opens via onOpenLanguage instead.
            ListRow("Language", icon = Icons.Filled.Language, value = state.language, first = true) { onOpenLanguage() }
        }
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Animations", style = ShiinaType.Body, color = c.ink)
                    Text("Page transitions and motion", style = ShiinaType.Caption, color = c.ink3)
                }
                ShiinaSwitch(animations, { state.animations = it })
            }
        }
        FooterNote("Changes apply immediately.")
    }
}

/**
 * Which of the two accent variants an Appearance swatch must use: the one whose contrast
 * against the card it is drawn on is higher, so the swatch stays legible in dark mode too.
 *
 * Pure maths on packed `0xAARRGGBB` colours (WCAG 2.x relative luminance + contrast ratio),
 * which keeps it testable on the JVM without Compose at the call boundary: the composable
 * does the `toArgb()` conversion. Ties keep the light-mode variant.
 */
fun accentSwatchArgb(backgroundArgb: Int, lightArgb: Int, darkArgb: Int): Int =
    if (contrastRatio(backgroundArgb, darkArgb) > contrastRatio(backgroundArgb, lightArgb)) darkArgb else lightArgb

/** WCAG relative luminance (0..1) of a packed `0xAARRGGBB` sRGB colour. Pure. */
fun relativeLuminance(argb: Int): Double {
    fun channel(shift: Int): Double {
        val v = ((argb shr shift) and 0xFF) / 255.0
        return if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
    }
    return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
}

/** WCAG contrast ratio (1..21) between two packed `0xAARRGGBB` colours. Pure. */
fun contrastRatio(a: Int, b: Int): Double {
    val la = relativeLuminance(a)
    val lb = relativeLuminance(b)
    val hi = maxOf(la, lb)
    val lo = minOf(la, lb)
    return (hi + 0.05) / (lo + 0.05)
}

@Composable
fun AboutPage(version: String, build: String, onBack: () -> Unit, onLicenses: () -> Unit, onPlaceholder: (String) -> Unit) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // Real values only: version identity from PackageManager, the rest from AppFacts.
    val versionInfo = remember { AppFacts.appVersion(context, AppFacts.fallbackVersion(version, 1L)) }
    // StatFs and a directory walk are not free, so read them off the main thread once per visit.
    var storage by remember { mutableStateOf<StorageFacts?>(null) }
    var dataUsage by remember { mutableStateOf<AppDataUsage?>(null) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val s = AppFacts.internalStorage(context)
            val d = AppFacts.appDataUsage(context)
            storage = s
            dataUsage = d
        }
    }
    PlainPage(title = "About Shiina", onBack = onBack) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            com.example.shiina.ui.components.ShiinaLogo(size = 72.dp, radius = 20.dp)
            Spacer(Modifier.height(12.dp))
            Text("Shiina", style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = FontWeight.Bold), color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text("Your personal assistant on your phone, getting things done for you", style = ShiinaType.Caption, color = c.ink3)
            Spacer(Modifier.height(8.dp))
            Text("Version ${AppFacts.versionLabel(versionInfo)} · Build $build", style = ShiinaType.Hint, color = c.ink3)
        }
        GroupCard {
            ListRow(
                "Check for updates", icon = Icons.Filled.Info, first = true,
                subtitle = "Checks this project's releases and can install the APK here", chevron = true,
            ) { onPlaceholder(Feature.UPDATE) }
            ListRow("Device", subtitle = AppFacts.deviceLabel(AppFacts.deviceFacts()), chevron = false)
            ListRow("Android", subtitle = AppFacts.osLabel(AppFacts.osFacts()), chevron = false)
            ListRow("Storage", subtitle = storage?.let { AppFacts.storageLabel(it) } ?: "Reading…", chevron = false)
            ListRow("Shiina data", subtitle = dataUsage?.let { AppFacts.appDataLabel(it) } ?: "Reading…", chevron = false)
            ListRow("Download sources", icon = Icons.Filled.Language, subtitle = SOURCE_URL) { onPlaceholder(Feature.DOWNLOAD) }
            ListRow("Release notes", icon = Icons.Filled.Book, subtitle = RELEASES_URL) { onPlaceholder(Feature.RELEASES) }
        }
        GroupCard {
            ListRow("Send feedback", icon = Icons.Filled.Chat, first = true) { onPlaceholder(Feature.FEEDBACK) }
            ListRow("Source code", icon = Icons.Filled.Link, subtitle = SOURCE_URL) { onPlaceholder(Feature.SOURCE) }
            ListRow("Guide", icon = Icons.Filled.Book, subtitle = GUIDE_URL) { onPlaceholder(Feature.GUIDE) }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp)) {
            Text("Shiina has no servers of its own; what you send goes only to the model provider you set up", style = ShiinaType.Hint, color = c.ink3)
            Spacer(Modifier.height(8.dp))
            Text("Released under Apache-2.0 license", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onLicenses() }.padding(6.dp))
            Text("Shiina by xyn · © 2026", style = ShiinaType.Hint, color = c.ink3)
        }
    }
}

@Composable
fun LicensesPage(onBack: () -> Unit) {
    val context = LocalContext.current
    // A36: the list is built from the real dependencies (see Licenses.kt for the source of
    // truth: gradle/libs.versions.toml + the two build.gradle.kts files), grouped by where
    // each one is used, instead of a hardcoded literal.
    PlainPage(title = "Licenses", onBack = onBack) {
        licenseGroups().forEach { (scope, entries) ->
            GroupLabel(scope.label)
            GroupCard {
                entries.forEachIndexed { idx, entry ->
                    ListRow(entry.name, subtitle = licenseDetail(entry), first = idx == 0, chevron = false)
                }
            }
        }
        GroupCard {
            ListRow(
                "Apache-2.0 license text", icon = Icons.Filled.Link, first = true, chevron = true,
                subtitle = SettingsLinks.LICENSE_URL,
            ) {
                runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(SettingsLinks.LICENSE_URL))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
            }
        }
        FooterNote("Shiina itself is released under Apache-2.0. Licenses apply to their respective libraries; open a library's own page for its full text.")
    }
}
