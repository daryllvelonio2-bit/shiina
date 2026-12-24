package com.example.shiina.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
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
import com.example.shiina.ui.components.ShiinaTextField
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.settings2.SettingsFocusKey
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaSpacing
import com.example.shiina.ui.theme.ShiinaAccent
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ThemeMode
import com.example.shiina.core.theme.Appearance
import com.example.shiina.core.theme.BackgroundKind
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
        get() = ProviderModelFactory.canDoFor(name, baseUrl, kind)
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
    CatalogModel("llama-3.3-70b", "Local models", "Chat · Ollama/llama.cpp · 128K"),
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

    /**
     * IMP-162: re-read the persisted snapshot and main pick after a model
     * profile was applied outside this state (chat quick switcher or the
     * profiles section). Without it the Models hub rows kept showing the
     * pre-preset picks until the next hydration.
     */
    fun refreshFromStore(context: Context) {
        bind(context.applicationContext)
        ProviderStore.loadMainModel(context)?.let { mainModel = it }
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
    /**
     * #82: the capsule switch is owned by capsule prefs; this row value
     * is a display mirror. [State.bind] hydrates it from the live prefs,
     * and the setter (used only by the hydration in ShiinaApp) routes
     * through [SettingsPrefs.setFloatingCapsule] when a context is bound,
     * so the document mirror and the canonical capsule key can never
     * disagree. Unbound (fresh state, before hydration) it reads the
     * in-memory snapshot default.
     */
    var floatingCapsule: String
        get() = if (_snapshot.floatingCapsule) "On" else "Off"
        set(value) {
            val on = value.equals("On", ignoreCase = true)
            val ctx = prefsContext
            if (ctx != null) {
                val written = SettingsPrefs.setFloatingCapsule(ctx, on)
                update { it.copy(floatingCapsule = written) }
            } else {
                update { it.copy(floatingCapsule = on) }
            }
        }
    var language: String
        get() = _snapshot.language
        set(value) = update { it.copy(language = value) }
    var operatingPace: String
        get() = _snapshot.operatingPace
        set(value) = update { it.copy(operatingPace = normalizePace(value)) }
    // Checklist #78: the dead SettingsState.networkProxy mirror is gone
    // (zero readers/writers — the editor writes SettingsPrefs directly).
    // The Advanced row reads the prefs snapshot (refreshed on every save)
    // and shows proxyRowValue(): the credential-free display form, never
    // the raw stored text (which may embed user:password@).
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

enum class SettingsRoute { Advanced, Models, Permissions, PhoneControl, Appearance, About, Proactive, Skills, Backup, SavedTasks, SafetyPolicies }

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

/**
 * Checklist #80: the one hub-row value for web search. Reads the same
 * persisted mode (`SettingsPrefs.webSearch`) and service config
 * (`WebSearchStore`, `filesDir/settings/websearch.json`) the WebSearchRoot
 * editor writes — no new keys. "Provider" names its blocking problem
 * (e.g. "Provider · needs key") so a missing key is visible before opening
 * the page; "Off"/"Built-in" pass through verbatim, as do a configured
 * Provider with no problem. This is presentation only: the runner's gate
 * stays `getWebSearch == "Provider"` + `buildWebSearch` (ChatLoopRunner).
 */
internal fun webSearchRowValue(mode: String, problem: String?): String =
    if (mode == "Provider" && problem != null) "Provider · $problem" else mode

/** IMP-190: hub-row value for the safety-policy count (pure, JVM-testable). */
internal fun safetyPolicySummary(count: Int): String = when (count) {
    0 -> "Global mode"
    1 -> "1 rule"
    else -> "$count rules"
}

/**
 * IMP-044: Phone-control hub pill. [phoneSupported] is false only when this
 * device cannot offer phone control at all (built-in helper needs
 * Android 12+ — `BuiltinShellManager.MIN_SDK`); an unsupported device reads
 * "Not supported", a supported-but-unfinished one reads "Needs setup"
 * (the Android 14 pre-setup case), and a ready one reads "Ready". Pure.
 */
internal fun phoneControlPill(phoneReady: Boolean, phoneSupported: Boolean): String = when {
    phoneReady -> "Ready"
    !phoneSupported -> "Not supported"
    else -> "Needs setup"
}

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
    /** Checklist #62/#63: home search opens the shell search pre-filled. */
    onOpenSettingsSearch: (String) -> Unit = {},
    /** IMP-190: open the per-app/per-action safety policy editor. */
    onOpenSafetyPolicies: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    val appContext = LocalContext.current
    var query by remember { mutableStateOf("") }
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
    // IMP-006: counts were read straight in composition, so every search
    // keystroke re-ran McpServers.count / SkillsRegistry.pendingCount /
    // SafetyPolicyStore.load / SettingsPrefs.channels on Main. Memoize
    // behind resumeTick: read once per entry, refreshed on ON_RESUME
    // (returning from an editor page) — never per keystroke. The reads
    // themselves stay on the caller thread (small JSON/prefs); the win
    // is not re-running them on every recomposition.
    var resumeTick by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { resumeTick++ }
    @Suppress("UNUSED_EXPRESSION") resumeTick
    val mcpCount = remember(appContext, resumeTick) { McpServers.count(appContext) }
    val skillPending = remember(appContext, resumeTick) { SkillsRegistry.pendingCount(appContext) }
    // A25: the Memory page lists MemoryRuntime's core store, so this row counts that same
    // store (never the unwritten settings MemoryStore) and says "Unknown" if it can't be read.
    val memoryRuntime = remember(appContext) { MemoryRuntime.of(appContext) }
    var memoryValue by remember { mutableStateOf(MEMORY_READING) }
    LaunchedEffect(memoryRuntime, resumeTick) {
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
    val channelValue = remember(appContext, resumeTick) {
        channelsSummary(SettingsPrefs.channels(appContext))
    }
    // Checklist #80: hub row value names a blocking service problem (needs
    // key / endpoint / grounding) instead of a bare mode. Read-only; the
    // row opens the one editor (Feature.WEB_SEARCH), not Models.
    val webSearchValue = remember(appContext, state.webSearch, resumeTick) {
        webSearchRowValue(
            state.webSearch,
            com.example.shiina.settings2.WebSearchStore.problem(appContext),
        )
    }

    // Grouped cards with no group labels (Shiina settings home): Model, Capabilities,
    // Remote, then preferences cards. Values mirror the reference screenshots.
    // IMP-044: the built-in helper (and with it phone control) is enabled
    // only from Android 12 (`BuiltinShellManager.MIN_SDK`); below that the
    // hub pill reads "Not supported" instead of the pre-setup "Needs setup".
    val phoneSupported = remember(appContext) {
        Build.VERSION.SDK_INT >= com.example.shiina.cap.phone.setup.BuiltinShellManager.MIN_SDK
    }
    val cards = listOf(
        listOf(
            SettingsHomeRow("Model", state.mainModel ?: "Not set", icon = ShiinaIcons.Sparkles) { onOpen(SettingsRoute.Models) },
            SettingsHomeRow("Web search", webSearchValue, icon = ShiinaIcons.Globe) { onPlaceholder(Feature.WEB_SEARCH) },
        ),
        listOf(
            SettingsHomeRow(
                "Phone control", icon = ShiinaIcons.Phone,
                pill = phoneControlPill(state.phoneReady, phoneSupported),
                pillTone = if (state.phoneReady) ValueTone.Ok else ValueTone.Plain,
            ) { onOpen(SettingsRoute.PhoneControl) },
            SettingsHomeRow("Phone operations", icon = ShiinaIcons.Shield) { onPlaceholder("PhoneOps") },
            SettingsHomeRow("Permissions", icon = ShiinaIcons.Grid) { onOpen(SettingsRoute.Permissions) },
            // IMP-190: per-app / per-action safety rules, shown with a live
            // count read fresh on each entry (never a remember-cached copy).
            // IMP-006: memoized behind resumeTick above so search keystrokes
            // don't re-load the policies file; ON_RESUME still refreshes it.
            SettingsHomeRow(
                "Safety policies",
                safetyPolicySummary(
                    remember(appContext, resumeTick) {
                        SafetyPolicyStore.load(appContext)?.rules?.size ?: 0
                    },
                ),
                icon = ShiinaIcons.Shield,
            ) { onOpenSafetyPolicies() },
            SettingsHomeRow("Self-check", icon = ShiinaIcons.Check) { onPlaceholder("SelfCheck") },
            // IMP-163: the guided readiness wizard/score screen.
            SettingsHomeRow("Readiness", icon = ShiinaIcons.Shield) { onPlaceholder("Readiness") },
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
            SettingsHomeRow("Storage & cleanup", icon = ShiinaIcons.Data) { onPlaceholder(Feature.STORAGE) },
            SettingsHomeRow("Getting started tour", icon = ShiinaIcons.Sparkles) { onPlaceholder(Feature.TOUR) },
            SettingsHomeRow("Advanced", icon = ShiinaIcons.Sliders) { onOpen(SettingsRoute.Advanced) },
        ),
        listOf(
            SettingsHomeRow("About Shiina", "Version $version", icon = ShiinaIcons.Info) { onOpen(SettingsRoute.About) },
        ),
    )

    PlainPage(title = "Settings", onBack = onBack) {
        // Checklist #62/#63: ONE settings search. The home field filters
        // nothing itself — it opens the shell search pre-filled, which
        // indexes all 29 destinations plus in-page items. (The old local
        // filter dead-ended on any page not promoted to a home row.)
        SearchField(query, { q ->
            query = q
            if (q.isNotBlank()) onOpenSettingsSearch(q)
        }, "Search all settings", Modifier.padding(bottom = ShiinaSpacing.lg))
        // IMP-044: distinguish unsupported from merely-unfinished. Below
        // Android 12 the helper cannot run at all; at/above it the phone
        // simply needs the setup wizard (accessibility on + wireless on
        // or absent, `phoneReadyNow`) — not "needs Android 12 or later".
        if (!state.phoneReady && !phoneSupported) {
            AlertCard(
                title = "Phone control unsupported",
                detail = "Chat, web and sandbox tasks are available; phone control needs Android 12 or later",
                buttonText = "Learn more",
            ) { onOpen(SettingsRoute.PhoneControl) }
        } else if (!state.phoneReady) {
            AlertCard(
                title = "Phone control needs setup",
                detail = "Finish setup to let Shiina operate this phone; chat, web and sandbox tasks are available meanwhile",
                buttonText = "Finish setup",
            ) { onOpen(SettingsRoute.PhoneControl) }
        }
        cards.forEachIndexed { cardIdx, card ->
            GroupCard {
                card.forEachIndexed { idx, r -> SettingsRowView(r, first = idx == 0) }
            }
            if (cardIdx < cards.lastIndex) Spacer(Modifier.height(ShiinaSpacing.lg))
        }
    }
}

/**
 * Checklist #64 follow-up: Advanced hub simplified to one honest index.
 * Before: five rows across two groups. Extensions held Plugins (live
 * PluginStore.scan count) + Runtime (Class.forName(SandboxPortImpl)
 * presence probe restated from RuntimePage); Other held Network proxy
 * (live getNetworkProxy), Developer options (SettingsPrefs snapshot
 * developerOptions — a dead field: setDeveloperOptions has no caller
 * anywhere, so the row always read Off even though DeveloperOptionsRoot
 * has live switches in diag/dev-options.json), and Environment
 * variables (subtitle only, though EnvVarsRoot already exposes
 * loadEnvNames).
 * After: one group, one row per existing destination, values only where
 * a live owner already publishes one —
 * - Plugins: the same live scan count (0/1/N plugins).
 * - Runtime: the same live presence probe (Present/Not included).
 * - Network proxy: the credential-free display via proxyRowValue()
 *   (blank = Not set, unparseable = Invalid address; never raw stored
 *   text), from the same SettingsPrefs read (editor writes via
 *   SettingsPrefs.setNetworkProxy, bypassing SettingsState.update).
 * - Developer options: no value (the snapshot field stays unwritten;
 *   no On/Off is claimed before the page's live switches).
 * - Environment variables: the live sealed-names count via the
 *   existing loadEnvNames (0/1/N variables), same file EnvVarsRoot edits.
 * No route/Feature key changed: targets stay Feature.PLUGINS /
 * RUNTIME / PROXY / DEV / ENV_VARS, so Route.Advanced, Settings search
 * (Advanced › Developer options path), deep links
 * (shiina://settings/advanced|developer) and open_* commands keep
 * resolving exactly as before. No new persistence keys/formats.
 * Deferred: SettingsPage.Sandbox parent is Advanced in the destination
 * index while Runtime is grouped under Extensions here; search-path /
 * parent moves are the settings2 owner's follow-up, not touched here.
 */
/**
 * Checklist #78: credential-free label for the Advanced hub's Network
 * proxy row. The stored value may embed `user:password@` (sealed at
 * rest, but previously shown raw on this row). [ProxyAddress.display]
 * is scheme://host:port with no credentials — its documented purpose.
 * Blank = "Not set"; a stored value that no longer parses (e.g. from
 * before validation existed) shows "Invalid address" rather than the
 * raw text, so a credential can never surface here either way. Pure
 * so the JVM tests can cover it.
 */
fun proxyRowValue(stored: String?): String {
    val raw = stored?.trim().orEmpty()
    if (raw.isEmpty()) return "Not set"
    return com.example.shiina.core.net.ProxyAddress.parse(raw)?.display ?: "Invalid address"
}

@Composable
fun AdvancedSettings(state: SettingsState, onBack: () -> Unit, onPlaceholder: (String) -> Unit) {
    val appContext = LocalContext.current
    // A34/checklist #64 follow-up: real registry count (pluginsapp/
    // PluginStore scans filesDir/plugins); enabled plugins run via
    // PluginScriptRunner — see Manage plugins. Same live read as before.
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
    // Checklist #64 follow-up: sealed env-var count from the same file
    // EnvVarsRoot edits (filesDir/settings/env.json, names only via the
    // existing loadEnvNames) — values stay sealed/masked, never read here.
    val envCount = remember(appContext) { com.example.shiina.settings2.loadEnvNames(appContext).size }
    val envValue = when (envCount) {
        0 -> "0 variables"
        1 -> "1 variable"
        else -> "$envCount variables"
    }
    PlainPage(title = "Advanced", onBack = onBack) {
        // One group: the former Extensions/Other split carried no
        // navigation or value difference (indexes are allowed to be lists).
        GroupCard(note = "Proxy applies to model and web requests.") {
            // Checklist #64: reuse the appContext already read above instead
            // of a second LocalContext.current per row. The proxy value stays
            // a SettingsPrefs read (cached snapshot, refreshed on every
            // save) — NOT state.*: the proxy editor (FeaturePages
            // NetworkProxyPage) writes via SettingsPrefs.setNetworkProxy, which
            // bypasses SettingsState.update, so the state snapshot would
            // show the pre-edit value on return. #78: the row shows
            // proxyRowValue() — the credential-free display form, never the
            // raw stored text (it may embed user:password@).
            ListRow("Plugins", icon = ShiinaIcons.Wrench, value = pluginValue, first = true) { onPlaceholder(Feature.PLUGINS) }
            ListRow("Runtime", subtitle = "Where Shiina handles files and runs scripts", icon = ShiinaIcons.Data, value = runtimeValue) { onPlaceholder(Feature.RUNTIME) }
            ListRow("Network proxy", icon = ShiinaIcons.Globe, value = proxyRowValue(SettingsPrefs.getNetworkProxy(appContext))) { onPlaceholder(Feature.PROXY) }
            // No value: SettingsPrefs.developerOptions has no writer
            // (setDeveloperOptions is never called), so an On/Off here
            // would be a dead claim ahead of the page's live switches.
            ListRow("Developer options", icon = ShiinaIcons.Sliders) { onPlaceholder(Feature.DEV) }
            ListRow("Environment variables", subtitle = "Sealed values for scripts and tools", icon = ShiinaIcons.Sliders, value = envValue, chevron = true) { onPlaceholder(Feature.ENV_VARS) }
        }
        // IMP-197: app lock toggle + areas (system credential, no stored PIN).
        run {
            val lockPrefs = remember(appContext) { AppLockPrefs(appContext) }
            var lockOn by remember(appContext) { mutableStateOf(lockPrefs.enabled) }
            var lockAreas by remember(appContext) { mutableStateOf(lockPrefs.areas) }
            var lockNote by remember(appContext) { mutableStateOf<String?>(null) }
            GroupLabel("Security")
            GroupCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("App Lock", style = ShiinaType.Body, color = LocalShiinaColors.current.ink)
                        Text(
                            if (AppLockGate.deviceSecure(appContext)) "Require fingerprint or device PIN for ${lockAreas.joinToString(", ") { Area.label(it) }}."
                            else "No secure lock screen set — set a PIN, pattern, or fingerprint in system Security settings first.",
                            style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                        )
                    }
                    ShiinaSwitch(lockOn, onCheckedChange = { on ->
                        if (on && !AppLockGate.deviceSecure(appContext)) {
                            lockNote = "No secure lock screen is set, so App Lock cannot be enabled. Open Security settings to set one."
                            runCatching { appContext.startActivity(AppLockGate.secureLockSettingsIntent()) }
                        } else {
                            lockOn = on; lockPrefs.enabled = on; lockNote = null
                        }
                    })
                }
                Area.LABELS.forEach { (key, label) ->
                    val on = key in lockAreas
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = ShiinaType.Body, color = LocalShiinaColors.current.ink, modifier = Modifier.weight(1f))
                        ShiinaSwitch(on, onCheckedChange = { checked ->
                            lockAreas = if (checked) lockAreas + key else lockAreas - key
                            lockPrefs.areas = lockAreas
                        })
                    }
                }
                if (lockNote != null) {
                    Text(lockNote!!, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
            }
        }
    }
}

