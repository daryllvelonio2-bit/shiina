package com.example.shiina.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.backup.BackupEngine
import com.example.shiina.backup.BackupInfo
import com.example.shiina.backup.BackupScreen
import com.example.shiina.backup.RestoreGate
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
import com.example.shiina.core.net.NetProxy
import com.example.shiina.memory.MemoryRoot
import com.example.shiina.runrecords.RunRecordsRoot
import com.example.shiina.skills.KnowledgeRoot
import com.example.shiina.skills.SkillsRoot
import com.example.shiina.update.UpdateMirrorsRoot
import com.example.shiina.update.UpdateAppPage
import com.example.shiina.update.UpdateRootSection
import com.example.shiina.setup.PhoneSetupPorts
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.setup.developerOptionsOn
import com.example.shiina.setup.readPhoneChecks
import com.example.shiina.setup.usbStartCommands
import com.example.shiina.setup.wirelessDebuggingState
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.RowValue
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.theme.LocalShiinaColors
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
        APP_ACCESS, PLUGINS, RUNTIME, FOLDER, DEVICE_DIRECTORIES, BACKUP, COMPUTER, SHIZUKU, ROOT, MESSAGING,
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
) {
    val context = LocalContext.current
    when (feature) {
        Feature.MCP -> McpServersPage(context, onBack)
        Feature.SKILLS -> SkillsRoot(onBack, onDraftFromChat = onDraftFromChat)
        Feature.PERSONA -> PersonaPage(context, state, onBack)
        Feature.MEMORY -> MemoryRoot(onBack)
        Feature.PROXY -> TextPrefPage(
            title = Feature.PROXY, hint = "https://host:port", current = SettingsPrefs.getNetworkProxy(context),
            onSave = { SettingsPrefs.setNetworkProxy(context, it); NetProxy.shared.changed() }, onBack = onBack,
        )
        Feature.PACE -> SingleChoicePage(
            title = Feature.PACE, options = listOf("Standard", "Careful", "Slow"),
            current = SettingsPrefs.getOperatingPace(context),
            onPick = { SettingsPrefs.setOperatingPace(context, it); state.operatingPace = it }, onBack = onBack,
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
        Feature.LANGUAGE -> LanguagePickerPage(state, onBack)
        Feature.FLOATING -> CapsuleSettingsHostPage(onBack)
        Feature.CAPSULE_SETTINGS -> CapsuleSettingsRoot(onBack)
        Feature.CONNECT -> ConnectComputerPage(context, state, onBack)
        // P227: ProactiveRoot supersets the old toggle (same persisted switch
        // + runtime cleanup transition, live producer state, diagnostics).
        Feature.NOTIFICATIONS -> com.example.shiina.settings2.ProactiveRoot(onBack = onBack)
        Feature.DEV -> DeveloperOptionsHostPage(context, onBack)
        Feature.DIAGNOSTICS -> DiagnosticsSheetRoot(onBack)
        Feature.RUN_RECORDS -> RunRecordsRoot(onBack)
        Feature.KEEPALIVE -> KeepAliveRoot(onBack)
        Feature.BACKUP_ZIP -> BackupScreen(onBack)
        Feature.SKIP_ADS -> TogglePage(
            Feature.SKIP_ADS, "When you open an app yourself, Shiina taps Skip. Phone control must be on.",
            SettingsPrefs.getSkipSplashAds(context),
            { SettingsPrefs.setSkipSplashAds(context, it) }, onBack,
        )
        Feature.TOKEN -> TokenUsagePage(context, onBack)
        Feature.VOICE -> VoiceCatalogPage(context, onBack)
        Feature.VOICE_HUB -> VoiceHubPage(onBack)
        // M20: the speech page is the redesigned Off / This phone / one group per
        // provider list; M19: read aloud is its own page (off, this phone,
        // providers, add provider, when to read, plus the reader).
        Feature.SPEECH_MODELS -> com.example.shiina.voice.SpeechInputScreen(onBack)
        Feature.VOICE_MODEL -> com.example.shiina.voice.ReadAloudScreen(onBack)
        Feature.VOICE_SERVICES -> com.example.shiina.voice.VoiceServicesScreen(onBack)
        Feature.VOICE_PACKS -> com.example.shiina.voice.VoicePacksScreen(onBack)
        Feature.REALTIME_VOICE -> com.example.shiina.voice.RealtimeVoiceScreen(onBack)
        Feature.APP_ACCESS -> AppAccessPage(context, onBack)
        Feature.SOURCE -> LinkPage(Feature.SOURCE, SettingsLinks.sourceCode(), onBack)
        Feature.GUIDE -> KnowledgeRoot(onBack)
        Feature.RELEASES -> ReleasesPage(onBack)
        Feature.UPDATE -> UpdateAppPage(onBack)
        Feature.DOWNLOAD -> LinkPage(Feature.DOWNLOAD, SettingsLinks.downloadSources(), onBack)
        Feature.FEEDBACK -> LinkPage(Feature.FEEDBACK, SettingsLinks.sendFeedback(), onBack)
        Feature.PLUGINS -> PluginsPage(context, onBack)
        Feature.RUNTIME -> RuntimePage(context, onBack)
        // One folder-grant owner: "Folder access" and "Device directories"
        // both open the same page (grant a whole folder, remove access).
        Feature.FOLDER -> com.example.shiina.settings2.DeviceDirectoriesRoot(onBack = onBack, title = Feature.FOLDER, onOpenDirectory = onOpenDirectory)
        Feature.DEVICE_DIRECTORIES -> com.example.shiina.settings2.DeviceDirectoriesRoot(onBack = onBack, onOpenDirectory = onOpenDirectory)
        Feature.BACKUP -> BackupPage(context, onBack)
        Feature.COMPUTER -> ConnectComputerPage(context, state, onBack)
        Feature.SHIZUKU -> ShizukuPage(context, onBack)
        Feature.ROOT -> com.example.shiina.settings.ui.RootScreen(onBack = onBack)
        Feature.MESSAGING -> com.example.shiina.channels.ChannelSetupRoot(onBack)
        Feature.ADVANCED_MODEL -> AdvancedModelPage(context, state, onBack)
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
private fun CapsuleSettingsHostPage(onBack: () -> Unit) {
    CapsuleSettingsRoot(onBack)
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
    // Checklist #76: one MCP home. The full editor (headers/OAuth/probe)
    // lives in McpServerStore; servers saved by the old simple page are
    // migrated once (id/name/url/enabled map losslessly) before showing
    // the full editor, so nothing disappears on upgrade.
    var migrated by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching {
            val existing = com.example.shiina.mcpbridge.McpServerStore.load(context).map { it.id }.toSet()
            val legacy = McpServers.load(context).filter { it.id !in existing }
            legacy.forEach { s ->
                com.example.shiina.mcpbridge.McpServerStore.upsert(
                    context,
                    com.example.shiina.mcpbridge.McpServerConfig(
                        id = s.id, name = s.name, endpoint = s.url, enabled = s.enabled,
                    ),
                )
            }
        }
        migrated = true
    }
    if (migrated) {
        com.example.shiina.mcpbridge.McpServersRoot(onBack)
        return
    }
    var servers by remember { mutableStateOf(McpServers.load(context)) }
    var adding by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    fun refresh() { servers = McpServers.load(context) }

    PlainPage(title = Feature.MCP, onBack = onBack) {
        GroupLabel("Configured servers")
        GroupCard {
            if (servers.isEmpty()) ListRow("No servers yet", subtitle = "Add an http/https MCP endpoint", chevron = false, first = true)
            servers.forEachIndexed { idx, s ->
                ListRow(
                    title = s.name, subtitle = s.url, value = if (s.enabled) "On" else "Off",
                    first = idx == 0, chevron = false,
                    trailing = {
                        Icon(
                            Icons.Filled.Close, contentDescription = "Remove server",
                            modifier = Modifier.clickable { McpServers.remove(context, s.id); refresh() },
                        )
                    },
                ) { McpServers.setEnabled(context, s.id, !s.enabled); refresh() }
            }
        }
        Spacer(Modifier.height(12.dp))
        if (adding) {
            GroupCard {
                PrefTextField("Name", name) { name = it }
                PrefTextField("URL (http or https)", url) { url = it }
                if (error != null) Text(error!!, style = ShiinaType.Caption, color = LocalShiinaColors.current.warn, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Add server", {
                if (name.isBlank() || !McpServers.validUrl(url)) {
                    error = "Enter a name and an http/https URL"
                } else {
                    McpServers.add(context, name.trim(), url.trim())
                    name = ""; url = ""; error = null; adding = false; refresh()
                }
            }, large = false)
        } else {
            ShiinaButton("Add server", { adding = true }, large = false)
        }
        FooterNote("Servers are stored on this device. Shiina calls them when a task runs.")
    }
}

@Composable
private fun ReleasesPage(onBack: () -> Unit) {
    var showMirrors by remember { mutableStateOf(false) }
    if (showMirrors) {
        UpdateMirrorsRoot(onBack = { showMirrors = false })
        return
    }
    PlainPage(title = Feature.RELEASES, onBack = onBack) {
        UpdateRootSection(onOpenMirrors = { showMirrors = true })
    }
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
            SettingsPrefs.setPersonaName(context, name)
            SettingsPrefs.setPersonaText(context, text)
            state.personaName = name.ifBlank { "Default" }
        }, large = false)
        FooterNote("Saved on this device; used as Shiina's identity in new chats.")
    }
}

