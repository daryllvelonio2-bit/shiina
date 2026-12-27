package com.example.shiina.settings2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * P225 JVM tests: ranked multi-word search ([SettingsSearch]) over the
 * extended index ([SettingsSearchIndex]), deep-link parsing, and the
 * upgraded [filterDestinationIndex]. Mirrors Shiina's SettingsSearchTest /
 * SettingsSearchIndexTest invariants adapted for Shiina's string titles.
 */
class SettingsSearchTest {

    private fun item(id: String, title: String, path: String = "", aliases: List<String> = emptyList()) =
        SettingsSearchItem(SettingsSearchEntry(id, SettingsSearchDestination.Models, title), title, path, aliases)

    private val sample = listOf(
        item("plans", "Scheduled tasks", "Capabilities"),
        item("during_work", "Task running", "Preferences"),
        item("sandbox", "Files & computing environment", "Advanced › Runtime"),
        item("files", "Files", "Capabilities"),
        item("checklists", "Saved checklists", "Data › Saved tasks"),
    )

    private fun ids(query: String, items: List<SettingsSearchItem> = sample) =
        SettingsSearch.search(items, query).map { it.item.entry.id }

    @Test
    fun blankOrUnknownQueryFindsNothing() {
        assertTrue(ids("").isEmpty())
        assertTrue(ids("   ").isEmpty())
        assertTrue(ids("nonexistent").isEmpty())
    }

    @Test
    fun everyWordMustMatchTitleOrPath() {
        assertEquals(listOf("sandbox"), ids("files runtime"))
        assertEquals(listOf("checklists"), ids("checklists data"))
        assertTrue(ids("files preferences").isEmpty())
    }

    @Test
    fun matchingIgnoresCase() {
        assertEquals(listOf("plans"), ids("SCHEDULED"))
    }

    /** Title start > word start > title middle > path only; ties by shorter title, then registration order. */
    @Test
    fun titleMatchesRankAbovePathMatches() {
        assertEquals(listOf("files", "sandbox"), ids("files"))
        assertEquals(listOf("during_work", "plans", "checklists"), ids("task"))
        assertEquals(listOf("files", "plans"), ids("capab"))
    }

    @Test
    fun latinAccentsAreOptionalButOtherScriptsAreKept() {
        val vi = listOf(item("lang", "Ngôn ngữ và giao diện"), item("about", "Giới thiệu Shiina"))
        assertEquals(listOf("lang"), ids("ngon ngu", vi))
        assertEquals(listOf("lang"), ids("Ngôn", vi))
        assertEquals(listOf("d"), ids("duong", listOf(item("d", "Đường dẫn"))))
        assertEquals(listOf("dev"), ids("ileri", listOf(item("dev", "İleri düzey"))))
        assertEquals(listOf("a"), ids("설", listOf(item("a", "설정"), item("b", "선택"))))
    }

    @Test
    fun highlightsEveryMatchedWordInTitleAndPath() {
        val hit = SettingsSearch.search(sample, "comp run").single()
        assertEquals("sandbox", hit.item.entry.id)
        assertEquals(listOf(8..11), hit.titleMatches)
        assertEquals(listOf(11..13), hit.pathMatches)
    }

    @Test
    fun overlappingHighlightsAreMerged() {
        val hit = SettingsSearch.search(listOf(item("a", "Saved checklists")), "check checklists").single()
        assertEquals(listOf(6..15), hit.titleMatches)
        assertTrue(hit.pathMatches.isEmpty())
    }

    @Test
    fun foldingKeepsLengthSoRangesPointIntoTheOriginalText() {
        for (text in listOf("Ngôn ngữ và giao diện", "İleri düzey", "חיפוש בהגדרות", "Поиск в настройках", "ابحث في الإعدادات", "설정")) {
            assertEquals(text.length, SettingsSearch.fold(text).length)
        }
    }

