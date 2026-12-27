package com.example.shiina.settings2

import java.text.Normalizer

/**
 * P225 in-page focus keys — the same key strings Shiina's
 * `settings/ui/SettingsFocusKey.kt` uses, shared between the search index
 * ([SettingsSearchIndex] entries below) and, once the host consumes them,
 * each sub-page's row highlight. In Shiina today these keys travel in deep
 * links (`shiina://settings/<page>?focus=<key>`) and in the shell's
 * `onOpenDestination` first argument; the sub-pages themselves do not yet
 * scroll/highlight to a key (host-owned — see the P225 wiring report).
 */
object SettingsFocusKey {
    const val OPERATING_PACE = "operating_pace"
    const val ACCESSIBILITY = "accessibility"
    const val SHIZUKU = "shizuku"
    const val WIRELESS = "wireless_debugging"
    const val SPLASH_SKIP = "splash_skip"
    const val LOCK_SCREEN_TASKS = "lock_screen_tasks"
    const val LOCK_SCREEN_CREDENTIAL = "lock_screen_credential"
    const val SCREEN_OFF_BATTERY = "screen_off_battery"
    const val SCREEN_OFF_ALARM = "screen_off_alarm"
    const val PERM_NOTIFICATIONS = "perm_notifications"
    const val PERM_NOTIFICATION_ACCESS = "perm_notification_access"
    const val PERM_PHONE = "perm_phone"
    const val PERM_CONTACTS = "perm_contacts"
    const val APPEARANCE = "appearance"
    const val ACCENT_COLOR = "accent_color"
    const val BACKGROUND_SKIN = "background_skin"
    const val CUSTOM_LOGO = "custom_logo"
    const val APP_LANGUAGE = "app_language"
    const val CAPSULE_IDLE_OPACITY = "capsule_idle_opacity"
    const val CAPSULE_CARD_SIZE = "capsule_card_size"
    const val CAPSULE_HIDE_AT_EDGE = "capsule_hide_at_edge"
    const val CAPSULE_HIDE_FULLSCREEN = "capsule_hide_fullscreen"
    const val CAPSULE_QUICK_SETTINGS = "capsule_quick_settings"
    const val CAPSULE_HOLD_TO_TALK = "capsule_hold_to_talk"
    const val SANDBOX_NETWORK = "sandbox_network"
    const val SANDBOX_USAGE = "sandbox_usage"
    const val SANDBOX_RESET = "sandbox_reset"
    const val MCP_HISTORY = "mcp_history"
    const val REMOTE_DEVICE_ACCESS = "remote_device_access"

    /** Every focus key; tests pin that the search index covers exactly this set, once each. */
    val ALL: Set<String> = setOf(
        LOCK_SCREEN_TASKS, LOCK_SCREEN_CREDENTIAL, SCREEN_OFF_BATTERY, SCREEN_OFF_ALARM,
        PERM_NOTIFICATIONS, PERM_NOTIFICATION_ACCESS, PERM_PHONE, PERM_CONTACTS,
        OPERATING_PACE, ACCESSIBILITY, SHIZUKU, WIRELESS, SPLASH_SKIP,
        APPEARANCE, ACCENT_COLOR, BACKGROUND_SKIN, CUSTOM_LOGO, APP_LANGUAGE,
        CAPSULE_IDLE_OPACITY, CAPSULE_CARD_SIZE, CAPSULE_HIDE_AT_EDGE,
        CAPSULE_HIDE_FULLSCREEN, CAPSULE_QUICK_SETTINGS, CAPSULE_HOLD_TO_TALK,
        SANDBOX_NETWORK, SANDBOX_USAGE, SANDBOX_RESET, MCP_HISTORY, REMOTE_DEVICE_ACCESS,
    )
}

/** Model sub-pages reachable from settings search (Shiina `SettingsModelRoute` parity). */
enum class SettingsModelRoute { Usage, Speech, Voice, CallMode, VoiceServices, Image, Video }

/**
 * Where a search result goes: a settings [Page] (optionally at an in-page
 * [item] focus key), a model sub-route, or a destination outside settings.
 * Named `SettingsSearchDestination` because [SettingsDestination] is the
 * 29-page index row in `SettingsDestinationIndex.kt`.
 */