@Composable
private fun TextPrefPage(title: String, hint: String, current: String?, onSave: (String?) -> Unit, onBack: () -> Unit) {
    var value by remember { mutableStateOf(current ?: "") }
    PlainPage(title = title, onBack = onBack) {
        GroupCard { PrefTextField(hint, value) { value = it } }
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Save", { onSave(value) }, large = false)
        if (current != null) {
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Clear", { onSave(null); value = "" }, large = false)
        }
        FooterNote("Saved on this device.")
    }
}

@Composable
private fun SingleChoicePage(title: String, options: List<String>, current: String, onPick: (String) -> Unit, onBack: () -> Unit) {
    var selected by remember { mutableStateOf(current) }
    PlainPage(title = title, onBack = onBack) {
        GroupCard {
            options.forEachIndexed { idx, o ->
                RadioRow(o, null, selected = o == selected, plain = true) {
                    selected = o; onPick(o)
                }
            }
        }
        FooterNote("Saved on this device.")
    }
}

@Composable
private fun PluginsPage(context: Context, onBack: () -> Unit) {
    // A34/A37: count from the real plugin registry (pluginsapp/PluginStore
    // scans filesDir/plugins); enabled plugins' tools + prompt hooks run
    // via PluginScriptRunner (ChatLoopRunner), gated by the disclosure
    // consent on PluginRegistryRoot's Manage page.
    val plugins = remember(context) { PluginStore.scan(context) }
    val enabled = remember(context) { PluginPrefs.loadEnabled(context) }
    var managing by remember { mutableStateOf(false) }
    if (managing) {
        PluginRegistryRoot(onBack = { managing = false })
        return
    }
    PlainPage(title = Feature.PLUGINS, onBack = onBack) {
        GroupLabel("Installed plugins")
        GroupCard {
            if (plugins.isEmpty()) {
                ListRow("No plugins installed", subtitle = "Nothing in filesDir/plugins yet; skills live on the Skills page.", chevron = false, first = true)
            } else {
                plugins.forEachIndexed { idx, p ->
                    ListRow(
                        p.name,
                        subtitle = listOfNotNull(
                            p.version.takeIf { it.isNotBlank() }?.let { "Version $it" },
                            if (PluginPrefs.isEnabled(enabled, p.dirName)) "Enabled" else "Paused",
                            "${p.fileCount} files",
                        ).joinToString(" · "),
                        chevron = false, first = idx == 0,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        ShiinaButton("Manage plugins", { managing = true }, large = false)
        FooterNote("Enabled plugins' scripts run as Shiina during tasks; first enable asks for consent on the Manage plugins page.")
    }
}

@Composable
private fun RuntimePage(context: Context, onBack: () -> Unit) {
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
    androidx.compose.runtime.LaunchedEffect(context) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val root = java.io.File(context.filesDir, "workspaces")
            workspaces = root.listFiles()?.sortedBy { it.name }.orEmpty()
            workspaceBytes = com.example.shiina.settings.AppFacts.dirSize(java.io.File(context.filesDir, "workspace"))
        }
    }
    PlainPage(title = Feature.RUNTIME, onBack = onBack) {
        GroupCard {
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
        GroupCard {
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
            GroupCard {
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
            ShiinaButton("Clear workspace files…", { confirmClear = true }, large = false)
        }
        clearedMsg?.let { FooterNote(it) }
        FooterNote("Read from this build's wiring and this phone's filesDir, not from a fixture.")
    }
}

@Composable
private fun ShizukuPage(context: Context, onBack: () -> Unit) {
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
    PlainPage(title = Feature.SHIZUKU, onBack = onBack) {
        GroupCard {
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
private fun AdvancedModelPage(context: Context, state: SettingsState, onBack: () -> Unit) {
    // A37: only persisted fields that are actually consumed show controls.
    // Consumed: persona (identity in new chats), operating pace (persisted via
    // SettingsPrefs; ChatLoopRunner does not read it yet, so it is labelled),
    // vision choice (settings row, not consumed by the runner either), and
    // the global thinking effort (P58: consumed by ProviderModelFactory build
    // via ThinkingChoice; each chat may override for its next task).
    var persona by remember { mutableStateOf(SettingsPrefs.getPersonaName(context)) }
    var pace by remember { mutableStateOf(SettingsPrefs.getOperatingPace(context)) }
    var vision by remember { mutableStateOf(SettingsPrefs.getVisionChoice(context)) }
    var effort by remember { mutableStateOf(com.example.shiina.chat.ThinkingChoice.globalEffort(context)) }
    var saved by remember { mutableStateOf(false) }
    PlainPage(title = Feature.ADVANCED_MODEL, onBack = onBack) {
        GroupLabel("Persona")
        GroupCard { PrefTextField("Persona name", persona) { persona = it } }
        GroupLabel("Operating pace")
        GroupCard {
            listOf("Standard", "Careful", "Slow").forEachIndexed { idx, p ->
                RadioRow(p, null, selected = pace == p, plain = true) { pace = p; SettingsPrefs.setOperatingPace(context, p); state.operatingPace = p }
            }
        }
        FooterNote("Saved on this device. ChatLoopRunner does not read pace yet, so it does not change run speed today.")
        GroupLabel("Vision")
        GroupCard {
            listOf("Use main model", "None").forEachIndexed { idx, v ->
                RadioRow(v, null, selected = vision == v, plain = true) { vision = v; SettingsPrefs.setVisionChoice(context, v); state.visionChoice = v }
            }
        }
        // P58 global thinking effort: the default every chat follows; the
        // in-chat dialog (+ sheet) overrides it for the next task only.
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
                ) {
                    effort = level
                    com.example.shiina.chat.ThinkingChoice.setGlobalEffort(context, level)
                }
            }
        }
        FooterNote("Applies to the main model by default. A chat can pick a different effort for its next task from the + sheet; Anthropic/Gemini models only take levels their provider declares.")
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Save persona", {
            SettingsPrefs.setPersonaName(context, persona.ifBlank { "Default" })
            state.personaName = persona.ifBlank { "Default" }
            saved = true
        }, large = false)
        if (saved) FooterNote("Saved.")
        GroupCard {
            ListRow(
                "Temperature · light/backup models",
                subtitle = "Not in SettingsPrefs and not consumed by ProviderModelFactory.build, so no toggles are shown for them.",
                chevron = false, first = true,
            )
        }
    }
}

@Composable
private fun ConnectComputerPage(context: Context, state: SettingsState, onBack: () -> Unit) {
    // A40: real device pairing state from PhoneSetupFlow's live checks; the
    // pairing-code flow itself needs the built-in helper (P202), so this page
    // shows the honest state plus the copyable manual commands PhoneSetupFlow
    // already owns (usbStartCommands/copyToClipboard) — not duplicates.
    var checks by remember(context) { mutableStateOf(readPhoneChecks(context)) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) checks = readPhoneChecks(context)
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    var on by remember(context) { mutableStateOf(SettingsPrefs.getConnectComputer(context)) }
    val pairingPort = remember(context) { PhoneSetupPorts.lastPairingPort(context) }
    val connectPort = remember(context) { PhoneSetupPorts.lastConnectPort(context) }
    val phone = remember(context) { com.example.shiina.cap.phone.PhoneServices.of(context) }
    val usbCommand = remember(context) { phone.shellManager.usbScript.command() }
    val shellStatus by phone.shellManager.engine.status.collectAsState()
    PlainPage(title = Feature.CONNECT, onBack = onBack) {
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Feature.CONNECT, style = ShiinaType.Body, color = LocalShiinaColors.current.ink)
                    Text(
                        "Preference only; the helper connects over wireless debugging, root, Shizuku, or the USB command below.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                    )
                }
                ShiinaSwitch(on, { on = it; SettingsPrefs.setConnectComputer(context, it); state.connectComputer = it })
            }
        }
        GroupLabel("This phone")
        GroupCard {
            ListRow("Developer options", value = if (checks.developerOptions) "On" else "Off", chevron = false, first = true)
            ListRow("USB debugging", value = if (checks.usbDebugging) "On" else "Off", chevron = false)
            ListRow(
                "Wireless debugging",
                value = when (checks.wirelessDebugging) {
                    true -> "On"
                    false -> "Off"
                    null -> "Unknown"
                },
                chevron = false,
            )
            ListRow("Accessibility service", value = if (checks.accessibility) "On" else "Off", chevron = false)
            if (pairingPort != null) ListRow("Last pairing port", value = pairingPort.toString(), chevron = false)
            if (connectPort != null) ListRow("Last connect port", value = connectPort.toString(), chevron = false)
            ListRow(
                "Pairing",
                subtitle = when (shellStatus) {
                    com.example.shiina.core.device.shell.BuiltinShellStatus.Running -> "Paired and connected. Pair again from Phone control setup if needed."
                    com.example.shiina.core.device.shell.BuiltinShellStatus.NotPaired -> "Not paired yet. Open Phone control setup to pair with a code, or run the USB start command below."
                    else -> "Pairing happens in Phone control setup (code via notification or auto-read). Manual path: Wireless debugging › Pair device with pairing code."
                },
                value = when (shellStatus) {
                    com.example.shiina.core.device.shell.BuiltinShellStatus.Running -> "Paired"
                    else -> "Not paired"
                },
                chevron = false,
            )
        }
        GroupLabel("Start from a computer (USB)")
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(usbCommand, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink)
                Spacer(Modifier.height(10.dp))
                ShiinaButton("Copy commands", { copyToClipboard(context, "adb commands", usbCommand) }, large = false)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Run on a computer with the phone connected by cable. After “Allow USB debugging?” (tick “Always allow”), Shiina restarts the helper by itself until the phone restarts.",
                    style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3,
                )
            }
        }
        FooterNote("Switches tell the truth: they are re-read from the device whenever this page resumes.")
    }
}