    @Test
    fun aliasMatchesRankBelowTitleAndPathWithoutSpuriousHighlights() {
        val items = listOf(
            item("alias_only", "Appearance", "Preferences › Language", aliases = listOf("Always dark")),
            item("path_hit", "Accent color", "Dark theme"),
            item("title_hit", "Dark mode", "Preferences"),
        )
        val hits = SettingsSearch.search(items, "dark")
        assertEquals(listOf("title_hit", "path_hit", "alias_only"), hits.map { it.item.entry.id })
        val aliasHit = hits.last()
        assertTrue(aliasHit.titleMatches.isEmpty())
        assertTrue(aliasHit.pathMatches.isEmpty())
    }

    // ------------------------------------------------------------ index invariants

    @Test
    fun everySettingsPageIsSearchableOrExplicitlyLeftOut() {
        val entries = SettingsSearchIndex.entries
        val indexed = entries.mapNotNull { (it.destination as? SettingsSearchDestination.Page)?.takeIf { d -> d.item == null }?.page }.toSet()
        val leftOut = SettingsSearchIndex.unindexedPages.keys
        val missing = SettingsPage.entries.filter { it !in indexed && it !in leftOut }
        assertTrue("settings pages with no search entry and no reason: $missing", missing.isEmpty())
        assertTrue("pages both indexed and unindexed", (indexed intersect leftOut).isEmpty())
        for ((page, reason) in SettingsSearchIndex.unindexedPages) assertTrue("$page needs a reason", reason.isNotBlank())
        assertEquals(setOf(SettingsPage.Home), leftOut)
    }

    @Test
    fun inPageItemsUseKnownFocusKeysAndCoverThemAll() {
        val entries = SettingsSearchIndex.entries
        val keyed = entries.mapNotNull { it.destination as? SettingsSearchDestination.Page }.filter { it.item != null }
        val items = keyed.map { it.item!! }
        assertTrue("unknown focus keys: ${items.filterNot { it in SettingsFocusKey.ALL }}", items.all { it in SettingsFocusKey.ALL })
        assertEquals(SettingsFocusKey.ALL, items.toSet())
        val pairs = keyed.map { it.page to it.item }
        assertEquals(pairs.distinct(), pairs)
    }

    @Test
    fun entryIdsAreUniqueAndStable() {
        val ids = SettingsSearchIndex.entries.map { it.id }
        assertEquals(ids.distinct(), ids)
        assertTrue(ids.all { it.matches(Regex("[a-z_]+")) })
    }

    @Test
    fun entriesNeedingAMissingCapabilityAreHidden() {
        val entries = SettingsSearchIndex.entries
        val none = SettingsSearchIndex.available(emptySet()).map { it.id }.toSet()
        val all = SettingsSearchIndex.available(SettingsRequirement.entries.toSet()).map { it.id }.toSet()
        assertEquals(entries.map { it.id }.toSet(), all)
        for (e in entries) assertEquals(e.id, e.requires == null, e.id in none)
        for (id in listOf("developer", "run_stats", "root", "sandbox", "sandbox_network", "self_check", "personas", "memory", "skills", "usage", "voice_tts", "helper", "shizuku")) {
            assertTrue("$id must not appear unconditionally", id !in none)
        }
        assertTrue("device_directories is unconditional", "device_directories" in none)
        val devOnly = SettingsSearchIndex.available(setOf(SettingsRequirement.Developer)).map { it.id }
        assertTrue("developer" in devOnly && "run_stats" in devOnly && "root" !in devOnly)
    }

    @Test
    fun everyEntryIsFoundByItsOwnTitle() {
        val items = SettingsSearchIndex.resolve(SettingsSearchIndex.entries)
        for (item in items) {
            assertTrue("${item.entry.id} title blank", item.title.isNotBlank())
            val hits = SettingsSearch.search(items, item.title)
            assertTrue("searching its own title misses ${item.entry.id}", hits.any { it.item.entry.id == item.entry.id })
            for (alias in item.aliases) {
                assertTrue("${item.entry.id} alias blank", alias.isNotBlank())
                assertTrue("searching alias misses ${item.entry.id}", SettingsSearch.search(items, alias).any { it.item.entry.id == item.entry.id })
            }
        }
    }