@Composable
fun ModelsHub(state: SettingsState, onBack: () -> Unit, onOpenRole: (String) -> Unit, onProviders: () -> Unit, onPlaceholder: (String) -> Unit, onOpenRecommendations: () -> Unit = {}) {
    val connectedKeys = state.providers.size
    val appContext = LocalContext.current
    val prefs = SettingsPrefs.load(appContext)
    PlainPage(title = "Model", onBack = onBack) {
        GroupCard {
            ListRow("Providers", icon = ShiinaIcons.Link, value = "$connectedKeys providers", first = true, subtitle = "Groups, keys, decision model, accounts") { onProviders() }
            ListRow("Token usage", icon = ShiinaIcons.Chart, subtitle = usageLabel(prefs.tokenCalls, prefs.tokenTotal)) { onPlaceholder(Feature.TOKEN) }
            ListRow("Recommendations", subtitle = "What your saved providers support", icon = ShiinaIcons.Star) { onOpenRecommendations() }
        }
        GroupCard {
            if (state.mainModel != null) {
                val m = CATALOG.firstOrNull { it.id == state.mainModel }
                val owner = state.providers.firstOrNull { state.mainModel in it.models }
                val providerName = m?.provider
                    ?: owner?.let { FreeProvider.displayName(it.name) }
                    ?: ""
                val tag = owner?.let { FreeProvider.tag(it) }
                ListRow("Main model", subtitle = "${state.mainModel} · ${tag ?: providerName}", icon = ShiinaIcons.Sparkles, first = true, chevron = true) { onOpenRole("Main model") }
            } else {
                ListRow("Main model", icon = ShiinaIcons.Sparkles, value = "Not set", first = true) { onOpenRole("Main model") }
            }
            if (state.visionChoice == "None" || state.visionChoice == "Use main model") {
                ListRow("Vision model", icon = ShiinaIcons.Visibility, value = state.visionChoice) { onOpenRole("Vision model") }
            } else {
                ListRow("Vision model", subtitle = state.visionChoice, icon = ShiinaIcons.Visibility) { onOpenRole("Vision model") }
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
                icon = ShiinaIcons.Shield,
                subtitle = decisionPick?.let { "$it · ${state.approvalMode}" },
                value = if (decisionPick == null) "Off" else null,
            ) { onOpenRole("Decision model") }
        }
        ModelProfilesSection(onApplied = { state.refreshFromStore(appContext) })
        GroupLabel("Generate")
        GroupCard {
            // A38: generation is real when a model is configured — ChatLoopRunner
            // builds the media ports from the persisted image/video picks, and
            // MediaSettingsPorts backs these pages the same way (null port =
            // the page's honest "connect a provider" state). The subtitle is
            // the persisted pick, never a claim generation ran.
            ListRow(
                "Image model", icon = ShiinaIcons.Image, first = true,
                subtitle = state.imageModel,
                value = if (state.imageModel == null) "Not set" else null,
            ) { onPlaceholder(Feature.IMAGE_MODEL) }
            ListRow(
                "Video model", icon = ShiinaIcons.Video,
                subtitle = state.videoModel,
                value = if (state.videoModel == null) "Not set" else null,
            ) { onPlaceholder(Feature.VIDEO_MODEL) }
        }
        GroupLabel("Web")
        GroupCard {
            ListRow("Web search", icon = ShiinaIcons.Globe, value = state.webSearch, first = true) { onPlaceholder(Feature.WEB_SEARCH) }
        }
        GroupCard {
            ListRow("Advanced settings", subtitle = "Light model, thinking effort, backup models and more", icon = ShiinaIcons.Sliders, first = true) { onPlaceholder(Feature.ADVANCED_MODEL) }
        }
        FooterNote("Only the main model is required; the vision and decision models can wait.")
    }
}

