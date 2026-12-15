package com.example.shiina.settings2

import com.example.shiina.settings.SettingsRoute

/**
 * P227 — the 29 `SettingsPage` destinations (Mika `SettingsNavigation.kt`,
 * copied as data only), each with the Shiina host target that exists today
 * or the exact blocker when none does.
 *
 * [mounted] is true only when a real screen/destination exists in this tree:
 * - [SettingsRoute] enum names (`settings/SettingsScreens.kt:139`) are real
 *   `Route.*` targets in `ShiinaApp`.
 * - Placeholder titles actually passed to `Route.Placeholder` /
 *   `onPlaceholder(...)` in `SettingsScreens.kt` + `ShiinaApp.kt` are real
 *   (unbuilt) destinations; the root mounts when the host wires it.
 * Everything else is listed with [blocker] naming the missing host piece —
 * never implied reachable.
 */
enum class SettingsPage {
    Home, Advanced, AppAccess, PhoneOps, MessagingChannels, Wechat, Telegram,
    Discord, Slack, AppPace, Capsule, CapsuleEntries, Language, Recommendations,
    Sandbox, Plugins, EnvVars, SelfCheck, ComputerAccess, McpServers, Root,
    Developer, DeviceDirectories, RunStats, Proactive, ProactiveDiag, Backup,
    WebSearch, Permissions,
}

fun SettingsPage.parent(): SettingsPage = when (this) {
    SettingsPage.Home -> SettingsPage.Home
    SettingsPage.Advanced, SettingsPage.PhoneOps, SettingsPage.MessagingChannels,
    SettingsPage.Capsule, SettingsPage.Language, SettingsPage.Recommendations,
    SettingsPage.Proactive, SettingsPage.Backup, SettingsPage.WebSearch,
    SettingsPage.ComputerAccess, SettingsPage.McpServers,
    SettingsPage.Permissions -> SettingsPage.Home
    SettingsPage.Wechat, SettingsPage.Telegram, SettingsPage.Discord,
    SettingsPage.Slack -> SettingsPage.MessagingChannels
    SettingsPage.CapsuleEntries -> SettingsPage.Capsule
    SettingsPage.Sandbox, SettingsPage.Plugins, SettingsPage.Root,
    SettingsPage.Developer -> SettingsPage.Advanced
    SettingsPage.EnvVars -> SettingsPage.Plugins
    SettingsPage.DeviceDirectories, SettingsPage.AppAccess, SettingsPage.SelfCheck,
    SettingsPage.AppPace -> SettingsPage.PhoneOps
    SettingsPage.RunStats, SettingsPage.ProactiveDiag -> SettingsPage.Developer
}

fun SettingsPage.depth(): Int =
    if (this == SettingsPage.Home) 0 else 1 + parent().depth()

data class SettingsDestination(
    val page: SettingsPage,
    val label: String,
    val keywords: String,
    /** Shiina host target id; blank when [mounted] is false. */
    val hostTarget: String,
    val mounted: Boolean,
    /** Exact missing host piece when unmounted; blank when mounted. */
    val blocker: String = "",
)

/** Real placeholder titles grepped from SettingsScreens.kt/ShiinaApp.kt today. */
private val PLACEHOLDER_TITLES = setOf(
    "Advanced model settings", "App access", "Connect a computer",
    "Developer options", "Download sources", "Floating capsule",
    "Folder access", "Guide", "Image model", "MCP servers", "Memory",
    "Messaging channels", "Network proxy", "Operating pace", "Persona",
    "Plugins", "Release notes", "Runtime", "Send feedback", "Shizuku",
    "Skills", "Source code", "Start from a computer", "Token usage",
    "Video model", "Voice catalog", "Web search", "Backup & data",
    "Read notifications",
)

private fun routeTarget(route: SettingsRoute): String? = when (route) {
    SettingsRoute.Advanced -> "Route.Advanced"
    SettingsRoute.Models -> "Route.Models"
    SettingsRoute.Permissions -> "Route.Permissions"
    SettingsRoute.PhoneControl -> "Route.PhoneControl"
    SettingsRoute.Appearance -> "Route.Appearance"
    SettingsRoute.About -> "Route.About"
    SettingsRoute.Proactive -> "Route.Placeholder:Read notifications"
    SettingsRoute.Skills -> "Route.Placeholder:Skills"
    SettingsRoute.Backup -> "Route.Placeholder:Backup & data"
    SettingsRoute.Placeholder -> null
}

