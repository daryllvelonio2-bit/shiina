package com.example.shiina.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.backup.BackupHubRoot
import com.example.shiina.capsule.CapsuleSettingsRoot
import com.example.shiina.diagnostics.DeveloperOptionsRoot
import com.example.shiina.diagnostics.DiagnosticsSheetRoot
import com.example.shiina.keepalive.KeepAliveRoot
import com.example.shiina.media.ImageGenRoot
import com.example.shiina.media.VideoGenRoot
import com.example.shiina.media.ImageGenPort
import com.example.shiina.media.ImageGenResult
import com.example.shiina.media.VideoGenPort
import com.example.shiina.media.VideoGenResult
import com.example.shiina.media.VideoGenStage
import com.example.shiina.pluginsapp.PluginPrefs
import com.example.shiina.pluginsapp.PluginRegistryRoot
import com.example.shiina.pluginsapp.PluginStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.example.shiina.media.VisionRoutingRoot
import com.example.shiina.memory.MemoryRoot
import com.example.shiina.runrecords.RunRecordsRoot
import com.example.shiina.skills.KnowledgeRoot
import com.example.shiina.skills.SkillsRoot
import com.example.shiina.update.UpdateMirrorsRoot
import com.example.shiina.update.UpdateAppPage
import com.example.shiina.setup.developerOptionsOn
import com.example.shiina.setup.wirelessDebuggingState
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.settingsFocus
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/** Stable keys used by the settings home / models / phone pages and the nav host. */
object Feature {
    const val MCP = "MCP servers"
    const val SKILLS = "Skills"
    const val PERSONA = "Persona"
    const val MEMORY = "Memory"
    const val PROXY = "Network proxy"
    const val PACE = "Operating pace"
    const val WEB_SEARCH = "Web search"
    const val ENV_VARS = "Environment variables"
    const val IMAGE_MODEL = "Image model"
    const val VIDEO_MODEL = "Video model"
    const val ADVANCED_MODEL = "Advanced model settings"
    const val LANGUAGE = "Language"
    const val FLOATING = "Floating capsule"
    const val CONNECT = "Connect a computer"
    const val NOTIFICATIONS = "Read notifications"
    const val DEV = "Developer options"
    const val DIAGNOSTICS = "Diagnostics"
    const val RUN_RECORDS = "Run records"
    const val KEEPALIVE = "Keep-alive"
    const val BACKUP_ZIP = "Portable backup"
    const val IMAGE_GEN = "Generate image"
    const val VIDEO_GEN = "Generate video"
    const val VISION_ROUTING = "Vision routing"
    const val CAPSULE_SETTINGS = "Capsule settings"
    const val SKIP_ADS = "Skip splash ads"
    const val TOKEN = "Token usage"
    const val VOICE = "Voice catalog"
    const val VOICE_HUB = "Voice \u00b7 hub"
    const val SPEECH_MODELS = "Speech models"
    const val VOICE_MODEL = "Voice model"
    const val VOICE_SERVICES = "Voice services"
    const val VOICE_PACKS = "Voice packs"
    const val REALTIME_VOICE = "Realtime voice"
    const val APP_ACCESS = "App access"
    const val PLUGINS = "Plugins"
    const val RUNTIME = "Runtime"
    const val FOLDER = "Folder access"
    const val DEVICE_DIRECTORIES = "Device directories"
    const val BACKUP = "Backup & data"
    const val STORAGE = "Storage & cleanup"
    const val TOUR = "Getting started tour"
    const val COMPUTER = "Start from a computer"
    const val SHIZUKU = "Shizuku"
    const val ROOT = "Root"
    const val MESSAGING = "Messaging channels"
    const val SOURCE = "Source code"
    const val GUIDE = "Guide"
    const val RELEASES = "Release notes"
    /** One-tap in-app update: check, download, verify, hand to Android's installer. */
    const val UPDATE = "Update"
    const val DOWNLOAD = "Download sources"
    const val FEEDBACK = "Send feedback"

    /**
     * Every key that has a real page (as opposed to the generic placeholder).
     * IMAGE_MODEL / VIDEO_MODEL mount the media generation roots backed by
     * MediaSettingsPorts (A38): with no generation model configured they
     * show their honest "connect a provider" state instead of fabricating
     * results; with one configured they generate for real.
     */
    val all: Set<String> = setOf(
        VOICE_HUB, SPEECH_MODELS, VOICE_MODEL, VOICE_SERVICES, VOICE_PACKS, REALTIME_VOICE,
        MCP, SKILLS, PERSONA, MEMORY, PROXY, PACE, WEB_SEARCH, ENV_VARS,
        ADVANCED_MODEL, FLOATING, CONNECT, NOTIFICATIONS, DEV, SKIP_ADS, TOKEN, VOICE,
        APP_ACCESS, PLUGINS, RUNTIME, FOLDER, DEVICE_DIRECTORIES, BACKUP, STORAGE, TOUR, COMPUTER, SHIZUKU, ROOT, MESSAGING,
        SOURCE, GUIDE, RELEASES, DOWNLOAD, FEEDBACK, LANGUAGE, IMAGE_MODEL, VIDEO_MODEL, UPDATE,
        // Host-integration mounts (2026-12-15 wave): each key below has a
        // real [FeaturePage] branch mounting its root. Kept in `all` so
        // ShiinaApp's Route.Feature gate accepts them instead of falling
        // back to the placeholder page.
        DIAGNOSTICS, RUN_RECORDS, KEEPALIVE, BACKUP_ZIP, IMAGE_GEN, VIDEO_GEN,
        VISION_ROUTING, CAPSULE_SETTINGS,
    )
}

