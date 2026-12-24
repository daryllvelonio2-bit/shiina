package com.example.shiina.settings2

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.BuildConfig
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
 * P226 — settings home parity root (Shiina SettingsContent cards).
 *
 * Values are live from public getters verified in this tree: ProviderStore
 * (main model, provider count), SettingsPrefs (web search, read
 * notifications), channels via [channelsSummary], persona name, language,
 * connect-computer, floating capsule), McpServers/SkillsRegistry counts.
 * Memory has no count getter here
 * (MemoryRuntime lives in `memory/`, host-owned) -> honest "—".
 *
 * Taps call [onOpen] with the P227 page name for the 29-page rows (host
 * maps it, see [SETTINGS_DESTINATION_INDEX]); the six rows whose
 * destinations live outside that pinned enum call [onOpenHostTarget] with
 * the same host-target strings the destination/search index uses. Default
 * no-ops keep it mountable unwired. The host `SettingsHome` remains the
 * live home until wiring lands.
 *
 * IMP-066: every row is wired. Models / Providers / Skills / Identity &
 * memory / Memory / About have no [SettingsPage] entry (Shiina routes
 * beyond the 29), so they route via [onOpenHostTarget]: `Route.Models`,
 * `Route.Providers`, `Route.Feature:Skills`, `Route.Feature:Persona`,
 * `Route.Feature:Memory`, `Route.About` — the host consumes these with its
 * existing `openHostTarget`, exactly as `searchHostTarget` does for its
 * Models/Personas/Memory/Skills/About destinations. No enum values were
 * added: that would change the pinned 29-page contract and its JVM test.
 * Memory's value stays "—": no count getter is reachable from this package
 * (host MemoryRuntime).
 */
@Composable
fun SettingsHomeRoot(
    onBack: () -> Unit,
    onOpen: (SettingsPage) -> Unit = {},
    /** Host targets outside the 29-page enum (`Route.X` / `Route.Feature:<key>`): Models, Providers, Skills, Persona, Memory, About. */
    onOpenHostTarget: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val mainModel = remember(context) { ProviderStore.loadMainModel(context) }
    val providers = remember(context) { ProviderStore.load(context) }
    val providerLabel = if (providers.size == 1) "1 provider" else "${providers.size} providers"
    val webSearch = remember(context) { SettingsPrefs.getWebSearch(context) }
    val channels = remember(context) { SettingsPrefs.channels(context) }
    val personaName = remember(context) { SettingsPrefs.getPersonaName(context) }
    val language = remember(context) { SettingsPrefs.getLanguage(context) }
    val connectComputer = remember(context) { SettingsPrefs.getConnectComputer(context) }
    val floatingCapsule = remember(context) { SettingsPrefs.getFloatingCapsule(context) }
    val mcpLabel = remember(context) { McpServers.countLabel(McpServers.count(context)) }
    val skillsLabel = remember(context) { SkillsRegistry.reviewLabel(SkillsRegistry.pendingCount(context)) }

    PlainPage(title = "Settings", onBack = onBack) {
        GroupCard {
            // No SettingsPage.Models enum entry (pinned 29, see KDoc): host target Route.Models.
            ListRow(
                title = "Models", icon = ShiinaIcons.Sparkles,
                value = mainModel ?: "Not set", first = true,
            ) { onOpenHostTarget("Route.Models") }
            ListRow(
                title = "Providers", subtitle = providerLabel,
                icon = ShiinaIcons.Link,
            ) { onOpenHostTarget("Route.Providers") }
            ListRow(
                title = "Web search", icon = ShiinaIcons.Globe, value = webSearch,
            ) { onOpen(SettingsPage.WebSearch) }
        }
        GroupCard {
            // All permission/access entries (app access, granted folders,
            // read notifications, …) live only on the Permissions page.
            ListRow(
                title = "Permissions", icon = ShiinaIcons.Grid,
                subtitle = "Android permissions, device access and grants",
                first = true,
            ) { onOpen(SettingsPage.Permissions) }
            ListRow(
                title = "MCP servers", icon = ShiinaIcons.Link, value = mcpLabel,
            ) { onOpen(SettingsPage.McpServers) }
            ListRow(
                title = "Skills", icon = ShiinaIcons.Wrench, value = skillsLabel,
            ) { onOpenHostTarget("Route.Feature:Skills") }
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
            // Value is the persona name, so this row opens Persona (Memory is the next row).
            ListRow(
                title = "Identity & memory", icon = ShiinaIcons.Person,
                value = personaName, first = true,
            ) { onOpenHostTarget("Route.Feature:Persona") }
            ListRow(
                title = "Memory", icon = ShiinaIcons.Book, value = "—",
            ) { onOpenHostTarget("Route.Feature:Memory") }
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
            ) { onOpenHostTarget("Route.About") }
        }
    }
}