    @Test
    fun sidebarFeaturesCarryTheSidebarPath() {
        val byId = SettingsSearchIndex.entries.associateBy { it.id }
        for (id in listOf("plans", "miniapps", "files", "recommendations")) {
            assertEquals(id, "Sidebar", byId.getValue(id).path.first())
        }
        assertEquals(
            SettingsSearchDestination.Page(SettingsPage.Recommendations),
            byId.getValue("recommendations").destination,
        )
    }

    @Test
    fun recommendationsPageRoutesToRecommendationsPage() {
        // Polish (P225 coarse targets): the Recommendations destination now
        // routes to the live provider Recommendations page (Route.Recommendations)
        // instead of the saved-tasks list; SavedTasks stays drawer-reachable.
        val entry = SETTINGS_DESTINATION_INDEX.first { it.page == SettingsPage.Recommendations }
        assertEquals("Route.Recommendations", entry.hostTarget)
        assertTrue(entry.mounted)
    }

    @Test
    fun providerRecommendationsRoutesToRecommendationsPage() {
        val byId = SettingsSearchIndex.entries.associateBy { it.id }
        val entry = byId.getValue("provider_recommendations")
        assertEquals(
            SettingsSearchDestination.ProviderRecommendations,
            entry.destination,
        )
        assertEquals("Route.Recommendations", searchHostTarget(entry.destination))
    }

    @Test
    fun readinessEntryRoutesToReadinessWizard() {
        // IMP-163: the readiness search entry opens the guided wizard
        // (Route.Readiness), not the SelfCheck settings page.
        val byId = SettingsSearchIndex.entries.associateBy { it.id }
        val entry = byId.getValue("readiness")
        assertEquals(SettingsSearchDestination.Readiness, entry.destination)
        assertEquals("Route.Readiness", searchHostTarget(entry.destination))
        val items = SettingsSearchIndex.resolve(SettingsSearchIndex.entries)
        assertTrue(
            SettingsSearch.search(items, "readiness score").any { it.item.entry.id == "readiness" },
        )
    }

    // ------------------------------------------------------------ deep links

    @Test
    fun deepLinkParsesPageSlugForms() {
        assertEquals(SettingsPage.DeviceDirectories, parseSettingsDeepLink("shiina://settings/devicedirectories")?.page)
        assertEquals(SettingsPage.DeviceDirectories, parseSettingsDeepLink("shiina://settings/device-directories")?.page)
        assertEquals(SettingsPage.DeviceDirectories, parseSettingsDeepLink("shiina://settings/device_directories")?.page)
        assertEquals(SettingsPage.Language, parseSettingsDeepLink("shiina://settings/Language")?.page)
        assertEquals(SettingsPage.Language, parseSettingsDeepLink("shiina://settings/language%20%26%20appearance")?.page)
        assertEquals(SettingsPage.Backup, parseSettingsDeepLink("Backup")?.page)
        assertEquals(SettingsPage.Backup, parseSettingsDeepLink("shiina://settings/backup/?focus=x")?.page)
    }

    @Test
    fun deepLinkRejectsForeignAndEmptyUris() {
        assertEquals(null, parseSettingsDeepLink(null))
        assertEquals(null, parseSettingsDeepLink(""))
        assertEquals(null, parseSettingsDeepLink("shiina://settings/"))
        assertEquals(null, parseSettingsDeepLink("https://example.com/backup"))
        assertEquals(null, parseSettingsDeepLink("shiina://settings/nope"))
    }

    @Test
    fun searchDeepLinkResolvesEntryIdsAndFocusPairs() {
        val focus = parseSettingsSearchDeepLink("shiina://settings/phoneops?focus=shizuku")
        assertEquals("shizuku", focus?.id)
        assertEquals(
            SettingsSearchDestination.Page(SettingsPage.PhoneOps, SettingsFocusKey.SHIZUKU),
            focus?.destination,
        )
        assertEquals("app_pace", parseSettingsSearchDeepLink("shiina://settings/app_pace")?.id)
        assertEquals("app_pace", parseSettingsSearchDeepLink("shiina://settings/app-pace")?.id)
        assertEquals("helper", parseSettingsSearchDeepLink("shiina://settings/helper")?.id)
        assertEquals(null, parseSettingsSearchDeepLink("https://example.com/helper"))
    }