sealed interface SettingsSearchDestination {
    data class Page(val page: SettingsPage, val item: String? = null) : SettingsSearchDestination
    data object Models : SettingsSearchDestination
    data class ModelRoute(val route: SettingsModelRoute) : SettingsSearchDestination
    data object Plans : SettingsSearchDestination
    data object Files : SettingsSearchDestination
    data object MiniApps : SettingsSearchDestination
    data object ProviderRecommendations : SettingsSearchDestination
    data object Personas : SettingsSearchDestination
    data object Memory : SettingsSearchDestination
    data object Skills : SettingsSearchDestination
    data object Proxy : SettingsSearchDestination
    data object About : SettingsSearchDestination
    /** IMP-163: the guided readiness wizard (Route.Readiness), not a settings page. */
    data object Readiness : SettingsSearchDestination
}

/** Capability gates mirroring Shiina's `SettingsRequirement` (same display conditions). */
enum class SettingsRequirement {
    /** Built-in helper / self-check entries (SDK + helper path present). */
    Recovery,
    /** This build carries the sandbox port. */
    Sandbox,
    /** MCP servers page is wired in. */
    McpServers,
    /** `su` is present on this phone. */
    Root,
    /** Developer-diagnostics pages are shown in this build. */
    Developer,
    /** Persona page is wired in. */
    Personas,
    /** Memory / skills pages are wired in. */
    Memory,
    /** Model sub-page routing is wired in. */
    ModelSubPages,
}

/**
 * One search-index entry (Shiina `SettingsSearchEntry` shape): stable [id]
 * (`[a-z_]+`), [destination], display [title], ancestor [path] labels
 * (nearest last, never the Home groups), capability [requires], and
 * synonym [aliases] matched below path hits. Titles are Shiina's own
 * English row/page strings (the strings the screens actually show), so a
 * search for a visible title always finds its entry.
 */
data class SettingsSearchEntry(
    val id: String,
    val destination: SettingsSearchDestination,
    val title: String,
    val path: List<String> = emptyList(),
    val requires: SettingsRequirement? = null,
    val aliases: List<String> = emptyList(),
)

/** An entry resolved for display/matching in the current language (titles here are already-resolved strings). */
data class SettingsSearchItem(
    val entry: SettingsSearchEntry,
    val title: String,
    val path: String,
    val aliases: List<String> = emptyList(),
)

/** One hit: ranges (into the unfolded title/path) to highlight per matched word. */
data class SettingsSearchHit(
    val item: SettingsSearchItem,
    val titleMatches: List<IntRange>,
    val pathMatches: List<IntRange>,
)

/**
 * Matching/ranking Shiina's `SettingsSearch` (same rules, so the
 * two apps rank identically): the query splits on whitespace and every
 * word must appear in title, path, or aliases; per word, title-start (0) <
 * title word-start (1) < title elsewhere (2) < path (3) < alias (4);
 * ties break on shorter title, then registration order. Comparison folds
 * case and strips Latin diacritics length-preservingly (so highlight
 * ranges index the original strings); other scripts compare as-is.
 */
object SettingsSearch {

    fun search(items: List<SettingsSearchItem>, query: String): List<SettingsSearchHit> {
        val words = fold(query).split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return items.mapNotNull { item -> score(item, words) }
            .sortedWith(compareBy<Pair<SettingsSearchHit, Int>> { it.second }.thenBy { it.first.item.title.length })
            .map { it.first }
    }

    private fun score(item: SettingsSearchItem, words: List<String>): Pair<SettingsSearchHit, Int>? {
        val title = fold(item.title)
        val path = fold(item.path)
        val aliases = item.aliases.map(::fold)
        var total = 0
        for (w in words) {
            val at = title.indexOf(w)
            total += when {
                at == 0 -> 0
                at > 0 && wordStartIn(title, w) -> 1
                at > 0 -> 2
                path.contains(w) -> 3
                aliases.any { it.contains(w) } -> 4
                else -> return null
            }
        }
        return SettingsSearchHit(item, ranges(title, words), ranges(path, words)) to total
    }

    private fun wordStartIn(text: String, word: String): Boolean {
        var at = text.indexOf(word)
        while (at >= 0) {
            if (at == 0 || !text[at - 1].isLetterOrDigit()) return true
            at = text.indexOf(word, at + 1)
        }
        return false
    }

    /** Every occurrence of every word, overlapping/adjacent ranges merged into one. */
    private fun ranges(text: String, words: List<String>): List<IntRange> {
        val found = buildList {
            for (w in words) {
                var at = text.indexOf(w)
                while (at >= 0) {
                    add(at until at + w.length)
                    at = text.indexOf(w, at + 1)
                }
            }
        }.sortedBy { it.first }
        val merged = mutableListOf<IntRange>()
        for (r in found) {
            val last = merged.lastOrNull()
            if (last != null && r.first <= last.last + 1) merged[merged.lastIndex] = last.first..maxOf(last.last, r.last)
            else merged += r
        }
        return merged
    }