// A40: the former DeveloperOptionsPage body is removed (dead duplicate).
// Feature.DEV mounts DeveloperOptionsRoot (diagnostics/) above; the
// device/diagnostics facts that page showed live in SelfCheck + Diagnostics.

private fun dirBytes(dir: File): Long =
    dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

private fun humanBytes(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024 * 1024 * 1024 -> "${bytes / (1024 * 1024)} MB"
    else -> "${bytes / (1024 * 1024 * 1024)} GB"
}

@Composable
private fun BackupPage(context: Context, onBack: () -> Unit) {
    // A42: real local backups via BackupEngine — create/list/restore/delete.
    // Restore asks first (AlertDialog below); import itself replaces the
    // conversations file + settings + sealed memory bytes.
    // Host integration (P220): a portable-zip import marks RestoreGate
    // pending; this page surfaces it with a clear action (the host's
    // follow-up), and offers the portable-zip screen alongside these
    // local backups instead of replacing them.
    var showPortable by remember { mutableStateOf(false) }
    if (showPortable) {
        BackupScreen(onBack = { showPortable = false })
        return
    }
    var restorePending by remember(context) { mutableStateOf(RestoreGate.needsRestore(context)) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var backups by remember(context) { mutableStateOf<List<BackupInfo>>(emptyList()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var pendingRestore by remember { mutableStateOf<BackupInfo?>(null) }
    var pendingDelete by remember { mutableStateOf<BackupInfo?>(null) }

    fun refresh() {
        scope.launch(Dispatchers.IO) {
            val list = withContext(Dispatchers.IO) { BackupEngine.list(context) }
            backups = list
        }
    }
    LaunchedEffect(context) { refresh() }

    PlainPage(title = Feature.BACKUP, onBack = onBack) {
        if (restorePending) {
            GroupLabel("Restored backup needs attention")
            GroupCard {
                ListRow(
                    "Portable backup restored",
                    subtitle = "A zip restore finished and is waiting for you to confirm the follow-up (re-enter provider keys sealed to the old keystore, then clear).",
                    chevron = false, first = true,
                    trailing = {
                        Text(
                            "Clear", style = ShiinaType.Caption, color = LocalShiinaColors.current.accent,
                            modifier = Modifier.clickable {
                                RestoreGate.clearPending(context)
                                restorePending = false
                            }.padding(6.dp),
                        )
                    },
                )
            }
            Spacer(Modifier.height(12.dp))
        }
        GroupLabel("Portable backup (zip file)")
        GroupCard {
            ListRow(
                "Export / import zip",
                subtitle = "Move a full backup to or from a file you choose, with storage sections.",
                first = true,
            ) { showPortable = true }
        }
        Spacer(Modifier.height(12.dp))
        GroupLabel("Backups on this phone")
        GroupCard {
            if (backups.isEmpty()) {
                ListRow("No backups yet", subtitle = "Create one below; it stores conversations, settings and sealed memory on this device.", chevron = false, first = true)
            } else {
                backups.forEachIndexed { idx, b ->
                    val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(b.createdAtMs))
                    ListRow(
                        b.name,
                        subtitle = "$stamp · ${b.conversationCount} conversations · ${humanBytes(b.sizeBytes)}" +
                            if (b.hasEncryptedMemory) " · sealed memory included" else "",
                        value = if (busy) "…" else null,
                        chevron = false, first = idx == 0,
                        trailing = {
                            Row {
                                Text(
                                    "Restore", style = ShiinaType.Caption, color = LocalShiinaColors.current.accent,
                                    modifier = Modifier.clickable(enabled = !busy) { pendingRestore = b }.padding(6.dp),
                                )
                                Text(
                                    "Delete", style = ShiinaType.Caption, color = LocalShiinaColors.current.bad,
                                    modifier = Modifier.clickable(enabled = !busy) { pendingDelete = b }.padding(6.dp),
                                )
                            }
                        },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Create backup", {
            if (!busy) {
                busy = true
                scope.launch(Dispatchers.IO) {
                    val info = withContext(Dispatchers.IO) { BackupEngine.export(context) }
                    withContext(Dispatchers.Main) {
                        busy = false
                        message = if (info != null) "Backup saved: ${info.name}" else "Backup failed; nothing was written."
                        refresh()
                    }
                }
            }
        }, large = false)
        if (message != null) {
            Spacer(Modifier.height(8.dp))
            Text(message!!, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(horizontal = 16.dp))
        }
        FooterNote("Backups stay in app storage (filesDir/backups). Sealed memory travels encrypted — it opens only with this phone's keystore key.")
    }

    val restoreTarget = pendingRestore
    if (restoreTarget != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingRestore = null },
            title = { Text(restoreTarget.name, style = ShiinaType.BodyStrong, color = LocalShiinaColors.current.ink) },
            text = {
                Text(
                    "Restoring replaces the current conversations and settings with this backup (${restoreTarget.conversationCount} conversations). Sealed memory files in the backup are written back encrypted. Continue?",
                    style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    pendingRestore = null
                    busy = true
                    scope.launch(Dispatchers.IO) {
                        val ok = withContext(Dispatchers.IO) { BackupEngine.import(context, restoreTarget.name) }
                        withContext(Dispatchers.Main) {
                            busy = false
                            message = if (ok) "Restored ${restoreTarget.name}." else "Restore failed; the backup file was not readable."
                            refresh()
                        }
                    }
                }) { Text("Restore", color = LocalShiinaColors.current.bad) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingRestore = null }) {
                    Text("Cancel", color = LocalShiinaColors.current.ink)
                }
            },
        )
    }
    val deleteTarget = pendingDelete
    if (deleteTarget != null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(deleteTarget.name, style = ShiinaType.BodyStrong, color = LocalShiinaColors.current.ink) },
            text = {
                Text(
                    "Delete this backup file from this phone? This cannot be undone.",
                    style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    pendingDelete = null
                    scope.launch(Dispatchers.IO) {
                        withContext(Dispatchers.IO) { BackupEngine.delete(context, deleteTarget.name) }
                        withContext(Dispatchers.Main) { refresh() }
                    }
                }) { Text("Delete", color = LocalShiinaColors.current.bad) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { pendingDelete = null }) {
                    Text("Cancel", color = LocalShiinaColors.current.ink)
                }
            },
        )
    }
}