    @Test
    fun movedSplashAndScreenOffItemsRouteToPhoneControl() {
        // Checklist #70 (settings2 repoint): splash-skip + screen-off moved
        // off the pace-only Phone operations page to Phone control. Entry
        // ids/focus keys stay; only the host target changes.
        val byId = SettingsSearchIndex.entries.associateBy { it.id }
        assertEquals(
            "Route.PhoneControl",
            searchHostTarget(byId.getValue("splash_skip").destination),
        )
        assertEquals(
            "Route.PhoneControl",
            searchHostTarget(byId.getValue("lock_screen_tasks").destination),
        )
        assertEquals(
            "Route.PhoneControl",
            searchHostTarget(byId.getValue("lock_screen_credential").destination),
        )
        // Pace stays on Phone operations.
        assertEquals(
            "Route.PhoneOps",
            searchHostTarget(byId.getValue("operating_pace").destination),
        )
        val index = SETTINGS_DESTINATION_INDEX.associateBy { it.page }
        assertEquals("Route.PhoneOps", index.getValue(SettingsPage.PhoneOps).hostTarget)
        assertEquals("Route.AppPace", index.getValue(SettingsPage.AppPace).hostTarget)
        // The moved focus pair resolves to the same entry id as before.
        assertEquals(
            "splash_skip",
            parseSettingsSearchDeepLink("shiina://settings/phoneops?focus=splash_skip")?.id,
        )
    }

    // ------------------------------------------------------------ page-index filter

    @Test
    fun filterRanksTitleAbovePathAndRequiresEveryWord() {
        val backup = SettingsDestination(
            page = SettingsPage.Backup, label = "Backup & data", keywords = "",
            hostTarget = "Route.Feature:Backup & data", mounted = true, path = "Archive",
        )
        val advanced = SettingsDestination(
            page = SettingsPage.Advanced, label = "Advanced", keywords = "",
            hostTarget = "Route.Advanced", mounted = true, path = "Backup vault",
        )
        val index = listOf(advanced, backup)
        assertEquals(listOf(backup, advanced), filterDestinationIndex(index, "backup"))
        assertEquals(listOf(backup), filterDestinationIndex(index, "backup archive"))
        assertEquals(index, filterDestinationIndex(index, "  "))
    }

    @Test
    fun destinationPathsExcludeHomeAndNameAncestors() {
        val byPage = SETTINGS_DESTINATION_INDEX.associateBy { it.page }
        assertEquals("", byPage.getValue(SettingsPage.Home).path)
        assertEquals("", byPage.getValue(SettingsPage.Permissions).path)
        assertEquals("Messaging channels", byPage.getValue(SettingsPage.Telegram).path)
        assertEquals("Advanced › Developer options", byPage.getValue(SettingsPage.ProactiveDiag).path)
        assertEquals("Phone control", byPage.getValue(SettingsPage.SelfCheck).path)
    }

    @Test
    fun proactiveDiagLandsOnTheOneReadNotificationsPage() {
        // Checklist #85 + IMP-066: diagnostics are a section on the one
        // mounted Read notifications page; ProactiveDiag carries the
        // #focus:diagnostics suffix so the host scrolls to that section,
        // while plain Proactive uses the bare route.
        val byPage = SETTINGS_DESTINATION_INDEX.associateBy { it.page }
        assertEquals(
            "Route.Feature:Read notifications",
            byPage.getValue(SettingsPage.Proactive).hostTarget,
        )
        assertEquals(
            "Route.Feature:Read notifications#focus:diagnostics",
            byPage.getValue(SettingsPage.ProactiveDiag).hostTarget,
        )
        assertEquals("Notification diagnostics", byPage.getValue(SettingsPage.ProactiveDiag).label)
        assertEquals("Read notifications", byPage.getValue(SettingsPage.Proactive).label)
    }
}
