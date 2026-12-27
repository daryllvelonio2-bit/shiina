package com.example.shiina.settings2

import com.example.shiina.settings.SettingsRoute

/**
 * P225/P227 — the 29 `SettingsPage` destinations (Shiina `SettingsNavigation.kt`,
 * copied as data only), each with the Shiina host target that exists today
 * or the exact blocker when none does.
 *
 * [mounted] is true only when a real screen/destination exists in this tree
 * (re-audited 2026-12-16 code-only against `ShiinaApp.kt` routes and
 * `settings/FeaturePages.kt` branches):
 * - `Route.*` names are real targets in `ShiinaApp` (e.g. `Route.SelfCheck`
 *   mounts `selfcheck/SelfCheckRoot`, `Route.AppAccess` mounts
 *   `settings/AppAccessScreen`).
 * - `Route.Feature:<key>` names are real `FeaturePage` branches in
 *   `settings/FeaturePages.kt` keyed by `<key>` (e.g. `Route.Feature:Run records`
 *   mounts `runrecords/RunRecordsRoot`, `Route.Feature:Root` mounts
 *   `settings/ui/RootScreen`), reachable via `ShiinaApp`'s `Route.Feature`.
 * Everything else is listed with [blocker] naming the exact missing host
 * piece (file + class/route) — never implied reachable.
 *
 * Deep links (P225): every destination has a stable
 * `shiina://settings/<page-name-lowercase>` link ([SettingsDestination.deepLink]);
 * [parseSettingsDeepLink] resolves such a URI (or a bare page name / label)
 * back to its index entry. Host consumption is wired (`ShiinaApp` routes
 * `intent.data` through [parseSettingsDeepLink] + `openHostTarget`; the
 * manifest declares the `shiina://settings` VIEW/BROWSABLE filter).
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
    // Checklist #74: Device directories' canonical door is the Permissions
    // sub-row, so its search path/parent is Permissions (was PhoneOps).
    SettingsPage.DeviceDirectories -> SettingsPage.Permissions
    SettingsPage.AppAccess, SettingsPage.SelfCheck,
    SettingsPage.AppPace -> SettingsPage.PhoneOps
    SettingsPage.RunStats, SettingsPage.ProactiveDiag -> SettingsPage.Developer
}

fun SettingsPage.depth(): Int =
    if (this == SettingsPage.Home) 0 else 1 + parent().depth()

/**
 * Ancestor labels for [page], nearest last, excluding Home (Shiina search
 * paths never name the home groups, only the parent pages). Home -> empty.
 */
internal fun settingsPathOf(page: SettingsPage): List<String> {
    val chain = mutableListOf<String>()
    var current = page.parent()
    while (current != SettingsPage.Home) {
        chain += LABELS[current] ?: current.name
        current = current.parent()
    }
    return chain.reversed()
}

data class SettingsDestination(
    val page: SettingsPage,
    val label: String,
    val keywords: String,
    /** Shiina host target id; blank when [mounted] is false. */
    val hostTarget: String,
    val mounted: Boolean,
    /** Exact missing host piece when unmounted; blank when mounted. */
    val blocker: String = "",
    /**
     * Ancestor page labels, nearest last (`"Advanced › Developer options"`),
     * excluding Home — the search path shown under the label (Shiina parity).
     * Blank for Home itself.
     */
    val path: String = "",
) {
    /** P225 stable deep link for this destination, e.g. `shiina://settings/permissions`. */
    val deepLink: String get() = "shiina://settings/${page.name.lowercase()}"
}

/**
 * P225 — resolves a deep-link URI (or bare page name / label / entry id) to
 * its index entry, case-insensitively. Accepts the
 * [SettingsDestination.deepLink] shape (`shiina://settings/<page>`), the
 * same URI percent-encoded, slugified (`device-directories`), with `_`
 * separators (`device_directories`), a trailing slash or `?query`
 * (including `?focus=<key>` for in-page entries), a bare [SettingsPage]
 * name, or a destination label. Returns null for anything else — never
 * guesses a page.
 */