@Composable
fun RolePickerPage(
    state: SettingsState, role: String, onBack: () -> Unit, onAddProvider: () -> Unit,
    /** IMP-190: open the per-app / per-action safety editor. */
    onOpenSafetyPolicies: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    var query by remember { mutableStateOf("") }
    // IMP-073: system Back clears the picker search instead of popping the role page.
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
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
        Text(intro, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.md))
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
            RadioRow("Auto", "Use the model's default thinking", selected = currentEffort == null, plain = true, first = true) {
                com.example.shiina.chat.ThinkingChoice.setEffortFor(context, effortRole, null); effortTick++
            }
            for (level in listOf("minimal", "low", "medium", "high", "xhigh", "max")) {
                RadioRow(level, null, selected = currentEffort == level, plain = true, first = false) {
                    com.example.shiina.chat.ThinkingChoice.setEffortFor(context, effortRole, level); effortTick++
                }
            }
        }
        Spacer(Modifier.height(ShiinaSpacing.lg))
        }
        if (isDecision) {
            // Ask/Auto mode first: Ask keeps every confirmation with the
            // user; Auto lets the picked decision model answer instead
            // (payments still go to you — they never reach the decider).
            // Mode radios stay on this page so a model can be picked next;
            // Off clears the provider pick and returns to Ask.
            GroupCard {
                RadioRow("Ask", "Shiina asks you before gated actions", selected = state.approvalMode == "Ask", plain = true, first = true) {
                    state.approvalMode = "Ask"
                }
                RadioRow("Auto", "Decision model decides; unsure asks you", selected = state.approvalMode == "Auto", plain = true, first = false) {
                    state.approvalMode = "Auto"
                }
                RadioRow("Off", "No decision pick here; the specialized setting below still applies", selected = current == "Off", plain = true, first = false) {
                    state.decisionModel = null
                    state.approvalMode = "Ask"
                    onBack()
                }
            }
            Spacer(Modifier.height(ShiinaSpacing.lg))
            // IMP-190: per-app / per-action safety rules are edited on
            // their own page; this row just opens it and shows the live
            // rule count (read fresh, never a stale remember copy).
            GroupLabel("Per-app safety")
            GroupCard {
                ListRow(
                    "Safety policies",
                    subtitle = safetyPolicySummary(SafetyPolicyStore.load(context)?.rules?.size ?: 0),
                    icon = ShiinaIcons.Shield, first = true, chevron = true,
                ) { onOpenSafetyPolicies() }
            }
            Spacer(Modifier.height(ShiinaSpacing.lg))
        }
        if (isVision || isLight) {
            GroupCard {
                RadioRow("Use main model", if (isVision) "Choose this if the main model can see images" else null, selected = current == "Use main model", plain = true, first = true) {
                    if (isVision) state.visionChoice = "Use main model"
                    else SettingsPrefs.setLightModel(context, null)
                    onBack()
                }
                if (isVision) {
                    RadioRow("None", "Reads the screen as text only", selected = current == "None", plain = true, first = false) { state.visionChoice = "None"; onBack() }
                }
            }
            Spacer(Modifier.height(ShiinaSpacing.lg))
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
                    usableGroups.forEachIndexed { idx, group ->
                        RadioRow(
                            group.name,
                            "Group pool for ${role.lowercase()}",
                            selected = SettingsPrefs.getRoleGroup(context, pickerRole) == group.id,
                            plain = true,
                            first = idx == 0,
                        ) {
                            if (RoleChoice.choose(context, pickerRole, RoleChoice.Group(group.id))) onBack()
                        }
                    }
                }
                Spacer(Modifier.height(ShiinaSpacing.lg))
            }
        }
        // A30/#53: one field does both jobs. It appears when the choice
        // list is long enough to need searching; typing filters provider
        // models, and the same text can be picked exactly as a manual
        // model id (honest label: not from a connected provider).
        val choices = rolePickerChoices(state.providers)
        if (choices.isEmpty() || choices.size > MODEL_SEARCH_THRESHOLD) {
            Surface(color = c.surface, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().padding(bottom = ShiinaSpacing.lg)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = ShiinaSpacing.lg), verticalAlignment = Alignment.CenterVertically) {
                    Icon(ShiinaIcons.Search, contentDescription = null, tint = c.ink3, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(ShiinaSpacing.md))
                    // IMP-037: bare inline field (the Surface above is the box);
                    // accent cursor stays via BasicTextField cursorBrush.
                    BasicTextField(value = query, onValueChange = { query = it }, modifier = Modifier.weight(1f), singleLine = true,
                        cursorBrush = SolidColor(c.accent),
                        textStyle = ShiinaType.Body.copy(color = c.ink),
                        decorationBox = { inner -> Box { if (query.isEmpty()) Text("Type part of a model name", style = ShiinaType.Body, color = c.ink3); inner() } })
                    if (query.isNotBlank()) {
                        Text("Use typed name", style = ShiinaType.Body, color = c.accent,
                            modifier = Modifier.clickable { pick(query.trim()) }.padding(ShiinaSpacing.md))
                    }
                }
            }
        }
        // Fetched provider models first (e.g. live NVIDIA NIM list saved by the form), then the static catalog.
        val filtered = choices.filter { query.isBlank() || it.id.contains(query, ignoreCase = true) }
        GroupLabel("Choose from connected providers")
        GroupCard(note = "Tags come from the provider and are for reference only; the choice is yours.") {
            filtered.forEachIndexed { idx, m ->
                RadioRow(m.id, m.tags, selected = current == m.id, plain = true, first = idx == 0) { pick(m.id) }
            }
        }
        GroupCard {
            ListRow("+ Add provider", icon = ShiinaIcons.Link, first = true, chevron = true) { onAddProvider() }
        }
        if (filtered.isEmpty()) FooterNote("No models to choose from yet. Add a provider first.")
    }
}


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
    // IMP-073: system Back clears the catalogue search instead of popping Add provider.
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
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
        SearchField(query, { query = it }, "Search providers", Modifier.padding(bottom = ShiinaSpacing.base))
        // IMP-074: horizontal scroll so long chip rows never clip off-screen.
        Row(horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md), modifier = Modifier.padding(bottom = ShiinaSpacing.lg).horizontalScroll(rememberScrollState())) {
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
            Spacer(Modifier.height(ShiinaSpacing.lg))
        }
        // IMP-189: the keyless Local vendor (loopback Ollama/llama.cpp,
        // no key) sits with Free at the front; search/filter still apply.
        val visible = Vendors.all.filter { v ->
            v.abilities.any { it in filter.abilities } && (q.isEmpty() || v.name.contains(q, ignoreCase = true))
        }.sortedBy { if (it.id == "free" || it.id == "local") 0 else 1 }
        if (visible.isEmpty()) {
            Text("No matches", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.padding(ShiinaSpacing.xl))
        } else {
            GroupCard {
                visible.forEachIndexed { idx, v ->
                    val added = state.providers.any { v.owns(it) }
                    ListRow(
                        v.name,
                        subtitle = vendorAbilityLine(v),
                        first = idx == 0,
                        value = when {
                            added -> "Added"
                            v.id == "free" || v.id == "local" -> "No key needed"
                            else -> null
                        },
                    ) {
                        onPickVendor(v.name)
                    }
                }
            }
        }
        FooterNote("Entries with a key use the key form below; keyless entries (Free, Local) need no key. A chat key, an images/images key or a video-only key each connect their own ability.")
    }
}