    /** Per-char fold (case + Latin diacritics); output length always equals input length. */
    fun fold(text: String): String = buildString(text.length) { for (c in text) append(foldChar(c)) }

    private fun foldChar(c: Char): Char {
        if (c == 'đ' || c == 'Đ') return 'd'
        if (c == 'ı') return 'i'
        val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD)
        val stripped = if (base.length > 1 && base[0].code < LATIN_END &&
            base.drop(1).all { Character.getType(it) == Character.NON_SPACING_MARK.toInt() }
        ) base[0] else c
        return stripped.lowercaseChar()
    }

    private const val LATIN_END = 0x0250
    private val WHITESPACE = Regex("\\s+")
}

/**
 * P225 extended settings search index (Shiina `SettingsSearchIndex` parity,
 * Shiina titles): page entries for every [SettingsPage] except Home (the
 * search box lives there — see [unindexedPages]), in-page entries at
 * [SettingsFocusKey]s, model sub-routes, and outside-settings destinations
 * (plans/files/mini-apps sidebar features, persona/memory/skills, proxy,
 * about). Order is display order for equal scores: settings home order,
 * then sub-pages. Tests pin: every page indexed or explicitly unindexed,
 * every focus key indexed exactly once, ids unique `[a-z_]+`.
 *
 * Shiina divergences, deliberate: titles are the strings Shiina's screens
 * actually show (not resource ids); the Recommendations page routes to
 * Saved tasks (Shiina's RecommendedTasksScreen equivalent) while the
 * provider-support recommendations are a separate `provider_recommendations`
 * entry deep-linking to `Route.Recommendations`; appearance-family in-page entries route to the
 * Appearance page (see `searchHostTarget`).
 */
object SettingsSearchIndex {

    private fun snakeId(page: SettingsPage): String =
        page.name.replace(Regex("(?<=[a-z0-9])(?=[A-Z])"), "_").lowercase(java.util.Locale.ROOT)

    private fun pageEntry(page: SettingsPage) = SettingsSearchEntry(
        id = snakeId(page),
        destination = SettingsSearchDestination.Page(page),
        title = LABELS[page] ?: page.name,
        path = settingsPathOf(page),
        requires = when (page) {
            SettingsPage.ProactiveDiag, SettingsPage.Developer, SettingsPage.RunStats ->
                SettingsRequirement.Developer
            SettingsPage.Root -> SettingsRequirement.Root
            SettingsPage.McpServers -> SettingsRequirement.McpServers
            SettingsPage.Sandbox -> SettingsRequirement.Sandbox
            SettingsPage.SelfCheck -> SettingsRequirement.Recovery
            else -> null
        },
    )

    private fun inPage(
        page: SettingsPage,
        item: String,
        title: String,
        path: List<String>,
        requires: SettingsRequirement? = null,
        aliases: List<String> = emptyList(),
    ) = SettingsSearchEntry(item, SettingsSearchDestination.Page(page, item), title, path, requires, aliases)

    private fun modelRoute(route: SettingsModelRoute, id: String, title: String, path: List<String> = listOf("Models")) =
        SettingsSearchEntry(id, SettingsSearchDestination.ModelRoute(route), title, path, SettingsRequirement.ModelSubPages)

    private val sidebar = "Sidebar"