fun parseSettingsDeepLink(uri: String?): SettingsDestination? {
    val slug = deepLinkSlug(uri) ?: return null
    val norm = slug.lowercase(java.util.Locale.ROOT).replace('_', '-').trim('-')
    if (norm.isEmpty()) return null
    return SETTINGS_DESTINATION_INDEX.firstOrNull { entry ->
        norm == entry.page.name.lowercase(java.util.Locale.ROOT) ||
            norm == slugify(entry.label) ||
            norm == entry.deepLink.removePrefix(DEEP_LINK_PREFIX) ||
            entry.label.equals(slug, ignoreCase = true)
    }
}

/**
 * P225 — like [parseSettingsDeepLink] but over the extended search index
 * ([SettingsSearchIndex.entries]): resolves entry ids (`helper`,
 * `app_pace`), page deep links, and page+focus pairs
 * (`shiina://settings/phoneops?focus=shizuku`). Hosts that consume focus
 * keys pass `entry.destination` onward; hosts that only route pages use
 * [parseSettingsDeepLink] as before.
 */
fun parseSettingsSearchDeepLink(uri: String?): SettingsSearchEntry? {
    val slug = deepLinkSlug(uri) ?: return null
    val focus = uri?.substringAfter('?', "")
        ?.split('&')?.firstOrNull { it.startsWith("focus=") }
        ?.removePrefix("focus=")?.trim()?.takeIf { it.isNotEmpty() }
    val norm = slug.lowercase(java.util.Locale.ROOT).replace('-', '_')
    return SettingsSearchIndex.entries.firstOrNull { entry ->
        val dest = entry.destination
        entry.id == norm ||
            (dest is SettingsSearchDestination.Page &&
                (focus == null || dest.item == focus) &&
                (dest.page.name.equals(slug, ignoreCase = true) ||
                    slugify(dest.page.name).replace('-', '_') == norm ||
                    norm == dest.page.name.lowercase(java.util.Locale.ROOT)))
    }
}

/** Extracts and percent-decodes the `<page>` slug from a deep link or bare name; null when absent/foreign-scheme. */
internal fun deepLinkSlug(uri: String?): String? {
    val raw = uri?.trim()?.substringBefore('?')?.trimEnd('/') ?: return null
    if (raw.isEmpty()) return null
    val slug = when {
        raw.startsWith(DEEP_LINK_PREFIX, ignoreCase = true) ->
            raw.substring(DEEP_LINK_PREFIX.length).substringAfter('/').substringBefore('/')
        raw.contains("://") -> return null
        else -> raw
    }
    val decoded = runCatching { java.net.URLDecoder.decode(slug, "UTF-8") }.getOrDefault(slug)
    return decoded.trim().takeIf { it.isNotEmpty() }
}

/** Label slug: lowercase, every non-alphanumeric run becomes one `-`, edges trimmed. Pure. */
internal fun slugify(label: String): String =
    label.lowercase(java.util.Locale.ROOT).replace(Regex("[^a-z0-9]+"), "-").trim('-')

/** Scheme/authority prefix every [SettingsDestination.deepLink] starts with. */
const val DEEP_LINK_PREFIX: String = "shiina://settings/"

/**
 * Resolves a [SettingsSearchDestination] to the Shiina host target the
 * shell passes its callback (`Route.X` / `Route.Feature:<key>`, blank when
 * the destination has no page). In-page appearance-family items route to
 * the Appearance page, which owns accent/background in Shiina (Shiina keeps
 * them on the Language page); moved splash/screen-off items route to
 * Phone control, which owns them since #70 (their entry pages stay
 * PhoneOps so ids/deep links are unchanged); all other in-page items route
 * to their page.
 */