/** Routes every settings row that used to open a mock placeholder to a real page. */
@Composable
fun FeaturePage(
    feature: String,
    state: SettingsState,
    onBack: () -> Unit,
    /** Polish (P225): channel id from a `Messaging channels#<id>` deep link; opens that editor. */
    channelId: String? = null,
    /** Polish (P225 in-page focus): focus key from a `<feature>#focus:<key>` deep link. */
    focusKey: String? = null,
    // P146 "write this down": host-supplied (chat context owner fills the
    // composer from the last user instruction); null keeps the honest
    // unavailable label on the Skills page.
    onDraftFromChat: ((String) -> Unit)? = null,
    /** D3/M15-M16: the media model pages open the shared add-provider catalogue here. */
    onOpenAddProvider: (() -> Unit)? = null,
    /** D3/M16: "open the generate page" from a media model page. */
    onOpenFeature: ((String) -> Unit)? = null,
    /** DeviceDirectories rows open in Files (SAF tree URI / absolute path); null = rows inert. */
    onOpenDirectory: ((String) -> Unit)? = null,
    /** Connect hub (#84/#103/#104/#105): the holder the hub's server card and sections read; null = honest no-holder state. */
    remoteHost: com.example.shiina.remoteapp.RemoteHostHolder? = null,
    /** Connect hub: the computer task-log entry; null = entry hidden. */
    onOpenTaskLog: (() -> Unit)? = null,
    /** Unified "Language & appearance" page (#65/#66): FEATURE.LANGUAGE
     *  aliases to it so the Feature key lands on the one grouped page
     *  (theme/accent + inline language picker). The host supplies the
     *  AppearancePage invocation because theme mode/accent/background
     *  state live in ShiinaRoot; null keeps the standalone picker page. */
    onOpenLanguageAppearance: (() -> Unit)? = null,
    /** Checklist #85 (#IMP-065): the one Read notifications page's "Needs you"
     *  rows open today's hint talk through this host callback (ShiinaApp owns
     *  navigation + ChatState, same as the capsule's onOpenHints). Null keeps
     *  the rows inert (honest no-host state). */
    onOpenHints: (() -> Unit)? = null,
    /** Checklist #56: Advanced model settings opens the shared role picker
     *  (Vision / Light) through this host callback; the host owns the
     *  RolePicker route. Null keeps those rows inert (honest no-host state). */
    onOpenRole: ((String) -> Unit)? = null,
    /** Checklist #98/#99/#102: host override for the external-link Feature
     *  keys (SOURCE/DOWNLOAD/FEEDBACK). Null keeps the fallback in
     *  [ExternalLinkRedirect]: SettingsLinks.open once, then onBack. */
    onOpenExternalLink: ((LinkResult) -> Unit)? = null,
) {
    val context = LocalContext.current
    when (feature) {
        Feature.MCP -> McpServersPage(context, onBack)
        Feature.SKILLS -> SkillsRoot(onBack, onDraftFromChat = onDraftFromChat)
        Feature.PERSONA -> PersonaPage(context, state, onBack)
        Feature.MEMORY -> MemoryRoot(onBack)
        Feature.PROXY -> NetworkProxyPage(context, onBack)
        // Checklist #79: one pace owner — the pace-only Phone operations
        // page (global radios + per-app section, phoneops/PhoneOpsRoot).
        // PACE stays a resolvable alias key so saved stacks / deep links
        // keep landing on the same page; the duplicate SingleChoicePage
        // radios writing the same SettingsPrefs field are gone. The
        // operating_pace focus key scrolls the global radios into view.
        Feature.PACE -> com.example.shiina.phoneops.PhoneOpsRoot(
            state = state, onBack = onBack,
            focusKey = com.example.shiina.settings2.SettingsFocusKey.OPERATING_PACE,
        )
        // P49: the parity root supersets the old mode-only choice page (same
        // persisted Off/Built-in/Provider radios writing SettingsPrefs,
        // plus endpoint + search-service/key store ChatLoopRunner builds from).
        Feature.WEB_SEARCH -> com.example.shiina.settings2.WebSearchRoot(onBack = onBack)
        Feature.ENV_VARS -> com.example.shiina.settings2.EnvVarsRoot(onBack = onBack)
        // M16: the image/video rows open the model pages (one group per provider,
        // a try action per model, and the media-only vendors' own key page); the
        // generation roots stay reachable from there (IMAGE_GEN / VIDEO_GEN).
        Feature.IMAGE_MODEL -> com.example.shiina.media.ImageModelPage(
            onBack = onBack,
            onAddProvider = onOpenAddProvider,
            onGenerate = onOpenFeature?.let { open -> { open(Feature.IMAGE_GEN) } },
        )
        Feature.VIDEO_MODEL -> com.example.shiina.media.VideoModelPage(
            onBack = onBack,
            onAddProvider = onOpenAddProvider,
            onGenerate = onOpenFeature?.let { open -> { open(Feature.VIDEO_GEN) } },
        )
        Feature.IMAGE_GEN -> ImageGenRoot(onBack = onBack, provider = remember(context) { MediaSettingsPorts.imagePort(context) })
        Feature.VIDEO_GEN -> VideoGenRoot(onBack = onBack, provider = remember(context) { MediaSettingsPorts.videoPort(context) })
        Feature.VISION_ROUTING -> VisionRoutingRoot(onBack)
        // Checklist #65/#66: one "Language & appearance" page — the LANGUAGE
        // key stays as an alias so deep links / host targets keep resolving,
        // but it lands on the unified AppearancePage (the host supplies
        // it; see onOpenLanguageAppearance). No host supplied → the
        // standalone picker page (same content, its own scroll).
        Feature.LANGUAGE -> {
            val openUnified = onOpenLanguageAppearance
            if (openUnified != null) {
                LaunchedEffect(openUnified) { openUnified() }
                // Placeholder until the host push lands (one frame).
                PlainPage(title = "Language & appearance", onBack = onBack) {}
            } else {
                LanguagePickerPage(state, onBack)
            }
        }
        Feature.FLOATING -> CapsuleSettingsHostPage(onBack, focusKey = focusKey)
        Feature.CAPSULE_SETTINGS -> CapsuleSettingsRoot(onBack, focusKey = focusKey)
        Feature.CONNECT -> com.example.shiina.mcpbridge.ConnectHubRoot(
            onBack = onBack,
            remoteHost = remoteHost,
            onOpenTaskLog = onOpenTaskLog,
            settingsState = state,
        )
        // Checklist #85: ONE Read notifications page — switch, Access
        // deep-links, read-apps picker, producer + diagnostics sections,
        // Needs you / Digest / Catch-up / Rules / Recorded in one scroll.
        // No in-page diag swap (the old showDiag -> ProactiveDiagRoot swap is
        // gone; the sections are on this page) and no orphaned second page
        // (NotificationCenterRoot delegates to ProactiveRoot; mounted here).
        Feature.NOTIFICATIONS -> com.example.shiina.notifications.NotificationCenterRoot(onBack = onBack, onOpenHints = onOpenHints, focusKey = focusKey)
        Feature.DEV -> DeveloperOptionsHostPage(context, onBack)
        Feature.DIAGNOSTICS -> DiagnosticsSheetRoot(onBack)
        Feature.RUN_RECORDS -> RunRecordsRoot(onBack)
        Feature.KEEPALIVE -> KeepAliveRoot(onBack)
        // Checklist #90/#91: one Backup page (BackupHubRoot) — the local
        // engine and the portable-zip engine are two sections in one
        // scroll, not an entry-step swap. BACKUP_ZIP stays as an alias
        // key so deep links keep resolving to the same page.
        Feature.BACKUP_ZIP -> BackupHubRoot(onBack)
        Feature.STORAGE -> com.example.shiina.settings.StorageCleanupRoot(onBack)
        Feature.TOUR -> com.example.shiina.setup.OnboardingTourRoot(onBack = onBack, onDone = onBack)
        // Checklist #93: one splash-skip owner — the Phone control group
        // (phoneops/PhoneSplashAndScreenOffSection, mounted here under
        // its Phone control title with the splash_skip focus key).
        // SKIP_ADS stays a resolvable alias key so saved stacks / deep
        // links keep landing on the same switch; the duplicate
        // TogglePage writing the same SettingsPrefs field is gone.
        Feature.SKIP_ADS -> {
            var splashFocusY by remember { mutableStateOf<Float?>(null) }
            PlainPage(
                title = "Phone control", onBack = onBack,
                focusKey = com.example.shiina.settings2.SettingsFocusKey.SPLASH_SKIP,
                focusTargetY = splashFocusY,
            ) {
                // Same host-scoped section PhoneControlRoot mounts (#69/#70):
                // skip-splash switch plus screen-off/lock group, same
                // persisted fields and credential confirmations verbatim.
                com.example.shiina.phoneops.PhoneSplashAndScreenOffSection(
                    focusKey = com.example.shiina.settings2.SettingsFocusKey.SPLASH_SKIP,
                    onFocusPosition = { splashFocusY = it },
                )
            }
        }
        Feature.TOKEN -> TokenUsagePage(context, onBack)
        Feature.VOICE -> VoiceCatalogPage(context, onBack)
        Feature.VOICE_HUB -> VoiceHubPage(onBack)
        // M20: the speech page is the redesigned Off / This phone / one group per
        // provider list; M19: read aloud is its own page (off, this phone,
        // providers, add provider, when to read, plus the reader).
        Feature.SPEECH_MODELS -> com.example.shiina.voice.SpeechInputScreen(onBack)
        Feature.VOICE_MODEL -> com.example.shiina.voice.ReadAloudScreen(onBack)
        Feature.VOICE_SERVICES -> com.example.shiina.voice.VoiceServicesScreen(onBack)
        Feature.VOICE_PACKS -> com.example.shiina.voice.VoicePacksRoot(onBack)
        Feature.REALTIME_VOICE -> com.example.shiina.voice.RealtimeVoiceScreen(onBack)
        Feature.APP_ACCESS -> AppAccessPage(context, onBack)
        // Checklist #98/#99/#102: SOURCE/DOWNLOAD/FEEDBACK are external
        // links, not pages. The About "Project" rows now open them
        // directly via SettingsLinks.open (SettingsScreens AboutPage);
        // these keys stay in Feature.all so saved stacks / UiCommands
        // `open_*` / open_feature_* keep resolving, and landing here
        // re-opens the target once and pops straight back (no LinkPage
        // hop: no auto-open page, no "Open again" button). A host that
        // does not want the pop supplies onOpenExternalLink to own it.
        Feature.SOURCE -> ExternalLinkRedirect(SettingsLinks.sourceCode(), onOpenExternalLink, onBack)
        Feature.GUIDE -> KnowledgeRoot(onBack)
        // Checklist #101: one update pipeline. UPDATE and RELEASES both
        // mount UpdateAppPage (the one-tap, service-download page that
        // verifies the APK signature before handing to the installer);
        // the former Releases-only section (in-page download, no
        // signature gate, manual asset picker) is gone. Both keys stay
        // as resolvable aliases so saved stacks / deep links / open_*
        // commands keep landing on the same page. The mirrors entry is
        // opened in-page from the Update page's row (see ReleasesPage).
        Feature.RELEASES -> ReleasesPage(onBack)
        Feature.UPDATE -> UpdateAppPage(onBack)
        Feature.DOWNLOAD -> ExternalLinkRedirect(SettingsLinks.downloadSources(), onOpenExternalLink, onBack)
        Feature.FEEDBACK -> ExternalLinkRedirect(SettingsLinks.sendFeedback(), onOpenExternalLink, onBack)
        Feature.PLUGINS -> PluginsPage(context, onBack)
        Feature.RUNTIME -> RuntimePage(context, onBack, focusKey = focusKey)
        // Checklist #74: one folder-grant owner, one canonical title.
        // "Folder access" (FOLDER) stays as a resolvable alias key so saved
        // stacks / deep links / open_* commands keep landing here, but both
        // keys mount the same page under the canonical "Device directories"
        // title (no per-key title override).
        Feature.FOLDER, Feature.DEVICE_DIRECTORIES -> com.example.shiina.settings2.DeviceDirectoriesRoot(onBack = onBack, onOpenDirectory = onOpenDirectory)
        // Checklist #90/#91: one Backup page (BackupHubRoot) — the local
        // engine and the portable-zip engine are two sections in one
        // scroll, not an entry-step swap. BACKUP_ZIP stays as an alias
        // key so deep links keep resolving to the same page.
        Feature.BACKUP -> BackupHubRoot(onBack)
        Feature.COMPUTER -> com.example.shiina.mcpbridge.ConnectHubRoot(
            onBack = onBack,
            remoteHost = remoteHost,
            onOpenTaskLog = onOpenTaskLog,
            settingsState = state,
            focusKey = focusKey,
        )
        Feature.SHIZUKU -> ShizukuPage(context, onBack, focusKey = focusKey)
        Feature.ROOT -> com.example.shiina.settings.ui.RootScreen(onBack = onBack)
        Feature.MESSAGING -> com.example.shiina.channels.ChannelSetupRoot(onBack, channelId = channelId)
        Feature.ADVANCED_MODEL -> AdvancedModelPage(context, state, onBack, onOpenPersona = { onOpenFeature?.invoke(Feature.PERSONA) ?: onBack() }, onOpenRole = onOpenRole)
        else -> HonestPage(feature.ifBlank { "Shiina" }, "This screen is not part of the Shiina build.", onBack)
    }
}