private val LABELS = mapOf(
    SettingsPage.Home to "Settings", SettingsPage.Advanced to "Advanced",
    SettingsPage.AppAccess to "App access", SettingsPage.PhoneOps to "Phone control",
    SettingsPage.MessagingChannels to "Messaging channels",
    SettingsPage.Wechat to "WeChat", SettingsPage.Telegram to "Telegram",
    SettingsPage.Discord to "Discord", SettingsPage.Slack to "Slack",
    SettingsPage.AppPace to "Operating pace", SettingsPage.Capsule to "Floating capsule",
    SettingsPage.CapsuleEntries to "Capsule entries", SettingsPage.Language to "Language & appearance",
    SettingsPage.Recommendations to "Recommendations", SettingsPage.Sandbox to "Sandbox",
    SettingsPage.Plugins to "Plugins", SettingsPage.EnvVars to "Environment variables",
    SettingsPage.SelfCheck to "Compatibility self-check",
    SettingsPage.ComputerAccess to "Connect a computer",
    SettingsPage.McpServers to "MCP servers", SettingsPage.Root to "Root",
    SettingsPage.Developer to "Developer options",
    SettingsPage.DeviceDirectories to "Device directories",
    SettingsPage.RunStats to "Run statistics", SettingsPage.Proactive to "Read notifications",
    SettingsPage.ProactiveDiag to "Notification diagnostics",
    SettingsPage.Backup to "Backup & data", SettingsPage.WebSearch to "Web search",
    SettingsPage.Permissions to "Permissions",
)

/** Page -> Shiina target. Mounted only on a grepped real destination. */
private fun hostTarget(page: SettingsPage): Pair<String, String> = when (page) {
    SettingsPage.Home -> "Route.Settings" to ""
    SettingsPage.Advanced -> routeTarget(SettingsRoute.Advanced).orEmpty() to ""
    SettingsPage.PhoneOps -> routeTarget(SettingsRoute.PhoneControl).orEmpty() to ""
    SettingsPage.Language -> routeTarget(SettingsRoute.Appearance).orEmpty() to ""
    SettingsPage.Backup -> routeTarget(SettingsRoute.Backup).orEmpty() to ""
    SettingsPage.Proactive -> routeTarget(SettingsRoute.Proactive).orEmpty() to ""
    SettingsPage.Permissions -> routeTarget(SettingsRoute.Permissions).orEmpty() to ""
    SettingsPage.ComputerAccess -> "Route.Placeholder:Connect a computer" to ""
    SettingsPage.McpServers -> "Route.Placeholder:MCP servers" to ""
    SettingsPage.Developer -> "Route.Placeholder:Developer options" to ""
    SettingsPage.WebSearch -> "Route.Placeholder:Web search" to ""
    SettingsPage.AppAccess -> "Route.Placeholder:App access" to ""
    SettingsPage.MessagingChannels -> "Route.Placeholder:Messaging channels" to ""
    SettingsPage.Capsule -> "Route.Placeholder:Floating capsule" to ""
    SettingsPage.AppPace -> "Route.Placeholder:Operating pace" to ""
    SettingsPage.Plugins -> "Route.Placeholder:Plugins" to ""
    SettingsPage.Sandbox -> "Route.Placeholder:Runtime" to ""
    else -> "" to blockerFor(page)
}