internal fun searchHostTarget(destination: SettingsSearchDestination): String =
    when (destination) {
        is SettingsSearchDestination.Page -> when (destination.item) {
            SettingsFocusKey.APPEARANCE, SettingsFocusKey.ACCENT_COLOR,
            SettingsFocusKey.BACKGROUND_SKIN, SettingsFocusKey.CUSTOM_LOGO -> "Route.Appearance"
            SettingsFocusKey.SPLASH_SKIP, SettingsFocusKey.LOCK_SCREEN_TASKS,
            SettingsFocusKey.LOCK_SCREEN_CREDENTIAL -> "Route.PhoneControl"
            else -> hostTarget(destination.page).first
        }
        SettingsSearchDestination.Models -> "Route.Models"
        SettingsSearchDestination.ProviderRecommendations -> "Route.Recommendations"
        is SettingsSearchDestination.ModelRoute -> when (destination.route) {
            SettingsModelRoute.Usage -> "Route.Feature:${com.example.shiina.settings.Feature.TOKEN}"
            SettingsModelRoute.Speech -> "Route.Feature:${com.example.shiina.settings.Feature.SPEECH_MODELS}"
            SettingsModelRoute.Voice -> "Route.Feature:${com.example.shiina.settings.Feature.VOICE_MODEL}"
            SettingsModelRoute.CallMode -> "Route.Feature:${com.example.shiina.settings.Feature.VOICE_HUB}"
            SettingsModelRoute.VoiceServices -> "Route.Feature:${com.example.shiina.settings.Feature.VOICE_SERVICES}"
            SettingsModelRoute.Image -> "Route.Feature:${com.example.shiina.settings.Feature.IMAGE_MODEL}"
            SettingsModelRoute.Video -> "Route.Feature:${com.example.shiina.settings.Feature.VIDEO_MODEL}"
        }
        SettingsSearchDestination.Plans -> "Route.Plans"
        SettingsSearchDestination.Files -> "Route.Files"
        SettingsSearchDestination.MiniApps -> "Route.MiniApps"
        SettingsSearchDestination.Personas -> "Route.Feature:${com.example.shiina.settings.Feature.PERSONA}"
        SettingsSearchDestination.Memory -> "Route.Feature:${com.example.shiina.settings.Feature.MEMORY}"
        SettingsSearchDestination.Skills -> "Route.Feature:${com.example.shiina.settings.Feature.SKILLS}"
        SettingsSearchDestination.Proxy -> "Route.Feature:${com.example.shiina.settings.Feature.PROXY}"
        SettingsSearchDestination.About -> "Route.About"
        // IMP-163: Readiness is its own wizard route (setup/ReadinessWizardRoot),
        // not the SelfCheck settings page the entry previously pointed at.
        SettingsSearchDestination.Readiness -> "Route.Readiness"
    }

/** Real placeholder titles grepped from SettingsScreens.kt/ShiinaApp.kt today.
 * Checklist #98/#99/#102: "Source code" / "Download sources" / "Send feedback"
 * titles are kept here deliberately — the About rows no longer push them
 * (they open directly), but the Feature keys stay resolvable aliases
 * (UiCommands `open_*`, saved stacks) that re-open + pop via
 * FeaturePages.ExternalLinkRedirect, so the titles are still real keys. */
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
    SettingsRoute.Proactive -> "Route.Feature:Read notifications"
    SettingsRoute.Skills -> "Route.Feature:Skills"
    SettingsRoute.Backup -> "Route.Feature:Backup & data"
    SettingsRoute.SavedTasks -> "Route.SavedTasks"
    SettingsRoute.SafetyPolicies -> "Route.SafetyPolicies"
}