// ---------------------------------------------------------------- host-integration pages

/**
 * Floating capsule (P171–P180): the capsule's own settings root
 * (master switch via CapsuleStateHolder.fireSetEnabled, shortcut slots,
 * overlay permission). The host registers its actions in ShiinaApp, so
 * the switch now really starts/stops the overlay service.
 */
@Composable
private fun CapsuleSettingsHostPage(onBack: () -> Unit, focusKey: String? = null) {
    CapsuleSettingsRoot(onBack, focusKey = focusKey)
}

/**
 * Developer options (P234): the diagnostics root whose switches persist to
 * diag/dev-options.json. ChatLoopRunner reads verboseLoopLog +
 * recordRunHistory per run; the other two switches stay preference-only
 * until a reader exists (mock location, screenshot capture).
 */
@Composable
private fun DeveloperOptionsHostPage(context: Context, onBack: () -> Unit) {
    DeveloperOptionsRoot(onBack)
}

// ---------------------------------------------------------------- real pages

@Composable
private fun McpServersPage(context: Context, onBack: () -> Unit) {
    // Checklist #76: one MCP home. The full editor (transport choice,
    // sealed headers/OAuth token, real probe, delete confirm) in
    // McpServersRoot/McpServerStore is the only editor; servers saved by
    // the former simple name+URL page are migrated losslessly into that
    // store once (see McpServerStore.migrateFromLegacy) before it shows,
    // so nothing disappears on upgrade. The simple page body is gone.
    var migrated by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching { com.example.shiina.mcpbridge.McpServerStore.migrateFromLegacy(context) }
        }
        migrated = true
    }
    if (migrated) {
        com.example.shiina.mcpbridge.McpServersRoot(onBack)
        return
    }
    PlainPage(title = Feature.MCP, onBack = onBack) {
        Text(
            "Loading servers\u2026", style = ShiinaType.Body,
            color = LocalShiinaColors.current.ink3,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun ReleasesPage(onBack: () -> Unit) {
    // Checklist #101: Releases is no longer a second update pipeline.
    // It mounts the one Update page (UpdateAppPage) under the Releases
    // title key, with the mirrors editor swapped in-page when its row
    // is tapped - same swap the former section did, now over the
    // canonical page. Deep links / saved stacks land here unchanged.
    var showMirrors by remember { mutableStateOf(false) }
    // IMP-073: system Back closes the inline mirrors editor instead of popping Releases.
    androidx.activity.compose.BackHandler(enabled = showMirrors) { showMirrors = false }
    if (showMirrors) {
        UpdateMirrorsRoot(onBack = { showMirrors = false })
        return
    }
    UpdateAppPage(onBack = onBack, onOpenMirrors = { showMirrors = true })
}

/**
 * Checklist #77: the one persona save. Normalizes a blank name to the
 * snapshot default ("Default" — the same sentinel the chat prompt checks
 * for), writes both prefs keys through the single snapshot write path so
 * the persisted document can never carry a name with a stale body (or
 * vice versa), and mirrors both into [state] so the Settings home row
 * reads back what the chat loop reads. Called only by [PersonaPage] —
 * AdvancedModelPage lost its duplicate editor (see there).
 */
private fun savePersona(context: Context, state: SettingsState, name: String, text: String): String {
    val normalized = name.ifBlank { "Default" }
    SettingsPrefs.setPersonaName(context, normalized)
    SettingsPrefs.setPersonaText(context, text)
    state.personaName = normalized
    state.personaText = text
    return normalized
}

@Composable
private fun PersonaPage(context: Context, state: SettingsState, onBack: () -> Unit) {
    var name by remember { mutableStateOf(SettingsPrefs.getPersonaName(context)) }
    var text by remember { mutableStateOf(SettingsPrefs.getPersonaText(context)) }
    PlainPage(title = Feature.PERSONA, onBack = onBack) {
        GroupLabel("Assistant persona")
        GroupCard {
            PrefTextField("Name", name) { name = it }
            PrefTextField("Persona instructions", text, singleLine = false) { text = it }
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Save", {
            val normalized = savePersona(context, state, name, text)
            name = normalized
        }, large = false)
        FooterNote("Saved on this device; used as Shiina's identity in new chats.")
    }
}

/**
 * Checklist #78: the one Network proxy editor. Before: the generic
 * text-pref page accepted any text, so a malformed address was sealed
 * verbatim and then silently ignored downstream (NetProxy parses to
 * null = no proxy). Now the field is validated with the same parser
 * the runtime uses ([com.example.shiina.core.net.ProxyAddress.valid]):
 * a non-blank value that does not parse cannot be saved, and the
 * error says why. Blank saves as clear (same as the old Clear button).
 * Storage is unchanged: [SettingsPrefs.setNetworkProxy] (sealed
 * snapshot + NetProxy.changed() pool eviction) — no new keys/formats.
 * The field stays plain text while editing (the user is typing the
 * whole URL, credentials included); the Advanced hub row shows the
 * credential-free display form instead (see proxyRowValue).
 */
@Composable
private fun NetworkProxyPage(context: Context, onBack: () -> Unit) {
    var value by remember { mutableStateOf(SettingsPrefs.getNetworkProxy(context) ?: "") }
    var saved by remember { mutableStateOf(SettingsPrefs.getNetworkProxy(context)) }
    val trimmed = value.trim()
    val valid = com.example.shiina.core.net.ProxyAddress.valid(trimmed)
    PlainPage(title = Feature.PROXY, onBack = onBack) {
        GroupCard {
            com.example.shiina.ui.components.LabeledField(
                "Proxy address (e.g. http://host:port)",
                value,
                { value = it },
                monospace = true,
            )
        }
        if (!valid) {
            Text(
                "Not a valid proxy address. Use scheme://host:port — http, https, socks5 or socks5h, " +
                    "with your username and password before the @ if the proxy needs them.",
                style = ShiinaType.Caption, color = LocalShiinaColors.current.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Save", {
            SettingsPrefs.setNetworkProxy(context, trimmed.ifBlank { null })
            saved = trimmed.ifBlank { null }
        }, enabled = valid, large = false)
        if (saved != null) {
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Clear", {
                SettingsPrefs.setNetworkProxy(context, null)
                value = ""
                saved = null
            }, large = false)
        }
        FooterNote(
            "Saved on this device; applies to model and web requests. " +
                "Addresses on this phone or your local network always connect directly. " +
                "An https proxy is used only by commands inside the sandbox, not by Shiina's own connections."
        )
    }
}