    val entries: List<SettingsSearchEntry> = listOf(
        SettingsSearchEntry("models", SettingsSearchDestination.Models, "Models"),
        modelRoute(SettingsModelRoute.Usage, "usage", "Token usage"),
        modelRoute(SettingsModelRoute.Speech, "voice_stt", "Speech input", listOf("Models", "Voice")),
        modelRoute(SettingsModelRoute.Voice, "voice_tts", "Read aloud", listOf("Models", "Voice")),
        modelRoute(SettingsModelRoute.CallMode, "call_mode", "Call mode", listOf("Models", "Voice")),
        modelRoute(SettingsModelRoute.VoiceServices, "voice_services", "Voice services", listOf("Models", "Providers")),
        modelRoute(SettingsModelRoute.Image, "image_model", "Image model"),
        modelRoute(SettingsModelRoute.Video, "video_model", "Video model"),
        pageEntry(SettingsPage.WebSearch),

        pageEntry(SettingsPage.PhoneOps),
        SettingsSearchEntry(
            "helper", SettingsSearchDestination.Page(SettingsPage.PhoneOps, SettingsFocusKey.WIRELESS),
            "Phone connection", listOf("Phone control"), SettingsRequirement.Recovery,
            aliases = listOf("helper", "wireless debugging", "usb debugging", "adb"),
        ),
        inPage(SettingsPage.PhoneOps, SettingsFocusKey.SHIZUKU, "Shizuku", listOf("Phone control", "Phone connection"), SettingsRequirement.Recovery),
        // Checklist #70 (settings2 repoint): splash-skip and the screen-off
        // group moved off the pace-only Phone operations page to Phone
        // control; these entries keep their ids/focus keys and land there.
        inPage(SettingsPage.PhoneOps, SettingsFocusKey.SPLASH_SKIP, "Skip splash ads", listOf("Phone control")),
        inPage(SettingsPage.PhoneOps, SettingsFocusKey.LOCK_SCREEN_TASKS, "Screen-off tasks", listOf("Phone control", "Screen off and lock screen")),
        inPage(SettingsPage.PhoneOps, SettingsFocusKey.LOCK_SCREEN_CREDENTIAL, "Lock-screen credential", listOf("Phone control", "Screen off and lock screen")),
        pageEntry(SettingsPage.Permissions),
        inPage(SettingsPage.Permissions, SettingsFocusKey.ACCESSIBILITY, "Accessibility", listOf("Permissions")),
        inPage(SettingsPage.Permissions, SettingsFocusKey.PERM_NOTIFICATIONS, "Notifications", listOf("Permissions")),
        inPage(SettingsPage.Permissions, SettingsFocusKey.SCREEN_OFF_BATTERY, "Battery optimisation", listOf("Permissions")),
        inPage(SettingsPage.Permissions, SettingsFocusKey.SCREEN_OFF_ALARM, "Exact alarms", listOf("Permissions")),
        inPage(SettingsPage.Permissions, SettingsFocusKey.PERM_NOTIFICATION_ACCESS, "Notification access", listOf("Permissions")),
        inPage(SettingsPage.Permissions, SettingsFocusKey.PERM_PHONE, "Phone", listOf("Permissions")),
        inPage(SettingsPage.Permissions, SettingsFocusKey.PERM_CONTACTS, "Contacts", listOf("Permissions")),
        pageEntry(SettingsPage.DeviceDirectories),
        pageEntry(SettingsPage.AppAccess),
        pageEntry(SettingsPage.Proactive),
        SettingsSearchEntry(
            "proactive_apps", SettingsSearchDestination.Page(SettingsPage.ProactiveDiag),
            "Read apps", listOf("Read notifications"),
        ),
        pageEntry(SettingsPage.ProactiveDiag),
        pageEntry(SettingsPage.MessagingChannels),
        pageEntry(SettingsPage.Wechat),
        pageEntry(SettingsPage.Telegram),
        pageEntry(SettingsPage.Discord),
        pageEntry(SettingsPage.Slack),

        inPage(SettingsPage.PhoneOps, SettingsFocusKey.OPERATING_PACE, "Operating pace", listOf("Phone control", "Work")),
        pageEntry(SettingsPage.AppPace),

        pageEntry(SettingsPage.Capsule),
        inPage(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_IDLE_OPACITY, "Idle opacity", listOf("Floating capsule")),
        inPage(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_CARD_SIZE, "Card size", listOf("Floating capsule")),
        inPage(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_HIDE_AT_EDGE, "Hide at edge", listOf("Floating capsule")),
        inPage(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_HIDE_FULLSCREEN, "Hide in fullscreen", listOf("Floating capsule")),
        inPage(SettingsPage.Capsule, SettingsFocusKey.CAPSULE_QUICK_SETTINGS, "Quick Settings tile", listOf("Floating capsule")),
        pageEntry(SettingsPage.CapsuleEntries),
        inPage(SettingsPage.CapsuleEntries, SettingsFocusKey.CAPSULE_HOLD_TO_TALK, "Hold to talk", listOf("Floating capsule", "Capsule entries")),

        pageEntry(SettingsPage.Language),
        inPage(
            SettingsPage.Language, SettingsFocusKey.APPEARANCE, "Appearance",
            listOf("Language & appearance"), aliases = listOf("light", "dark", "theme"),
        ),
        inPage(SettingsPage.Language, SettingsFocusKey.ACCENT_COLOR, "Accent color", listOf("Language & appearance")),
        inPage(
            SettingsPage.Language, SettingsFocusKey.BACKGROUND_SKIN, "Background skin",
            listOf("Language & appearance"), aliases = listOf("custom background", "background image"),
        ),
        inPage(
            SettingsPage.Language, SettingsFocusKey.CUSTOM_LOGO, "Custom logo",
            listOf("Language & appearance"), aliases = listOf("custom image"),
        ),
        inPage(SettingsPage.Language, SettingsFocusKey.APP_LANGUAGE, "App language", listOf("Language & appearance")),

        SettingsSearchEntry("personas", SettingsSearchDestination.Personas, "Persona", requires = SettingsRequirement.Personas),

        pageEntry(SettingsPage.Backup),

        pageEntry(SettingsPage.Advanced),
        pageEntry(SettingsPage.ComputerAccess),
        inPage(SettingsPage.ComputerAccess, SettingsFocusKey.MCP_HISTORY, "Computer connection history", listOf("Connect a computer")),
        inPage(SettingsPage.ComputerAccess, SettingsFocusKey.REMOTE_DEVICE_ACCESS, "Remote device access", listOf("Connect a computer")),
        pageEntry(SettingsPage.McpServers),
        SettingsSearchEntry("skills", SettingsSearchDestination.Skills, "Skills", requires = SettingsRequirement.Memory),
        SettingsSearchEntry("memory", SettingsSearchDestination.Memory, "Memory", requires = SettingsRequirement.Memory),
        pageEntry(SettingsPage.Plugins),
        pageEntry(SettingsPage.Root),
        pageEntry(SettingsPage.EnvVars),
        SettingsSearchEntry("proxy", SettingsSearchDestination.Proxy, "Network proxy", listOf("Advanced")),
        pageEntry(SettingsPage.Sandbox).copy(aliases = listOf("scripts", "files and computing environment")),
        inPage(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_NETWORK, "Sandbox network", listOf("Advanced", "Sandbox"), SettingsRequirement.Sandbox),
        inPage(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_USAGE, "Sandbox usage", listOf("Advanced", "Sandbox"), SettingsRequirement.Sandbox),
        inPage(SettingsPage.Sandbox, SettingsFocusKey.SANDBOX_RESET, "Reset sandbox workspace", listOf("Advanced", "Sandbox"), SettingsRequirement.Sandbox),
        pageEntry(SettingsPage.SelfCheck),
        SettingsSearchEntry(
            "readiness", SettingsSearchDestination.Readiness,
            "Readiness", listOf("Self-check"), SettingsRequirement.Recovery,
            aliases = listOf("readiness score", "permission health", "transport health", "fix next", "wizard"),
        ),
        pageEntry(SettingsPage.Developer),
        pageEntry(SettingsPage.RunStats),

        SettingsSearchEntry("about", SettingsSearchDestination.About, "About"),

        SettingsSearchEntry("plans", SettingsSearchDestination.Plans, "Scheduled tasks", listOf(sidebar)),
        SettingsSearchEntry("miniapps", SettingsSearchDestination.MiniApps, "Mini apps", listOf(sidebar)),
        SettingsSearchEntry("files", SettingsSearchDestination.Files, "Files", listOf(sidebar)),
        SettingsSearchEntry(
            "recommendations", SettingsSearchDestination.Page(SettingsPage.Recommendations),
            LABELS[SettingsPage.Recommendations] ?: "Recommendations", listOf(sidebar),
        ),
        SettingsSearchEntry(
            "provider_recommendations", SettingsSearchDestination.ProviderRecommendations, "Provider recommendations",
            listOf("Models"), aliases = listOf("what your saved providers support", "model support"),
        ),
    )

    /** Pages deliberately absent from search, with the reason (Shiina's `unindexedPages` contract). */
    val unindexedPages: Map<SettingsPage, String> = mapOf(
        SettingsPage.Home to "The settings home itself — the search box is on this page",
    )

    /** Entries visible under capability set [have] (null-requirement entries always show). */
    fun available(have: Set<SettingsRequirement>): List<SettingsSearchEntry> =
        entries.filter { it.requires == null || it.requires in have }

    /** Resolves entries to display items (titles/paths are already display strings in Shiina). */
    fun resolve(entries: List<SettingsSearchEntry>): List<SettingsSearchItem> =
        entries.map { entry ->
            SettingsSearchItem(entry, entry.title, entry.path.joinToString(" › "), entry.aliases)
        }
}