internal val LABELS = mapOf(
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

/**
 * Page -> Shiina target. Mounted only on a grepped real destination
 * (2026-12-16 re-audit: `ShiinaApp` `Route.*` cases and `FeaturePages`
 * `FeaturePage` branches; see class KDoc).
 */
private fun hostTarget(page: SettingsPage): Pair<String, String> = when (page) {
    SettingsPage.Home -> "Route.Settings" to ""
    SettingsPage.Advanced -> routeTarget(SettingsRoute.Advanced).orEmpty() to ""
    // ShiinaApp has a dedicated Route.PhoneOps (phoneops/PhoneOpsRoot, pace only) besides PhoneControl.
    SettingsPage.PhoneOps -> "Route.PhoneOps" to ""
    // Checklist #65/#66: the Language destination IS the unified
    // "Language & appearance" page (Route.Appearance, language picker
    // inline as its Language group). The old Route.Feature:Language
    // target stays resolvable as a Feature-key alias to the same page.
    SettingsPage.Language -> "Route.Appearance" to ""
    SettingsPage.Backup -> "Route.Feature:Backup & data" to ""
    SettingsPage.Proactive -> "Route.Feature:Read notifications" to ""
    SettingsPage.Permissions -> routeTarget(SettingsRoute.Permissions).orEmpty() to ""
    // ShiinaApp Route.SelfCheck mounts selfcheck/SelfCheckRoot (P233).
    SettingsPage.SelfCheck -> "Route.SelfCheck" to ""
    // ShiinaApp Route.AppAccess mounts settings/AppAccessScreen; settings2/AppAccessRoot stays unwired.
    SettingsPage.AppAccess -> "Route.AppAccess" to ""
    // ShiinaApp Route.AppPace is a kept alias of Route.PhoneOps (phoneops/PhoneOpsRoot).
    SettingsPage.AppPace -> "Route.AppPace" to ""
    // Feature.RUN_RECORDS mounts runrecords/RunRecordsRoot (P238).
    SettingsPage.RunStats -> "Route.Feature:Run records" to ""
    // Feature.ROOT mounts settings/ui/RootScreen.
    SettingsPage.Root -> "Route.Feature:Root" to ""
    SettingsPage.ComputerAccess -> "Route.Feature:Connect a computer" to ""
    SettingsPage.McpServers -> "Route.Feature:MCP servers" to ""
    // Feature.DEV mounts diagnostics/DeveloperOptionsRoot via DeveloperOptionsHostPage.
    SettingsPage.Developer -> "Route.Feature:Developer options" to ""
    // Feature.WEB_SEARCH mounts settings2/WebSearchRoot (mode radios + endpoint/service store).
    SettingsPage.WebSearch -> "Route.Feature:Web search" to ""
    SettingsPage.MessagingChannels -> "Route.Feature:Messaging channels" to ""
    // Feature.FLOATING mounts CapsuleSettingsHostPage (capsule/CapsuleSettingsRoot).
    SettingsPage.Capsule -> "Route.Feature:Floating capsule" to ""
    SettingsPage.Plugins -> "Route.Feature:Plugins" to ""
    // Feature.RUNTIME mounts RuntimePage (sandbox/workspace facts); settings2/SandboxRoot
    // is now mounted as its own destination below (Route.Sandbox).
    SettingsPage.Sandbox -> "Route.Sandbox" to ""
    SettingsPage.EnvVars -> "Route.Feature:Environment variables" to ""
    // IMP-066: no separate ProactiveDiagRoot page exists (its body is the
    // Diagnostics section of the one Read notifications page, ProactiveRoots
    // `settingsFocus("diagnostics", ...)`); the #focus:diagnostics suffix is
    // the existing in-page focus pattern (ShiinaApp Route.Feature parsing ->
    // FeaturePage focusKey), so this lands scrolled to Diagnostics.
    SettingsPage.ProactiveDiag -> "Route.Feature:Read notifications#focus:diagnostics" to ""
    // Shiina's Recommendations page is the saved-tasks list (RecommendedTasksScreen);
    // Shiina's equivalent is Route.SavedTasks (tasks/SavedTasksRoot). The
    // provider-support RecommendationsRoot is a ModelsHub sub-row with its own
    // real route (Route.Recommendations, #47), indexed separately in
    // SettingsSearchIndex as "provider_recommendations" deep-linking there.
    // Polish: this destination now routes to the provider Recommendations
    // page instead (Route.Recommendations), which is the live page the
    // search index already exposes as provider_recommendations; the
    // saved-tasks list stays reachable from the drawer. Tests pinning the
    // old SavedTasks target are updated with it.
    SettingsPage.Recommendations -> "Route.Recommendations" to ""
    // Per-channel destinations open the channel editor directly (P225 coarse
    // targets): the host encodes the channel id in the Feature route param
    // (`Messaging channels#<channelId>`); ChannelSetupRoot(channelId) opens
    // that editor instead of the four-channel list. The generic
    // MessagingChannels destination above stays list-first.
    SettingsPage.Wechat -> "Route.Feature:Messaging channels#wechat" to ""
    SettingsPage.Telegram -> "Route.Feature:Messaging channels#telegram" to ""
    SettingsPage.Discord -> "Route.Feature:Messaging channels#discord" to ""
    SettingsPage.Slack -> "Route.Feature:Messaging channels#slack" to ""
    SettingsPage.CapsuleEntries -> "Route.Feature:Floating capsule" to ""
    // Checklist #74: one canonical door (Route.DeviceDirectories — the
    // Permissions sub-row in PermissionsRoot) mounts
    // settings2/DeviceDirectoriesRoot, and every row on it opens in Files
    // (grant rows via the content:// param, app rows via the path param;
    // see the Route.Files mount). The Feature keys are kept aliases only:
    // Route.Feature:Folder access / :Device directories mount the same
    // page under the same "Device directories" title (FeaturePages).
    SettingsPage.DeviceDirectories -> "Route.DeviceDirectories" to ""
    else -> "" to blockerFor(page)
}

private fun blockerFor(page: SettingsPage): String =
    "No Shiina destination exists for ${page.name} yet (host-owned ShiinaApp route)."

private val KEYWORDS = mapOf(
    SettingsPage.Home to "settings home status storage version build",
    SettingsPage.Advanced to "extensions plugins runtime proxy developer",
    SettingsPage.PhoneOps to "phone control accessibility pace splash skip phone operations operating pace per-app",
    SettingsPage.Permissions to "access notifications accessibility overlay battery grants microphone sms call contacts calendar location media photos exact alarms usage install shizuku root folder app access read notifications default assistant keep-alive keepalive",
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
    SettingsPage.DeviceDirectories to "directories files storage paths device folder access granted folders saf",
    SettingsPage.RunStats to "runs statistics task stats history records",
    SettingsPage.ProactiveDiag to "proactive diagnostics producer notifications log",
    SettingsPage.Recommendations to "recommendations saved tasks checklists recommended tasks",
    SettingsPage.CapsuleEntries to "capsule entries pinned items shortcuts",
    SettingsPage.Wechat to "wechat channel messaging",
    SettingsPage.Telegram to "telegram channel messaging bot",
    SettingsPage.Discord to "discord channel messaging bot",
    SettingsPage.Slack to "slack channel messaging bot",
) 

/** All 29 destinations in Shiina enum order; labels are Shiina's existing titles. */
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
            path = settingsPathOf(page).joinToString(" › "),
        )
    }