@Composable
private fun TogglePage(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit, onBack: () -> Unit) {
    val c = LocalShiinaColors.current
    var on by remember { mutableStateOf(checked) }
    PlainPage(title = title, onBack = onBack) {
        GroupCard {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, style = ShiinaType.Body, color = c.ink)
                    Text(description, style = ShiinaType.Caption, color = c.ink3)
                }
                ShiinaSwitch(on, { on = it; onChange(it) })
            }
        }
        FooterNote("Saved on this device.")
    }
}

@Composable
private fun TokenUsagePage(context: Context, onBack: () -> Unit) {
    val s = SettingsPrefs.load(context)
    PlainPage(title = Feature.TOKEN, onBack = onBack) {
        GroupCard {
            ListRow("Calls", value = s.tokenCalls.toString(), chevron = false, first = true)
            ListRow("Tokens", value = s.tokenTotal.toString(), chevron = false)
            ListRow("Summary", subtitle = usageLabel(s.tokenCalls, s.tokenTotal), chevron = false)
        }
        FooterNote("A local tally only. Shiina has no billing or usage server.")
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
                    ) {
                        chosen = engine
                        SettingsPrefs.setTtsEngine(context, engine)
                    }
                }
                RadioRow("System default", "Let Android choose the engine", selected = chosen == null) {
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

@Composable
private fun LinkPage(title: String, result: LinkResult, onBack: () -> Unit) {
    val context = LocalContext.current
    LaunchedEffect(result) { openLink(context, result) }
    PlainPage(title = title, onBack = onBack) {
        GroupCard {
            ListRow("Opens in", subtitle = SettingsLinks.label(result), chevron = false, first = true)
        }
        Spacer(Modifier.height(12.dp))
        ShiinaButton("Open again", { openLink(context, result) }, large = false)
        FooterNote("Shiina opens this in your browser or mail app; nothing is sent to a Shiina server.")
    }
}

private fun openLink(context: Context, result: LinkResult) {
    runCatching {
        when (result) {
            is LinkResult.OpenUrl -> context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(result.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            is LinkResult.SendEmail -> context.startActivity(
                Intent(Intent.ACTION_SENDTO, Uri.parse(SettingsLinks.mailto(result.address, result.subject)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            LinkResult.Unavailable -> Unit
        }
    }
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
    when (section) {
        Feature.SPEECH_MODELS -> { com.example.shiina.voice.SpeechInputScreen { section = null }; return }
        Feature.VOICE_MODEL -> { com.example.shiina.voice.ReadAloudScreen { section = null }; return }
        Feature.VOICE_SERVICES -> { com.example.shiina.voice.VoiceServicesScreen { section = null }; return }
        Feature.VOICE_PACKS -> { com.example.shiina.voice.VoicePacksScreen { section = null }; return }
        Feature.REALTIME_VOICE -> { com.example.shiina.voice.RealtimeVoiceScreen { section = null }; return }
        Feature.VOICE -> { VoiceCatalogPage(LocalContext.current, onBack = { section = null }); return }
    }
    PlainPage(title = "Voice", onBack = onBack) {
        GroupCard {
            ListRow(title = "Speech input", subtitle = "Off, this phone (recognizer and packs) or a provider", first = true, showIcon = false) { section = Feature.SPEECH_MODELS }
            ListRow(title = "Read aloud", subtitle = "This phone or a provider, voice, speed, when to read", showIcon = false) { section = Feature.VOICE_MODEL }
            ListRow(title = "Voice services", subtitle = "Custom STT/TTS services and fallback", showIcon = false) { section = Feature.VOICE_SERVICES }
            ListRow(title = "Voice packs", subtitle = "On-device packs: download and delete", showIcon = false) { section = Feature.VOICE_PACKS }
            ListRow(title = "Realtime voice", subtitle = "Realtime provider configuration", showIcon = false) { section = Feature.REALTIME_VOICE }
            ListRow(title = "Voice catalog", subtitle = "Installed speech engines on this phone", showIcon = false) { section = Feature.VOICE }
        }
        RowValue("")
    }
}