/**
 * The ways that are not a vendor row; each names the ability it is for.
 * IMP-189: "Local models" opens the keyless localhost form directly
 * (its vendor string is [ProviderModelFactory.LOCAL_PROVIDER_NAME],
 * which the form presents without a key field); it never goes through
 * the keyed-vendor detail page.
 */
private enum class OtherWay(val vendor: String, val title: String, val subtitle: String, val ability: Ability, val icon: ImageVector) {
    Local(ProviderModelFactory.LOCAL_PROVIDER_NAME, "Local models", "Ollama · llama.cpp · LM Studio — no key, works offline", Ability.Chat, ShiinaIcons.Monitor),
    Custom("Custom endpoint", "Custom endpoint", "Relay or self-hosted: enter the URL and key", Ability.Chat, ShiinaIcons.Link),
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
 * it straight to the settings2 Free download page (no key, no form).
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
                    Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg).horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md),
                ) {
                    vendor.chatUrls.forEach { url ->
                        SelectChip(url, selected = !custom && baseUrl == url) { custom = false; baseUrl = url }
                    }
                    SelectChip("Enter your own", selected = custom) { custom = true; baseUrl = "" }
                }
            }
            if (custom) {
                GroupCard {
                    Row(Modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Base URL", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(96.dp))
                        ShiinaTextField(
                            value = baseUrl, onValueChange = { baseUrl = it }, monospace = true,
                            placeholder = "https://…",
                            modifier = Modifier.weight(1f),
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
                modifier = Modifier.padding(vertical = ShiinaSpacing.md).clickable { openBrowserUrl(context, site) },
            )
        }
        // Checklist #50: validate a custom address here, on the screen
        // where it is typed — Continue no longer passes a blank/invalid
        // URL into the form to fail later.
        val urlError = if (custom && baseUrl.isNotBlank() &&
            !(baseUrl.trim().startsWith("http://", ignoreCase = true) ||
                baseUrl.trim().startsWith("https://", ignoreCase = true))
        ) "That address is not right — it must start with http:// or https://." else null
        if (urlError != null) {
            Text(urlError, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(vertical = ShiinaSpacing.sm))
        }
        ShiinaButton(
            "Continue",
            { onContinue(vendor.name, baseUrl.trim()) },
            enabled = urlError == null,
        )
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
    // IMP-189: for the keyless local preset a Network failure means no
    // local server answered — say that plainly instead of blaming the
    // network or a key that was never asked for.
    ListFailure.Network -> "Could not reach this address. Check your network and the base URL (for a local server: start Ollama, llama.cpp or LM Studio on this device)."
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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalogue = Vendors.byName(vendor)
    // IMP-189: the local / on-device preset is keyless — no API key is
    // asked for, fetched, or required to save. Detected by kind, so the
    // form works whether it was opened from the directory's "Other
    // ways" row or any other caller that passes the local name/URL.
    val isLocal = remember(vendor, presetBaseUrl) {
        vendorKind(vendor, vendor) == ProviderModelFactory.KIND_LOCAL ||
            ProviderModelFactory.inferKind(vendor, presetBaseUrl.orEmpty()) == ProviderModelFactory.KIND_LOCAL
    }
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
    // IMP-077: save-without-test origin, so the saved screen says so honestly
    // (no fetch happened) instead of claiming models were read / first in list.
    var savedWithoutTest by remember { mutableStateOf(false) }

    /**
     * Tested save path ("Test and save"): ask the provider for its real model
     * list, keep the usable chat ids, and hand them to the caller (which persists
     * them through ProviderStore). A failure shows the reason and saves nothing.
     * The untested path is [saveWithoutTesting] below.
     */
    fun fetchAndSave() {
        if (testing || (!isLocal && apiKey.isBlank())) return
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
                        // IMP-189: an up local server that listed nothing is
                        // honest here — the typed-model path below is the
                        // way in, not invented starter ids.
                        saveError = if (isLocal) {
                            "The local server answered but listed no models. Type a model name below and try it, or pull one there first (for example `ollama pull llama3.1`)."
                        } else {
                            "No chat models returned by this provider. Try the model name below."
                        }
                        tried = true
                    } else {
                        savedWithoutTest = false
                        savedModels = fetched
                        saved = true
                        onSaved(
                            ProviderInfo(
                                name = nickname.ifBlank { vendor },
                                models = fetched,
                                baseUrl = baseUrl,
                                apiKey = if (isLocal) "" else apiKey,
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
     * IMP-077: save without the blocking model-list fetch. Saves with the
     * user-typed model when given, else the provider's default chat model
     * for its kind; never invents a fetched list. Offline-safe.
     */
    fun saveWithoutTesting() {
        if (testing || (!isLocal && apiKey.isBlank())) return
        saveError = null
        val kind = vendorKind(vendor, preset)
        val models = typedModel.trim().takeIf { it.isNotBlank() }?.let { listOf(it) }
            ?: ProviderModelFactory.defaultModelsForKind(kind).ifEmpty { listOf(vendor) }
        savedWithoutTest = true
        savedModels = models
        saved = true
        onSaved(
            ProviderInfo(
                name = nickname.ifBlank { vendor },
                models = models,
                baseUrl = baseUrl,
                apiKey = if (isLocal) "" else apiKey,
                kind = kind,
            )
        )
    }

    /**
     * M15 fallback: the provider listed nothing, so one typed model is checked
     * with a real trial call and — only if the provider answers — saved as the
     * provider's model list (one model, honest size).
     */
    fun trialAndSave() {
        if (testing || (!isLocal && apiKey.isBlank()) || typedModel.isBlank()) return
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
                    savedWithoutTest = false
                    val model = typedModel.trim()
                    savedModels = listOf(model)
                    trial = "Trial call answered; saved with $model as the main model."
                    saved = true
                    onSaved(
                        ProviderInfo(
                            name = nickname.ifBlank { vendor },
                            models = listOf(model),
                            baseUrl = baseUrl,
                            apiKey = if (isLocal) "" else apiKey,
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
                ListRow(
                    if (savedWithoutTest) "Saved without testing · ${savedModels.size} model(s)" else "Saved · models read: ${savedModels.size}",
                    first = true, chevron = false,
                )
                ListRow(
                    if (savedWithoutTest) "Saved as main model" else "Tried as main model",
                    subtitle = savedModels.firstOrNull() ?: "",
                    value = when {
                        savedWithoutTest -> "Not tested"
                        trial != null -> "Trial call"
                        else -> "First in list"
                    },
                    chevron = false,
                )
                ListRow("${ProviderModelFactory.canDoFor(vendor, baseUrl, vendorKind(vendor, preset))} · ${savedModels.size}", chevron = false)
            }
            trial?.let { FooterNote(it) }
            Spacer(Modifier.height(ShiinaSpacing.lg))
            ShiinaButton("Done", onDone)
            return@PlainPage
        }
        // Checklist #51: chips set the single Base URL field below; typing
        // a URL yourself selects Custom implicitly (no separate state).
        val official = catalogue?.chatUrls.orEmpty()
        Row(horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md), modifier = Modifier.padding(bottom = ShiinaSpacing.md).horizontalScroll(rememberScrollState())) {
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
            when {
                isLocal -> "A server on this device (Ollama, llama.cpp, LM Studio). No key, no account — it works offline once that server is running."
                preset == "Custom" -> "Relay or proxy: enter the address yourself"
                else -> "This key can be used for chat, images and voice."
            },
            style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(vertical = ShiinaSpacing.sm),
        )
        GroupCard {
            // Base URL
            Row(Modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Base URL", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(96.dp))
                ShiinaTextField(
                    value = baseUrl, onValueChange = { baseUrl = it }, monospace = true,
                    placeholder = "https://…",
                    modifier = Modifier.weight(1f),
                )
            }
            Box(Modifier.fillMaxWidth().padding(start = ShiinaSpacing.xl).height(0.5.dp).background(c.hair))
            if (isLocal) {
                // IMP-189: no key field for the local preset. The form is
                // usable with the key blank, the stored provider carries
                // an empty key, and nothing here asks for an account.
                Column(Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg)) {
                    Text("API Key", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.weight(1f))
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    Text(
                        "Not needed. A local server on this device talks without a key; if yours asks for one, use Custom endpoint instead.",
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                }
            } else {
                Column(Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("API Key", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.weight(1f))
                    Text(if (showKey) "Hide" else "Show", style = ShiinaType.Caption, color = c.accent, modifier = Modifier.clickable { showKey = !showKey }.padding(ShiinaSpacing.xs))
                }
                Spacer(Modifier.height(ShiinaSpacing.md))
                ShiinaTextField(
                    value = apiKey, onValueChange = { apiKey = it },
                    placeholder = "Paste your API key here (Separate multiple keys with commas or new lines to rotate them automatically)",
                    placeholderStyle = ShiinaType.Caption,
                    monospace = showKey, secret = !showKey,
                    singleLine = false,
                    modifier = Modifier.fillMaxWidth(),
                    minHeight = 48.dp, cornerRadius = 14.dp,
                    horizontalPadding = ShiinaSpacing.lg, verticalPadding = ShiinaSpacing.lg,
                )
                if (apiKey.isNotBlank()) {
                    Spacer(Modifier.height(ShiinaSpacing.sm))
                    // Checklist #51: count pasted keys (comma/newline pool),
                    // not a hardcoded "1 key".
                    val keyCount = apiKey.split(',', '\n').map { it.trim() }.count { it.isNotEmpty() }
                    Text(if (keyCount == 1) "1 key ready to add" else "$keyCount keys ready to add (rotated)", style = ShiinaType.Caption, color = c.ok)
                }
                }
            }
            Box(Modifier.fillMaxWidth().padding(start = ShiinaSpacing.xl).height(0.5.dp).background(c.hair))
            Row(Modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Account nickname", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(140.dp))
                ShiinaTextField(
                    value = nickname, onValueChange = { nickname = it },
                    placeholder = "Optional, e.g. Work or Personal",
                    modifier = Modifier.weight(1f),
                )
            }
        }
        // IMP-077: link to the vendor's key page when the catalogue has one.
        // IMP-189: the local preset has no key to issue — no link, no dead row.
        if (!isLocal) {
            catalogue?.keyUrl?.let { site ->
                Text(
                    "Get an API key ↗", style = ShiinaType.Caption, color = c.accent,
                    modifier = Modifier.padding(vertical = ShiinaSpacing.md)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { openBrowserUrl(context, site) },
                )
            }
            // No keyUrl in the catalogue (Free / Custom endpoint): no link is
            // rendered — a non-clickable "Get an API key" row would look wired
            // but do nothing.
        }
        if (saveError != null) {
            Text(saveError!!, style = ShiinaType.Caption, color = c.bad, modifier = Modifier.padding(vertical = ShiinaSpacing.sm))
        }
        Spacer(Modifier.height(ShiinaSpacing.md))
        ShiinaButton(if (testing) "Fetching models…" else "Test and save", onClick = { fetchAndSave() }, enabled = !testing && (isLocal || apiKey.isNotBlank()))
        Spacer(Modifier.height(ShiinaSpacing.md))
        Box(
            // IMP-077: truly offline save — no GET /models round-trip.
            modifier = Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(12.dp)).background(c.fill)
                .clickable(enabled = !testing && (isLocal || apiKey.isNotBlank())) { saveWithoutTesting() },
            contentAlignment = Alignment.Center,
        ) { Text(if (testing) "Fetching models…" else "Don't test, save anyway", style = ShiinaType.BodyStrong, color = c.ink) }
        // M15 fallback: a provider that cannot list its models is saved on one
        // typed model name after a real trial call answers.
        if (tried || saveError != null) {
            Spacer(Modifier.height(ShiinaSpacing.xl))
            GroupLabel("Type a model and try it")
            GroupCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Model", style = ShiinaType.Body, color = c.ink3, modifier = Modifier.width(72.dp))
                    ShiinaTextField(
                        value = typedModel, onValueChange = { typedModel = it }, monospace = true,
                        placeholder = ProviderModelFactory.defaultModelFor(vendorKind(vendor, preset)),
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(ShiinaSpacing.md))
            ShiinaButton(
                if (testing) "Trying…" else "Try and save",
                onClick = { trialAndSave() },
                enabled = !testing && (isLocal || apiKey.isNotBlank()) && typedModel.isNotBlank(),
            )
            FooterNote("One real request is sent with this model name; nothing else is sent and the reply is discarded.")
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
    /** IMP-161: average luminance of the custom image (0..1), for the contrast guard. */
    customLuminance: Float? = null,
    // IMP-161 studio state, hoisted by ShiinaRoot so edits apply live.
    backgroundKind: BackgroundKind = BackgroundKind.IMAGE,
    onBackgroundKind: (BackgroundKind) -> Unit = {},
    gradientStartArgb: Int = DEFAULT_GRADIENT_START,
    onGradientStart: (Int) -> Unit = {},
    gradientEndArgb: Int = DEFAULT_GRADIENT_END,
    onGradientEnd: (Int) -> Unit = {},
    gradientAngle: Float = 135f,
    onGradientAngle: (Float) -> Unit = {},
    blurDp: Float = 0f,
    onBlurDp: (Float) -> Unit = {},
    cropZoom: Float = 1f,
    onCropZoom: (Float) -> Unit = {},
    cropX: Float = 0.5f,
    onCropX: (Float) -> Unit = {},
    cropY: Float = 0.5f,
    onCropY: (Float) -> Unit = {},
    scrimExtra: Float = 0f,
    onScrimExtra: (Float) -> Unit = {},
    dimExtra: Float = 0f,
    onDimExtra: (Float) -> Unit = {},
    gradientLuminance: Float = 0f,
    onPickImage: () -> Unit = {},
    onRemoveImage: () -> Unit = {},
    focusKey: String? = null,
    /** In-page "All languages & clock format" row (checklist #65/#66): the
     *  host swaps the inline language section for the full locale/clock
     *  page. Null keeps the row inert (honest no-host state). */
    onOpenAllLanguages: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    // A29: persisted in the settings snapshot (SettingsPrefs) and mirrored in
    // SettingsMotion, so every animation reached from these screens obeys it.
    val animations = state.animations
    var focusY by remember { mutableStateOf<Float?>(null) }
    // Checklist #65/#66: the language picker is this page's Language group.
    // State is hoisted here (the section emits plain column content, no
    // nested page/scroll — the nesting that crashed before); picks persist
    // and apply exactly as the standalone picker did.
    var languageSelected by remember { mutableStateOf(SettingsPrefs.getLanguageTag(context)) }
    var languageHint by remember { mutableStateOf<String?>(null) }
    var showAllLanguages by remember { mutableStateOf(false) }
    // IMP-073: system Back closes the inline locale picker instead of popping Appearance.
    BackHandler(enabled = showAllLanguages) { showAllLanguages = false }
    if (showAllLanguages && onOpenAllLanguages != null) {
        com.example.shiina.i18n.LocalePickerRoot(onBack = { showAllLanguages = false })
        return
    }
    fun pickLanguage(tag: String) {
        languageSelected = tag
        SettingsPrefs.setLanguageTag(context, tag)
        state.language = languageLabelForTag(tag)
        val recreated = applyLanguage(context, tag)
        languageHint = if (recreated) {
            "Language set to ${languageLabelForTag(tag)}."
        } else {
            "Language saved as ${languageLabelForTag(tag)}. Restart Shiina to apply it everywhere."
        }
    }
    PlainPage(title = "Language & appearance", onBack = onBack, focusKey = focusKey, focusTargetY = focusY) {
        GroupLabel("Appearance")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.APPEARANCE, focusKey) { focusY = it },
        ) {
            ThemeMode.entries.forEachIndexed { idx, m ->
                RadioRow(m.label, null, selected = mode == m, plain = true, first = idx == 0) { onMode(m) }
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
                modifier = Modifier.settingsFocus(SettingsFocusKey.BACKGROUND_SKIN, focusKey) { focusY = it }.settingsFocus(SettingsFocusKey.CUSTOM_LOGO, focusKey) { focusY = it },
            ) {
                StudioBackgroundKindPicker(
                    selected = backgroundKind,
                    onSelect = { kind ->
                        onBackgroundKind(kind)
                        // Keep mode aligned with the picked kind so the root draws it.
                        if (kind == BackgroundKind.GRADIENT) onMode(ThemeMode.Gradient)
                        else onMode(ThemeMode.Custom)
                    },
                )
                Column(Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg)) {
                    // IMP-161 live preview: the chosen image under the current
                    // blur, crop zoom/position and scrim, with sample ink text.
                    Box(
                        modifier = Modifier.fillMaxWidth().height(168.dp)
                            .clip(RoundedCornerShape(16.dp)).background(c.fill),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (customPreview != null) {
                            val zoom = Appearance.clampCropZoom(cropZoom)
                            var previewModifier = Modifier.fillMaxSize()
                            if (blurDp > 0f) {
                                previewModifier = previewModifier.blur(blurDp.dp)
                            }
                            if (zoom > 1f) {
                                val focusX = Appearance.clampCropPosition(cropX)
                                val focusY = Appearance.clampCropPosition(cropY)
                                previewModifier = previewModifier.graphicsLayer {
                                    scaleX = zoom
                                    scaleY = zoom
                                    translationX = -size.width * (zoom - 1f) * focusX
                                    translationY = -size.height * (zoom - 1f) * focusY
                                }
                            }
                            Image(
                                bitmap = customPreview,
                                contentDescription = "Custom background preview",
                                modifier = previewModifier,
                                contentScale = ContentScale.Crop,
                            )
                            val previewScrimAlpha = Appearance.combinedScrimAlpha(
                                customLuminance?.let { Appearance.scrimAlpha(it, customEffectiveDark) } ?: 0f,
                                Appearance.combinedScrimAlpha(dimExtra, scrimExtra),
                            )
                            Box(
                                Modifier.fillMaxSize().background(
                                    (if (customEffectiveDark) Color.Black else Color.White).copy(alpha = previewScrimAlpha),
                                ),
                            )
                            Text(
                                "Sample text Shiina",
                                style = ShiinaType.Body, color = c.ink,
                                modifier = Modifier.padding(horizontal = ShiinaSpacing.xl),
                            )
                        } else {
                            Text(
                                "No image chosen yet",
                                style = ShiinaType.Body, color = c.ink3,
                                modifier = Modifier.padding(horizontal = ShiinaSpacing.xl),
                            )
                        }
                    }
                    Spacer(Modifier.height(ShiinaSpacing.lg))
                    StudioSlider(
                        label = "Blur",
                        valueText = "${Appearance.clampBlurDp(blurDp).toInt()}dp",
                        fraction = Appearance.clampBlurDp(blurDp) / 24f,
                        onFraction = { onBlurDp(Appearance.clampBlurDp(it * 24f)) },
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioSlider(
                        label = "Crop zoom",
                        valueText = String.format(java.util.Locale.US, "%.1fx", Appearance.clampCropZoom(cropZoom)),
                        fraction = (Appearance.clampCropZoom(cropZoom) - 1f) / 2f,
                        onFraction = { onCropZoom(Appearance.clampCropZoom(1f + it * 2f)) },
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioSlider(
                        label = "Position X",
                        valueText = "${(Appearance.clampCropPosition(cropX) * 100).toInt()}%",
                        fraction = Appearance.clampCropPosition(cropX),
                        onFraction = { onCropX(Appearance.clampCropPosition(it)) },
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioSlider(
                        label = "Position Y",
                        valueText = "${(Appearance.clampCropPosition(cropY) * 100).toInt()}%",
                        fraction = Appearance.clampCropPosition(cropY),
                        onFraction = { onCropY(Appearance.clampCropPosition(it)) },
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioSlider(
                        label = "Dim",
                        valueText = "${(dimExtra.coerceIn(0f, 1f) * 100).toInt()}%",
                        fraction = dimExtra.coerceIn(0f, 1f),
                        onFraction = { onDimExtra(it.coerceIn(0f, 1f)) },
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioSlider(
                        label = "Scrim",
                        valueText = "${(scrimExtra.coerceIn(0f, 1f) * 100).toInt()}%",
                        fraction = scrimExtra.coerceIn(0f, 1f),
                        onFraction = { onScrimExtra(it.coerceIn(0f, 1f)) },
                    )
                    // IMP-161 contrast guard: warn when this image under the
                    // current scrim makes text unreadable (WCAG body-text
                    // ratio below 4.5:1), and offer a stronger scrim.
                    val inkArgb = c.ink.toArgb()
                    val inkLuminance = Appearance.relativeLuminance(
                        (inkArgb shr 16) and 0xFF,
                        (inkArgb shr 8) and 0xFF,
                        inkArgb and 0xFF,
                    )
                    val autoScrim = customLuminance?.let {
                        Appearance.scrimAlpha(it, customEffectiveDark)
                    } ?: 0f
                    val combinedScrim = Appearance.combinedScrimAlpha(
                        autoScrim,
                        Appearance.combinedScrimAlpha(dimExtra, scrimExtra),
                    )
                    val contrastWarning = Appearance.contrastWarning(
                        customLuminance, combinedScrim, customEffectiveDark, inkLuminance,
                    )
                    if (contrastWarning && customLuminance != null) {
                        val suggested = Appearance.suggestedScrimAlpha(
                            customLuminance, customEffectiveDark, inkLuminance,
                        )
                        val bump = (suggested - autoScrim).coerceIn(0f, 1f)
                        Text(
                            "Warning: text may be hard to read over this image. " +
                                "Try a stronger scrim.",
                            style = ShiinaType.Caption, color = c.warn,
                            modifier = Modifier.padding(top = ShiinaSpacing.md),
                        )
                        Text(
                            "Use stronger scrim",
                            style = ShiinaType.Body, color = c.accent,
                            modifier = Modifier.clickable { onScrimExtra(bump) }
                                .padding(vertical = ShiinaSpacing.md),
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier.height(40.dp).clip(RoundedCornerShape(12.dp)).background(c.ink)
                                .clickable { onPickImage() }.padding(horizontal = ShiinaSpacing.xl),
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
                                modifier = Modifier.clickable { onRemoveImage() }.padding(horizontal = ShiinaSpacing.base, vertical = ShiinaSpacing.md),
                            )
                        }
                    }
                    Spacer(Modifier.height(ShiinaSpacing.md))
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
        AnimatedVisibility(
            visible = mode == ThemeMode.Gradient,
            enter = fadeIn(tween(SettingsMotion.millis(140))) + expandVertically(tween(SettingsMotion.millis(200))),
            exit = fadeOut(tween(SettingsMotion.millis(100))) + shrinkVertically(tween(SettingsMotion.millis(160))),
        ) {
            GroupLabel("Background gradient")
            GroupCard(
                modifier = Modifier.settingsFocus(SettingsFocusKey.BACKGROUND_SKIN, focusKey) { focusY = it }.settingsFocus(SettingsFocusKey.CUSTOM_LOGO, focusKey) { focusY = it },
            ) {
                StudioBackgroundKindPicker(
                    selected = backgroundKind,
                    onSelect = { kind ->
                        onBackgroundKind(kind)
                        if (kind == BackgroundKind.GRADIENT) onMode(ThemeMode.Gradient)
                        else onMode(ThemeMode.Custom)
                    },
                )
                Column(Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg)) {
                    // IMP-161 live gradient preview with sample ink text.
                    val previewInk = if (Appearance.isDarkImage(gradientLuminance)) Color.White else Color(0xFF111827)
                    Box(
                        modifier = Modifier.fillMaxWidth().height(132.dp)
                            .clip(RoundedCornerShape(16.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.fillMaxSize().background(
                                Brush.linearGradient(
                                    colors = listOf(Color(gradientStartArgb), Color(gradientEndArgb)),
                                ),
                            ),
                        )
                        Text(
                            "Sample text Shiina",
                            style = ShiinaType.Body, color = previewInk,
                            modifier = Modifier.padding(horizontal = ShiinaSpacing.xl),
                        )
                    }
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioSlider(
                        label = "Angle",
                        valueText = "${Appearance.clampGradientAngle(gradientAngle).toInt()}°",
                        fraction = Appearance.clampGradientAngle(gradientAngle) / 360f,
                        onFraction = { onGradientAngle(Appearance.clampGradientAngle(it * 360f)) },
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioColorEditor(
                        label = "Start color",
                        argb = gradientStartArgb,
                        onArgb = onGradientStart,
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioColorEditor(
                        label = "End color",
                        argb = gradientEndArgb,
                        onArgb = onGradientEnd,
                    )
                    Spacer(Modifier.height(ShiinaSpacing.md))
                    StudioSlider(
                        label = "Scrim",
                        valueText = "${(scrimExtra.coerceIn(0f, 1f) * 100).toInt()}%",
                        fraction = scrimExtra.coerceIn(0f, 1f),
                        onFraction = { onScrimExtra(it.coerceIn(0f, 1f)) },
                    )
                    // IMP-161 contrast guard for the gradient: compare the
                    // preview ink against the endpoint-mean luminance.
                    val inkLuminance = Appearance.relativeLuminance(
                        (previewInk.toArgb() shr 16) and 0xFF,
                        (previewInk.toArgb() shr 8) and 0xFF,
                        previewInk.toArgb() and 0xFF,
                    )
                    val gradAutoScrim = Appearance.scrimAlpha(gradientLuminance, Appearance.isDarkImage(gradientLuminance))
                    val gradCombined = Appearance.combinedScrimAlpha(gradAutoScrim, scrimExtra.coerceIn(0f, 1f))
                    val gradWarning = Appearance.contrastWarning(
                        gradientLuminance, gradCombined, Appearance.isDarkImage(gradientLuminance), inkLuminance,
                    )
                    if (gradWarning) {
                        val suggested = Appearance.suggestedScrimAlpha(
                            gradientLuminance, Appearance.isDarkImage(gradientLuminance), inkLuminance,
                        )
                        val bump = (suggested - gradAutoScrim).coerceIn(0f, 1f)
                        Text(
                            "Warning: text may be hard to read over this gradient. " +
                                "Try a stronger scrim.",
                            style = ShiinaType.Caption, color = c.warn,
                            modifier = Modifier.padding(top = ShiinaSpacing.md),
                        )
                        Text(
                            "Use stronger scrim",
                            style = ShiinaType.Body, color = c.accent,
                            modifier = Modifier.clickable { onScrimExtra(bump) }
                                .padding(vertical = ShiinaSpacing.md),
                        )
                    }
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
                        Modifier.fillMaxWidth().clickable { onAccent(a) }.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        // A31: the swatch sits on the card, so it takes whichever accent variant
                        // really contrasts with that card (dark mode used to reuse the light one).
                        Box(Modifier.size(22.dp).clip(CircleShape).background(Color(accentSwatchArgb(c.surface.toArgb(), a.light.toArgb(), a.dark.toArgb()))))
                        Spacer(Modifier.width(ShiinaSpacing.lg))
                        Text(a.label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
                        if (accent == a) Text("✓", style = ShiinaType.Body, color = c.ink)
                    }
                }
            }
        }
        GroupLabel("Language")
        // Checklist #65/#66: the picker list itself, inline in this page's
        // one scroll column (LanguageSection emits plain content — no
        // nested PlainPage/verticalScroll, which is what crashed when the
        // picker page was composed here before).
        LanguageSection(
            selected = languageSelected,
            onPick = ::pickLanguage,
            hint = languageHint,
            onShowAll = { if (onOpenAllLanguages != null) showAllLanguages = true },
            cardModifier = Modifier.settingsFocus(SettingsFocusKey.APP_LANGUAGE, focusKey) { focusY = it },
        )
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg), verticalAlignment = Alignment.CenterVertically) {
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
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = ShiinaSpacing.xl)) {
            com.example.shiina.ui.components.ShiinaLogo(size = 72.dp, radius = 20.dp)
            Spacer(Modifier.height(ShiinaSpacing.lg))
            Text("Shiina", style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(24f, androidx.compose.ui.unit.TextUnitType.Sp), fontWeight = FontWeight.Bold), color = c.ink)
            Spacer(Modifier.height(ShiinaSpacing.xs))
            Text("Your personal assistant on your phone, getting things done for you", style = ShiinaType.Caption, color = c.ink3)
            Spacer(Modifier.height(ShiinaSpacing.md))
            Text("Version ${AppFacts.versionLabel(versionInfo)} · Build $build", style = ShiinaType.Hint, color = c.ink3)
        }
        GroupCard {
            ListRow(
                "Check for updates", icon = ShiinaIcons.Info, first = true,
                subtitle = "Checks this project's releases and can install the APK here", chevron = true,
            ) { onPlaceholder(Feature.UPDATE) }
            ListRow("Device", subtitle = AppFacts.deviceLabel(AppFacts.deviceFacts()), chevron = false)
            ListRow("Android", subtitle = AppFacts.osLabel(AppFacts.osFacts()), chevron = false)
            ListRow("Storage", subtitle = storage?.let { AppFacts.storageLabel(it) } ?: "Reading…", chevron = false)
            ListRow("Shiina data", subtitle = dataUsage?.let { AppFacts.appDataLabel(it) } ?: "Reading…", chevron = false)
        }
        // Checklist #75: one "Project" card for every row that leaves the app
        // (external links + the in-app update/release surfaces), instead of
        // the same rows split across two cards. Targets are unchanged:
        // UPDATE/RELEASES mount in-app update pages, SOURCE/DOWNLOAD/FEEDBACK
        // open external targets directly via SettingsLinks.open (#98/#99/#102
        // — the former LinkPage hop is gone; the Feature keys stay as
        // resolvable aliases that re-open + pop, see FeaturePages), GUIDE
        // mounts the Knowledge browser. "Download sources" shows its real
        // target (NIM_URL, via SettingsLinks.downloadSources()) — it
        // previously showed SOURCE_URL.
        GroupLabel("Project")
        GroupCard {
            ListRow("Download sources", icon = ShiinaIcons.Globe, first = true, subtitle = NIM_URL) { SettingsLinks.open(context, SettingsLinks.downloadSources()) }
            ListRow("Release notes", icon = ShiinaIcons.Book, subtitle = RELEASES_URL) { onPlaceholder(Feature.RELEASES) }
            ListRow("Send feedback", icon = ShiinaIcons.Chats) { SettingsLinks.open(context, SettingsLinks.sendFeedback()) }
            ListRow("Source code", icon = ShiinaIcons.Link, subtitle = SOURCE_URL) { SettingsLinks.open(context, SettingsLinks.sourceCode()) }
            ListRow("Guide", icon = ShiinaIcons.Book, subtitle = GUIDE_URL) { onPlaceholder(Feature.GUIDE) }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(vertical = ShiinaSpacing.xl)) {
            Text("Shiina has no servers of its own; what you send goes only to the model provider you set up", style = ShiinaType.Hint, color = c.ink3)
            Spacer(Modifier.height(ShiinaSpacing.md))
            Text("Released under Apache-2.0 license", style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.clickable { onLicenses() }.padding(ShiinaSpacing.sm))
            Text("Shiina by xyn · © 2026", style = ShiinaType.Hint, color = c.ink3)
        }
    }
}

// IMP-161 studio gradient defaults, mirrored in ThemeStore.

const val DEFAULT_GRADIENT_START: Int = 0xFF334155.toInt()
const val DEFAULT_GRADIENT_END: Int = 0xFF0F766E.toInt()

// Shared labelled slider row for the studio (blur, crop, dim, scrim, angle).

@Composable
fun StudioSlider(
    label: String,
    valueText: String,
    fraction: Float,
    onFraction: (Float) -> Unit,
) {
    val c = LocalShiinaColors.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f))
        Text(valueText, style = ShiinaType.Caption, color = c.ink3)
    }
    androidx.compose.material3.Slider(
        value = fraction.coerceIn(0f, 1f),
        onValueChange = onFraction,
        valueRange = 0f..1f,
    )
}

// Gradient endpoint editor: preset swatches plus R/G/B channel sliders.

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun StudioColorEditor(label: String, argb: Int, onArgb: (Int) -> Unit) {
    val c = LocalShiinaColors.current
    val presets = listOf(
        0xFF334155.toInt(), 0xFF0F766E.toInt(), 0xFF7C3AED.toInt(),
        0xFFDB2777.toInt(), 0xFFF59E0B.toInt(), 0xFF0A7CFF.toInt(),
        0xFF111827.toInt(), 0xFFF8FAFC.toInt(),
    )
    Text(label, style = ShiinaType.Body, color = c.ink)
    Spacer(Modifier.height(ShiinaSpacing.md))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md)) {
        presets.forEach { preset ->
            Box(
                modifier = Modifier.size(36.dp).clip(CircleShape)
                    .background(Color(preset))
                    .clickable { onArgb(preset) },
            )
        }
    }
    Spacer(Modifier.height(ShiinaSpacing.md))
    val red = (argb shr 16) and 0xFF
    val green = (argb shr 8) and 0xFF
    val blue = argb and 0xFF
    StudioSlider(
        label = "Red",
        valueText = "$red",
        fraction = red / 255f,
        onFraction = { onArgb((0xFF shl 24) or ((it * 255f).toInt() shl 16) or ((green and 0xFF) shl 8) or (blue and 0xFF)) },
    )
    StudioSlider(
        label = "Green",
        valueText = "$green",
        fraction = green / 255f,
        onFraction = { onArgb((0xFF shl 24) or ((red and 0xFF) shl 16) or ((it * 255f).toInt() shl 8) or (blue and 0xFF)) },
    )
    StudioSlider(
        label = "Blue",
        valueText = "$blue",
        fraction = blue / 255f,
        onFraction = { onArgb((0xFF shl 24) or ((red and 0xFF) shl 16) or ((green and 0xFF) shl 8) or (it * 255f).toInt()) },
    )
}

// Kind picker: photo vs gradient, kept inside the active mode card.

@Composable
fun StudioBackgroundKindPicker(selected: BackgroundKind, onSelect: (BackgroundKind) -> Unit) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(ShiinaSpacing.md),
        modifier = Modifier.padding(horizontal = ShiinaSpacing.xl, vertical = ShiinaSpacing.lg),
    ) {
        SelectChip("Photo", selected = selected == BackgroundKind.IMAGE) {
            onSelect(BackgroundKind.IMAGE)
        }
        SelectChip("Gradient", selected = selected == BackgroundKind.GRADIENT) {
            onSelect(BackgroundKind.GRADIENT)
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
                "Apache-2.0 license text", icon = ShiinaIcons.Link, first = true, chevron = true,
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