private fun blockerFor(page: SettingsPage): String = when (page) {
    SettingsPage.Wechat, SettingsPage.Telegram, SettingsPage.Discord,
    SettingsPage.Slack ->
        "No per-channel settings screen in Shiina; add settings2 channel roots + ShiinaApp Route.* entries (host-owned)."
    SettingsPage.CapsuleEntries ->
        "No capsule-entries screen; add settings2 root + ShiinaApp route (host-owned)."
    SettingsPage.Recommendations ->
        "No recommendations screen; add settings2 root + ShiinaApp route (host-owned)."
    SettingsPage.EnvVars ->
        "No env-var screen; add settings2 root + ShiinaApp route (host-owned)."
    SettingsPage.SelfCheck ->
        "No self-check screen; add settings2 root backed by core SelfCheck + ShiinaApp route (host-owned)."
    SettingsPage.Root ->
        "No root screen; add settings2 root + ShiinaApp route (host-owned)."
    SettingsPage.DeviceDirectories ->
        "No device-directories screen; add settings2 root + ShiinaApp route (host-owned)."
    SettingsPage.RunStats ->
        "No run-stats screen; add settings2 root + ShiinaApp route (host-owned)."
    SettingsPage.ProactiveDiag ->
        "No proactive-diagnostics screen; add settings2 root + ShiinaApp route (host-owned)."
    else -> "No Shiina destination exists for ${page.name} yet (host-owned ShiinaApp route)."
}

private val KEYWORDS = mapOf(
    SettingsPage.Advanced to "extensions plugins runtime proxy developer",
    SettingsPage.PhoneOps to "phone control accessibility pace splash skip",
    SettingsPage.Permissions to "access notifications accessibility overlay battery grants",
    SettingsPage.Language to "theme language accent animations appearance",
    SettingsPage.Backup to "backup export restore data storage",
    SettingsPage.Proactive to "notifications read proactive digest",
    SettingsPage.ComputerAccess to "computer usb adb pairing connect companion cli",
    SettingsPage.McpServers to "mcp servers tools endpoints",
    SettingsPage.Developer to "developer diagnostics log device build",
    SettingsPage.WebSearch to "search web built-in provider endpoint",
    SettingsPage.AppAccess to "installed apps access blocked accessibility",
    SettingsPage.MessagingChannels to "channels telegram discord slack wechat reach",
    SettingsPage.Capsule to "capsule overlay floating widget",
    SettingsPage.AppPace to "pace speed careful slow standard per-app",
    SettingsPage.Plugins to "plugins extensions loader env vars",
    SettingsPage.Sandbox to "sandbox runtime scripts workspace files",
    SettingsPage.EnvVars to "environment variables secrets env sealed",
    SettingsPage.SelfCheck to "self check diagnostics device health compatibility",
    SettingsPage.Root to "root access su shell privileged",
    SettingsPage.DeviceDirectories to "directories files storage paths device",
    SettingsPage.RunStats to "runs statistics task stats history records",
    SettingsPage.ProactiveDiag to "proactive diagnostics producer notifications log",
    SettingsPage.Recommendations to "recommendations providers models suggestions",
    SettingsPage.CapsuleEntries to "capsule entries pinned items shortcuts",
    SettingsPage.Wechat to "wechat channel messaging",
    SettingsPage.Telegram to "telegram channel messaging bot",
    SettingsPage.Discord to "discord channel messaging bot",
    SettingsPage.Slack to "slack channel messaging bot",
) 

/** All 29 destinations in Mika enum order; labels are Shiina's existing titles. */
val SETTINGS_DESTINATION_INDEX: List<SettingsDestination> =
    SettingsPage.entries.map { page ->
        val (target, blocker) = hostTarget(page)
        SettingsDestination(
            page = page,
            label = LABELS[page] ?: page.name,
            keywords = KEYWORDS[page].orEmpty(),
            hostTarget = target,
            mounted = target.isNotBlank(),
            blocker = blocker,
        )
    }

/** Pure filter: blank query = all; else page name/label/keywords/host target match. */
fun filterDestinationIndex(
    index: List<SettingsDestination>,
    query: String,
): List<SettingsDestination> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return index
    return index.filter { e ->
        e.page.name.lowercase().contains(q) ||
            e.label.lowercase().contains(q) ||
            e.keywords.lowercase().contains(q) ||
            e.hostTarget.lowercase().contains(q)
    }
}

/** Placeholder titles with no P227 page yet (host still routes them to PlaceholderRoute). */
val UNINDEXED_PLACEHOLDER_TITLES: List<String> =
    PLACEHOLDER_TITLES.filter { title ->
        SETTINGS_DESTINATION_INDEX.none { it.hostTarget == "Route.Placeholder:$title" }
    }.sorted()