@Composable
private fun PluginsPage(context: Context, onBack: () -> Unit) {
    // Checklist #94: the summary page duplicated the registry list and
    // added a hop ("Manage plugins") before import/enable. Mount the
    // registry directly; its disclosure consent before first enable
    // (capabilities shown, explicit Enable) is preserved unchanged.
    com.example.shiina.pluginsapp.PluginRegistryRoot(onBack = onBack)
}

@Composable
private fun RuntimePage(context: Context, onBack: () -> Unit, focusKey: String? = null) {
    // A37 + checklist #95: one Runtime page — status, networking switch,
    // workspaces and clear in a single scroll (no facts→settings swap).
    // The app sandbox port is SandboxPortImpl (files/), shared by
    // ShiinaApp's TerminalRoot and forwarded to ChatLoopRunner.
    val sandboxPortPresent = remember {
        runCatching { Class.forName("com.example.shiina.files.SandboxPortImpl") }.isSuccess
    }
    val sandboxPort = remember(context) { com.example.shiina.files.SandboxPortImpl(context.applicationContext) }
    var networkOn by remember(context) { mutableStateOf(sandboxPort.networkAllowed()) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var workspaces by remember(context) { mutableStateOf<List<java.io.File>?>(null) }
    var workspaceBytes by remember(context) { mutableStateOf<Long?>(null) }
    var clearedMsg by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    // IMP-073: system Back cancels the inline clear-confirm instead of popping Runtime.
    androidx.activity.compose.BackHandler(enabled = confirmClear) { confirmClear = false }
    androidx.compose.runtime.LaunchedEffect(context) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val root = java.io.File(context.filesDir, "workspaces")
            workspaces = root.listFiles()?.sortedBy { it.name }.orEmpty()
            workspaceBytes = com.example.shiina.settings.AppFacts.dirSize(java.io.File(context.filesDir, "workspace"))
        }
    }
    var runtimeFocusY by remember { mutableStateOf<Float?>(null) }
    val runtimeFocusRequester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    PlainPage(title = Feature.RUNTIME, onBack = onBack, focusKey = focusKey, focusTargetY = runtimeFocusY, focusRequester = runtimeFocusRequester) {
        GroupCard(
            modifier = Modifier.settingsFocus(com.example.shiina.settings2.SettingsFocusKey.SANDBOX_NETWORK, focusKey, { runtimeFocusY = it }, runtimeFocusRequester),
        ) {
            if (sandboxPortPresent) {
                ListRow("Sandbox runtime", subtitle = "App sandbox port is present on this build.", value = "Present", chevron = false, first = true)
            } else {
                ListRow(
                    "Sandbox runtime",
                    subtitle = "Not included in this build: the core sandbox contract exists, but no app port is wired, so files and scripts cannot run yet.",
                    value = "Not included", chevron = false, first = true,
                )
            }
            ListRow("Workspace", subtitle = "filesDir/workspace", value = workspaceBytes?.let { com.example.shiina.settings.AppFacts.formatBytes(it) } ?: "Reading…", chevron = false)
            ListRow(
                title = "Allow sandbox networking",
                subtitle = "Commands in the Linux sandbox can reach the internet (DNS, downloads, APIs).",
                chevron = false,
                trailing = {
                    com.example.shiina.ui.components.ShiinaSwitch(
                        checked = networkOn,
                        onCheckedChange = { on ->
                            networkOn = on
                            scope.launch(kotlinx.coroutines.Dispatchers.IO) { sandboxPort.setNetworkAllowed(on) }
                        },
                    )
                },
            )
        }
        GroupLabel("Workspaces (filesDir/workspaces)")
        GroupCard(
            modifier = Modifier.settingsFocus(com.example.shiina.settings2.SettingsFocusKey.SANDBOX_USAGE, focusKey, { runtimeFocusY = it }, runtimeFocusRequester),
        ) {
            val entries = workspaces
            when {
                entries == null -> ListRow("Reading…", first = true, chevron = false)
                entries.isEmpty() -> ListRow(
                    "No workspaces yet",
                    subtitle = "Nothing has created a workspace folder on this phone.",
                    first = true, chevron = false,
                )
                else -> entries.forEachIndexed { idx, entry ->
                    ListRow(
                        title = entry.name,
                        value = com.example.shiina.settings.AppFacts.formatBytes(if (entry.isDirectory) com.example.shiina.settings.AppFacts.dirSize(entry) else entry.length()),
                        first = idx == 0, chevron = false,
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (confirmClear) {
            GroupCard(
                modifier = Modifier.settingsFocus(com.example.shiina.settings2.SettingsFocusKey.SANDBOX_RESET, focusKey, { runtimeFocusY = it }, runtimeFocusRequester),
            ) {
                ListRow(
                    "Clear all workspace files?",
                    subtitle = "Deletes filesDir/workspace contents. Conversations and settings stay.",
                    first = true, chevron = false,
                )
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Clear workspace files", {
                scope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val ws = java.io.File(context.filesDir, "workspace")
                    val ok = runCatching {
                        ws.listFiles()?.forEach { it.deleteRecursively() }
                        workspaceBytes = com.example.shiina.settings.AppFacts.dirSize(ws)
                        workspaces = java.io.File(context.filesDir, "workspaces").listFiles()?.sortedBy { it.name }.orEmpty()
                        true
                    }.getOrDefault(false)
                    clearedMsg = if (ok) "Workspace cleared." else "Clear failed — some files could not be deleted."
                    confirmClear = false
                }
            }, large = false)
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Keep files", { confirmClear = false }, large = false)
        } else {
            Box(
                modifier = Modifier.settingsFocus(com.example.shiina.settings2.SettingsFocusKey.SANDBOX_RESET, focusKey, { runtimeFocusY = it }, runtimeFocusRequester),
            ) {
            ShiinaButton("Clear workspace files…", { confirmClear = true }, large = false)
            }
        }
        clearedMsg?.let { FooterNote(it) }
        FooterNote("Read from this build's wiring and this phone's filesDir, not from a fixture.")
    }
}

@Composable
private fun ShizukuPage(context: Context, onBack: () -> Unit, focusKey: String? = null) {
    // P99: live Shizuku state from the controller (installed/running/permission);
    // "prefer Shizuku" is the Auto transport (ready Shizuku wins, wireless
    // debugging is the fallback; "don't turn on wireless debugging" follows
    // when Shizuku is ready). Grant/open-app goes through the controller.
    val phone = remember(context) { com.example.shiina.cap.phone.PhoneServices.of(context) }
    val shizukuState by phone.shellManager.shizuku.state.collectAsState()
    LaunchedEffect(Unit) { phone.shellManager.refreshShizukuAsync() }
    val statusLine = when {
        !shizukuState.installed -> PhoneSetupCopyShizukuNotInstalled
        !shizukuState.running -> PhoneSetupCopyShizukuNotRunning
        !shizukuState.permissionGranted -> PhoneSetupCopyShizukuPermNeeded
        else -> PhoneSetupCopyShizukuReady
    }
    var shizukuFocusY by remember { mutableStateOf<Float?>(null) }
    val shizukuFocusRequester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    PlainPage(title = Feature.SHIZUKU, onBack = onBack, focusKey = focusKey, focusTargetY = shizukuFocusY, focusRequester = shizukuFocusRequester) {
        GroupCard(
            modifier = Modifier.settingsFocus(com.example.shiina.settings2.SettingsFocusKey.SHIZUKU, focusKey, { shizukuFocusY = it }, shizukuFocusRequester),
        ) {
            ListRow("Status", value = statusLine, chevron = false, first = true)
            ListRow(
                "Helper transport",
                subtitle = if (shizukuState.ready) "Shizuku is ready, so Shiina starts the helper via Shizuku and does not turn on wireless debugging."
                else "Shizuku is not ready yet; Shiina falls back to wireless debugging / root / USB.",
                value = if (shizukuState.ready) "Shizuku" else "Wireless debugging", chevron = false,
            )
        }
        Spacer(Modifier.height(8.dp))
        ShiinaButton(
            if (shizukuState.running && !shizukuState.permissionGranted) "Grant permission / open Shizuku" else "Open Shizuku",
            { phone.shellManager.shizuku.openGrantPermissionOrApp(context) },
            large = false,
        )
    val self by phone.selfHostedShizuku.state.collectAsState()
    LaunchedEffect(Unit) { phone.selfHostedShizuku.refresh() }
    ShiinaButton(
        if (self.autoStart) "Auto-start Shizuku: on (tap to turn off)" else "Auto-start Shizuku: off (tap to turn on)",
        { phone.selfHostedShizuku.setAutoStart(!self.autoStart) },
        large = false,
    )
    Spacer(Modifier.height(6.dp))
    ShiinaButton(
        if (self.busy) "Working…" else "Prepare self-start (one-time ADB approval)",
        { phone.selfHostedShizuku.prepare() },
        large = false,
    )
    Spacer(Modifier.height(6.dp))
    ShiinaButton(
        if (self.busy) "Working…" else "Start Shizuku without PC",
        { phone.selfHostedShizuku.start() },
        large = false,
    )
    if (self.lastMessage != null) {
        Text(self.lastMessage ?: "", style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3)
    }
    Text(
        "Self-start uses Shiina's own Keystore ADB key and Shizuku's rish loader — no PC needed once prepared. " +
            "After a reboot the PC may need one 'adb tcpip 5555' to put adbd in TCP mode again (EMUI does not let an app set persist.adb.tcp.port); if the port is already open, Shiina comes back by itself.",
        style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3,
    )
    FooterNote("State comes from the Shizuku binder (package moe.shizuku.privileged.api).")
    }
}

private const val PhoneSetupCopyShizukuNotInstalled = "Not installed"
private const val PhoneSetupCopyShizukuNotRunning = "Installed · Not running"
private const val PhoneSetupCopyShizukuPermNeeded = "Running · Permission needed"
private const val PhoneSetupCopyShizukuReady = "Running · Permission granted"

@Composable
private fun AdvancedModelPage(
    context: Context,
    state: SettingsState,
    onBack: () -> Unit,
    onOpenPersona: () -> Unit,
    onOpenRole: ((String) -> Unit)? = null,
) {
    // A37: only persisted fields that are actually consumed show controls.
    // Consumed: operating pace (persisted via SettingsPrefs; ChatLoopRunner
    // does not read it yet, so it stays labelled), and the global thinking
    // effort (P58: consumed at build via ThinkingChoice; each chat may
    // override for its next task — precedence stated on the page below).
    // Checklist #77: persona used to be edited here too (name-only, Save
    // persona button) — a second editor for the same SettingsPrefs key.
    // One editor now: PersonaPage (name + instructions) owns the save via
    // savePersona above; this page only links to it.
    // Checklist #56: vision/light used to be split here — vision as only
    // Use-main/None radios, light with no row at all (temperature row claimed
    // "light/backup models" but showed no controls) — while the role system
    // already owns both picks. One picker now: Vision model / Light model
    // ListRows link to RolePickerPage (full provider list, group binding,
    // per-role effort, Use main model / None), same rows as the Models hub.
    // No persistence change: vision (SettingsPrefs.visionChoice) and light
    // (SettingsPrefs.lightModel) keep their keys/formats; temperature still
    // has no key and no consumer, so it stays explained, not faked.
    var pace by remember { mutableStateOf(SettingsPrefs.getOperatingPace(context)) }
    var effort by remember { mutableStateOf(com.example.shiina.chat.ThinkingChoice.globalEffort(context)) }
    PlainPage(title = Feature.ADVANCED_MODEL, onBack = onBack) {
        GroupLabel("Persona")
        GroupCard {
            ListRow(
                title = "Persona",
                subtitle = "Assistant name and instructions",
                icon = ShiinaIcons.Person,
                value = state.personaName.ifBlank { "Default" },
                first = true,
            ) { onOpenPersona() }
        }
        GroupLabel("Models")
        GroupCard {
            // Vision: same live value/display as the Models hub row.
            if (state.visionChoice == "None" || state.visionChoice == "Use main model" || state.visionChoice.isBlank()) {
                ListRow("Vision model", icon = ShiinaIcons.Visibility, value = state.visionChoice.ifBlank { "Use main model" }, first = true) { onOpenRole?.invoke("Vision model") }
            } else {
                ListRow("Vision model", subtitle = state.visionChoice, icon = ShiinaIcons.Visibility, first = true) { onOpenRole?.invoke("Vision model") }
            }
            // Light: SettingsPrefs.lightModel (no SettingsState field);
            // null = follow main, shown exactly as RolePickerPage does.
            val lightPick = SettingsPrefs.getLightModel(context)
            ListRow(
                "Light model",
                subtitle = "Fast, cheap tasks (routing, summaries)",
                icon = ShiinaIcons.Sparkles,
                value = lightPick ?: "Use main model",
            ) { onOpenRole?.invoke("Light model") }
        }
        GroupLabel("Operating pace")
        GroupCard {
            listOf("Standard", "Careful", "Slow").forEachIndexed { idx, p ->
                RadioRow(p, null, selected = pace == p, plain = true, first = idx == 0) { pace = p; SettingsPrefs.setOperatingPace(context, p); state.operatingPace = p }
            }
        }
        FooterNote("Saved on this device. ChatLoopRunner does not read pace yet, so it does not change run speed today.")
        // P58 global thinking effort: the default every chat follows; the
        // in-chat dialog (+ sheet) overrides it for the next task only.
        // Checklist #56 precedence (stated on the page before merging):
        // per-chat choice > this global default > model's own default;
        // per-role effort (Vision/Light pickers) overrides for that role.
        GroupLabel("Thinking effort")
        GroupCard {
            val levels = listOf<String?>(
                null, "none", "minimal", "low", "medium", "high", "xhigh", "max",
            )
            levels.forEachIndexed { idx, level ->
                RadioRow(
                    com.example.shiina.chat.thinkingEffortLabel(level),
                    null,
                    selected = effort == level,
                    plain = true,
                    first = idx == 0,
                ) {
                    effort = level
                    com.example.shiina.chat.ThinkingChoice.setGlobalEffort(context, level)
                }
            }
        }
        FooterNote(
            "Precedence: this chat's pick (from the + sheet) wins for its next task only, " +
                "then this global default applies; with neither set, the model uses its own default. " +
                "Vision and Light use the effort set in their model pickers. " +
                "Applies to the main model by default; Anthropic/Gemini models only take levels their provider declares."
        )
        GroupCard {
            ListRow(
                "Temperature · light/backup models",
                subtitle = "Not in SettingsPrefs and not consumed by ProviderModelFactory.build, so no toggles are shown for them.",
                chevron = false, first = true,
            )
        }
    }
}

// Connect hub (#84/#103/#104/#105): the former ConnectComputerPage body is
// removed (dead duplicate) — CONNECT/COMPUTER mount ConnectHubRoot above,
// whose ComputerSection carries these facts and commands.

// Backup hub (#90/#91): the former BackupPage body is removed — BACKUP and
// BACKUP_ZIP both mount BackupHubRoot (backup/BackupHubRoot.kt), whose
// On-this-phone / Portable-file sections carry the local-engine list and
// actions and the portable-zip export/import, with RestoreGate + storage
// as their own sections on the same page.


// A40: the former DeveloperOptionsPage body is removed (dead duplicate).
// Feature.DEV mounts DeveloperOptionsRoot (diagnostics/) above; the
// device/diagnostics facts that page showed live in SelfCheck + Diagnostics.

@Composable
private fun TokenUsagePage(context: Context, onBack: () -> Unit) {
    // Checklist #92: the former third "Summary" row restated these two
    // rows verbatim via usageLabel(tokenCalls, tokenTotal) — the same
    // numbers. One display of the facts now: Calls + Tokens. There is
    // still one counter: this page, the Models hub Token usage row
    // (SettingsScreens) and ConversationUsageSheet's saved totals all
    // read the same SettingsPrefs tally (usageLabel keeps serving the
    // hub row; below the numbers are formatted the same way).
    val s = SettingsPrefs.load(context)
    val callsFmt = String.format(java.util.Locale.US, "%,d", s.tokenCalls)
    val tokensFmt = String.format(java.util.Locale.US, "%,d", s.tokenTotal)
    // IMP-187: budgets. Blank = unlimited. At 80% of the per-run token
    // budget the model is told to wrap up with a summary; at the monthly
    // cap new sends are refused.
    var runBudget by remember { mutableStateOf(SettingsPrefs.getRunTokenBudget(context)?.toString() ?: "") }
    var monthlyBudget by remember { mutableStateOf(SettingsPrefs.getMonthlyTokenBudget(context)?.toString() ?: "") }
    var costBudget by remember { mutableStateOf(SettingsPrefs.getRunCostBudget(context) ?: "") }
    PlainPage(title = Feature.TOKEN, onBack = onBack) {
        GroupCard {
            ListRow("Calls", value = callsFmt, chevron = false, first = true)
            ListRow("Tokens", value = tokensFmt, chevron = false)
        }
        GroupLabel("Budgets")
        GroupCard {
            val c = com.example.shiina.ui.theme.LocalShiinaColors.current
            ListRow("Per-run token budget (blank = none)", value = runBudget.ifBlank { "—" }, chevron = false, first = true)
            ListRow("Monthly token budget (blank = none)", value = monthlyBudget.ifBlank { "—" }, chevron = false)
            ListRow("Per-run cost budget, CNY (blank = none)", value = costBudget.ifBlank { "—" }, chevron = false)
            BasicTextField(
                value = runBudget,
                onValueChange = { v ->
                    runBudget = v.filter(Char::isDigit)
                    SettingsPrefs.setRunTokenBudget(context, runBudget.toLongOrNull())
                },
                textStyle = com.example.shiina.ui.theme.ShiinaType.Body.copy(color = c.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Text("Per-run token budget", style = com.example.shiina.ui.theme.ShiinaType.Caption, color = c.ink2)
            BasicTextField(
                value = monthlyBudget,
                onValueChange = { v ->
                    monthlyBudget = v.filter(Char::isDigit)
                    SettingsPrefs.setMonthlyTokenBudget(context, monthlyBudget.toLongOrNull())
                },
                textStyle = com.example.shiina.ui.theme.ShiinaType.Body.copy(color = c.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Text("Monthly token budget", style = com.example.shiina.ui.theme.ShiinaType.Caption, color = c.ink2)
            BasicTextField(
                value = costBudget,
                onValueChange = { v ->
                    costBudget = v.filter { it.isDigit() || it == '.' }
                    SettingsPrefs.setRunCostBudget(context, costBudget.ifBlank { null })
                },
                textStyle = com.example.shiina.ui.theme.ShiinaType.Body.copy(color = c.ink),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                cursorBrush = SolidColor(c.accent),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Text("Per-run cost budget in CNY (DeepSeek tariffs only)", style = com.example.shiina.ui.theme.ShiinaType.Caption, color = c.ink2)
        }
        FooterNote("At 80% of a per-run token budget the model is told to wrap up with a summary. Budgets count reported tokens; the cost cap uses the DeepSeek price range (high end) and is skipped for unpriced models. Monthly sends stop at the cap. A local tally only; Shiina has no billing or usage server.")
    }
}

@Composable
private fun VoiceCatalogPage(context: Context, onBack: () -> Unit) {
    // A39: real installed engines from PackageManager; the picked engine is
    // persisted and is what TtsEngine uses. No fake voices are listed.
    val engines = remember(context) { TtsEngine.installedEngines(context) }
    var chosen by remember(context) { mutableStateOf(SettingsPrefs.getTtsEngine(context)) }
    // A39: one real TtsEngine instance for this page's lifetime — the picker
    // and the Test button share it, so picking an engine is what speaks.
    val tts = remember(context) { TtsEngine(context) }
    val ttsState by tts.state.collectAsState()
    DisposableEffect(tts) { onDispose { tts.shutdown() } }
    var testText by remember { mutableStateOf("") }
    PlainPage(title = Feature.VOICE, onBack = onBack) {
        GroupLabel("Text-to-speech engines")
        GroupCard {
            ListRow("Installed engines", value = DeviceExtras.ttsLabel(engines), chevron = false, first = true)
            if (engines.isEmpty()) {
                ListRow(
                    "No TTS engine found",
                    subtitle = "Install a text-to-speech engine to enable spoken replies.",
                    chevron = false,
                )
            } else {
                engines.forEachIndexed { idx, engine ->
                    RadioRow(
                        engine,
                        subtitle = if (chosen == engine) "Default engine" else "Text-to-speech engine",
                        selected = chosen == engine,
                        plain = true,
                        first = false,
                    ) {
                        chosen = engine
                        SettingsPrefs.setTtsEngine(context, engine)
                    }
                }
                RadioRow("System default", "Let Android choose the engine", selected = chosen == null, plain = true, first = false) {
                    chosen = null
                    SettingsPrefs.setTtsEngine(context, null)
                }
            }
        }
        if (engines.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            GroupLabel("Test voice")
            GroupCard {
                PrefTextField("Text to speak", testText) { testText = it }
                ShiinaButton(
                    "Speak test",
                    { tts.speak(testText) },
                    enabled = testText.isNotBlank(),
                    large = false,
                )
                if (ttsState.speaking) {
                    Text("Speaking…", style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                }
            }
        }
        if (ttsState.error != null) {
            Spacer(Modifier.height(8.dp))
            Text(ttsState.error!!, style = ShiinaType.Caption, color = LocalShiinaColors.current.warn, modifier = Modifier.padding(horizontal = 16.dp))
        }
        if (engines.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                "The picked engine is saved on this device and used by TtsEngine (QUEUE_FLUSH) for spoken replies.",
                style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        FooterNote("Read from the engines installed on this phone.")
    }
}

@Composable
private fun AppAccessPage(context: Context, onBack: () -> Unit) {
    // Checklist #71: the Feature key used to open this read-only 3-row
    // stub while the real App access controls live on Route.AppAccess.
    // One home now: link straight to the real screen.
    PlainPage(title = Feature.APP_ACCESS, onBack = onBack) {
        GroupCard {
            ListRow("Installed apps", value = DeviceExtras.appAccessLabel(DeviceExtras.installedAppCount(context)), chevron = false, first = true)
            ListRow("Accessibility service", value = if (DeviceAccess.granted(context, PhoneAccess.AccessibilityService)) "On" else "Off", chevron = false)
            ListRow("Display over other apps", value = if (DeviceAccess.granted(context, PhoneAccess.Overlay)) "On" else "Off", chevron = false)
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Open App access controls", {
            // Host routing lives in ShiinaApp; this page is feature-scoped,
            // so dispatch the same deep link the shell uses.
            runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("shiina://prompt?text=open_appaccess&send=false"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }, large = false)
        FooterNote("Counts come from Android; Shiina acts only where you grant access. Blocked apps and pace live on the App access screen.")
    }
}

/**
 * Checklist #98/#99/#102 — the LinkPage family is dead; this is what
 * replaces it. SOURCE/DOWNLOAD/FEEDBACK have no in-app page: landing on
 * one (saved stack, `open_*` / `open_feature_*` UiCommand, deep link)
 * opens the target exactly once through the single [SettingsLinks.open]
 * door (or the host's [FeaturePage] `onOpenExternalLink` override) and
 * pops straight back via [onBack] — the old hop (auto-open + "Opens in"
 * row + "Open again" button) is gone. If the host override handles the
 * link itself it owns popping too; otherwise we pop after opening so a
 * stale alias entry never strands the user on a blank page.
 */
@Composable
private fun ExternalLinkRedirect(
    result: LinkResult,
    onOpenExternalLink: ((LinkResult) -> Unit)?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(result, onOpenExternalLink) {
        if (onOpenExternalLink != null) {
            onOpenExternalLink(result)
        } else {
            SettingsLinks.open(context, result)
            onBack()
        }
    }
    // One frame only: the redirect above pops (or the host handles it).
    // No placeholder page is mounted — nothing for the user to read,
    // retry, or get stranded on.
}

@Composable
private fun HonestPage(title: String, detail: String, onBack: () -> Unit) {
    PlainPage(title = title, onBack = onBack) {
        GroupCard {
            ListRow(title, subtitle = detail, chevron = false, first = true)
        }
        FooterNote("Shiina does not include this subsystem; nothing is simulated here.")
    }
}

// ---------------------------------------------------------------- shared field

@Composable
private fun PrefTextField(label: String, value: String, singleLine: Boolean = true, onChange: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            value = value, onValueChange = onChange, singleLine = singleLine,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                .background(c.fill, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 10.dp),
        )
    }
}


@Composable
private fun VoiceHubPage(onBack: () -> Unit) {
    var section by remember { mutableStateOf<String?>(null) }
    // IMP-073: system Back closes the inline voice section instead of popping Voice hub.
    androidx.activity.compose.BackHandler(enabled = section != null) { section = null }
    when (section) {
        Feature.SPEECH_MODELS -> { com.example.shiina.voice.SpeechInputScreen { section = null }; return }
        Feature.VOICE_MODEL -> { com.example.shiina.voice.ReadAloudScreen { section = null }; return }
        Feature.VOICE_SERVICES -> { com.example.shiina.voice.VoiceServicesScreen { section = null }; return }
        Feature.VOICE_PACKS -> { com.example.shiina.voice.VoicePacksRoot { section = null }; return }
        Feature.REALTIME_VOICE -> { com.example.shiina.voice.RealtimeVoiceScreen { section = null }; return }
        Feature.VOICE -> { VoiceCatalogPage(LocalContext.current, onBack = { section = null }); return }
    }
    PlainPage(title = "Voice", onBack = onBack) {
        // Checklist #30: live values on hub rows — answer "what am I
        // using?" without opening every section.
        val hubCtx = LocalContext.current
        val serviceCount = remember(hubCtx) { com.example.shiina.voice.VoicePrefs.loadCustomServices(hubCtx).size }
        val packCount = remember(hubCtx) { com.example.shiina.voice.VoicePacksStore.scan(hubCtx).size }
        val ttsEngine = remember(hubCtx) { com.example.shiina.settings.SettingsPrefs.getTtsEngine(hubCtx) }
        GroupCard {
            ListRow(title = "Speech input", subtitle = "Off, this phone (recognizer and packs) or a provider", first = true, showIcon = false) { section = Feature.SPEECH_MODELS }
            ListRow(
                title = "Read aloud", subtitle = "This phone or a provider, voice, speed, when to read",
                value = com.example.shiina.voice.VoicePrefs.getReadAloudTarget(hubCtx).takeIf { it.isNotBlank() }, showIcon = false,
            ) { section = Feature.VOICE_MODEL }
            ListRow(
                title = "Voice services", subtitle = "Custom STT/TTS services and fallback",
                value = if (serviceCount == 1) "1 service" else "$serviceCount services", showIcon = false,
            ) { section = Feature.VOICE_SERVICES }
            ListRow(
                title = "Voice packs", subtitle = "On-device packs: download and delete",
                value = if (packCount == 1) "1 pack" else "$packCount packs", showIcon = false,
            ) { section = Feature.VOICE_PACKS }
            ListRow(title = "Realtime voice", subtitle = "Realtime provider configuration", showIcon = false) { section = Feature.REALTIME_VOICE }
            ListRow(
                title = "Voice catalog", subtitle = "Installed speech engines on this phone",
                value = ttsEngine, showIcon = false,
            ) { section = Feature.VOICE }
        }
    }
}
