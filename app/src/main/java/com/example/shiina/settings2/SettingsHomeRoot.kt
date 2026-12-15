package com.example.shiina.settings2

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.BuildConfig
import com.example.shiina.settings.DeviceExtras
import com.example.shiina.settings.McpServers
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsPrefs
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.settings.channelsSummary
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.theme.ShiinaIcons

/**
 * P226 — settings home parity root (Mika SettingsContent cards).
 *
 * Values are live from public getters verified in this tree: ProviderStore
 * (main model, provider count), SettingsPrefs (web search, read
 * notifications, channels via [channelsSummary], persona name, language,
 * connect-computer, floating capsule, TTS engine), DeviceExtras (installed
 * apps), McpServers/SkillsRegistry counts. Memory has no count getter here
 * (MemoryRuntime lives in `memory/`, host-owned) -> honest "—".
 *
 * Taps call [onOpen] with the P227 page name; host maps it (see
 * [SETTINGS_DESTINATION_INDEX]). Default no-op keeps it mountable unwired.
 * The host `SettingsHome` remains the live home until wiring lands.
 */
@Composable
fun SettingsHomeRoot(
    onBack: () -> Unit,
    onOpen: (SettingsPage) -> Unit = {},
) {
    val context = LocalContext.current
    val mainModel = remember(context) { ProviderStore.loadMainModel(context) }
    val providers = remember(context) { ProviderStore.load(context) }
    val providerLabel = if (providers.size == 1) "1 provider" else "${providers.size} providers"
    val webSearch = remember(context) { SettingsPrefs.getWebSearch(context) }
    val readNotifications = remember(context) { SettingsPrefs.getReadNotifications(context) }
    val channels = remember(context) { SettingsPrefs.channels(context) }
    val personaName = remember(context) { SettingsPrefs.getPersonaName(context) }
    val language = remember(context) { SettingsPrefs.getLanguage(context) }
    val connectComputer = remember(context) { SettingsPrefs.getConnectComputer(context) }
    val floatingCapsule = remember(context) { SettingsPrefs.getFloatingCapsule(context) }
    val ttsEngine = remember(context) { SettingsPrefs.getTtsEngine(context) }
    val installedApps = remember(context) { DeviceExtras.installedAppCount(context) }
    val mcpLabel = remember(context) { McpServers.countLabel(McpServers.count(context)) }
    val skillsLabel = remember(context) { SkillsRegistry.reviewLabel(SkillsRegistry.pendingCount(context)) }

    PlainPage(title = "Settings", onBack = onBack) {
        GroupCard {
            ListRow(
                title = "Models", icon = ShiinaIcons.Sparkles,
                value = mainModel ?: "Not set", first = true,
            ) { onOpen(SettingsPage.Home) }
            ListRow(
                title = "Providers", subtitle = providerLabel,
                icon = ShiinaIcons.Link,
            ) { onOpen(SettingsPage.Home) }
            ListRow(
                title = "Web search", icon = ShiinaIcons.Globe, value = webSearch,
            ) { onOpen(SettingsPage.WebSearch) }
        }
        GroupCard {
            ListRow(
                title = "Capabilities", icon = ShiinaIcons.Grid,
                subtitle = DeviceExtras.appAccessLabel(installedApps),
                value = ttsEngine ?: "—", first = true,
            ) { onOpen(SettingsPage.AppAccess) }
            ListRow(
                title = "Read notifications", icon = ShiinaIcons.Ripple,
                value = if (readNotifications) "On" else "Off",
            ) { onOpen(SettingsPage.Proactive) }
            ListRow(
                title = "MCP servers", icon = ShiinaIcons.Link, value = mcpLabel,
            ) { onOpen(SettingsPage.McpServers) }
            ListRow(
                title = "Skills", icon = ShiinaIcons.Wrench, value = skillsLabel,
            ) { onOpen(SettingsPage.Home) }
        }
        GroupCard {
            ListRow(
                title = "Reach", icon = ShiinaIcons.Chats,
                value = channelsSummary(channels), first = true,
            ) { onOpen(SettingsPage.MessagingChannels) }
            ListRow(
                title = "Connect a computer", icon = ShiinaIcons.Monitor,
                value = if (connectComputer) "On" else "Off",
            ) { onOpen(SettingsPage.ComputerAccess) }
        }
        GroupCard {
            ListRow(
                title = "Identity & memory", icon = ShiinaIcons.Person,
                value = personaName, first = true,
            ) { onOpen(SettingsPage.Home) }
            ListRow(
                title = "Memory", icon = ShiinaIcons.Book, value = "—",
            ) { onOpen(SettingsPage.Home) }
        }
        GroupCard {
            ListRow(
                title = "Interface", icon = ShiinaIcons.Moon,
                value = language, first = true,
            ) { onOpen(SettingsPage.Language) }
            ListRow(
                title = "Floating capsule", icon = ShiinaIcons.Ring,
                value = if (floatingCapsule) "On" else "Off",
            ) { onOpen(SettingsPage.Capsule) }
        }
        GroupCard {
            ListRow(
                title = "Backup", icon = ShiinaIcons.Data, first = true,
            ) { onOpen(SettingsPage.Backup) }
            ListRow(
                title = "Advanced", icon = ShiinaIcons.Sliders,
            ) { onOpen(SettingsPage.Advanced) }
            ListRow(
                title = "About", icon = ShiinaIcons.Info,
                value = "Version ${BuildConfig.VERSION_NAME}",
            ) { onOpen(SettingsPage.Home) }
        }
    }
}