/**
 * Pure filter over the 29-page index: blank query = the whole index in
 * registration order (the shell's landing list); otherwise Shiina-ranked
 * multi-word matching ([SettingsSearch.search]) over label (title), path,
 * and aliases (keywords + page name + host target). Every query word must
 * match somewhere; single-word queries behave as the old substring filter
 * (name/label/keywords/target), multi-word queries must all match.
 */
fun filterDestinationIndex(
    index: List<SettingsDestination>,
    query: String,
): List<SettingsDestination> {
    if (query.isBlank()) return index
    val byPage = index.associateBy { it.page.name.lowercase(java.util.Locale.ROOT) }
    val items = index.map { e ->
        SettingsSearchItem(
            entry = SettingsSearchEntry(
                id = e.page.name.lowercase(java.util.Locale.ROOT),
                destination = SettingsSearchDestination.Page(e.page),
                title = e.label,
            ),
            title = e.label,
            path = e.path,
            aliases = (e.keywords.split(' ') + e.page.name + e.hostTarget).filter { it.isNotBlank() },
        )
    }
    return SettingsSearch.search(items, query).mapNotNull { hit ->
        byPage[hit.item.entry.id]
    }
}

/**
 * Placeholder titles with no P227 page yet. A title counts as indexed when
 * any destination's host target ends with `:<title>` (the current
 * `Route.Feature:<key>` form; FeaturePages keys are the same human titles).
 */
val UNINDEXED_PLACEHOLDER_TITLES: List<String> =
    PLACEHOLDER_TITLES.filter { title ->
        SETTINGS_DESTINATION_INDEX.none { it.hostTarget.endsWith(":$title") }
    }.sorted()
