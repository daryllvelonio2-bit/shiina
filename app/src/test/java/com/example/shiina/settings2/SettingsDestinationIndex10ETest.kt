package com.example.shiina.settings2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the wave-10E P227 index ([SettingsPage] + [SettingsDestination]):
 * 29 pages in Shiina enum order, parent/depth table, mounted-vs-blocker honesty,
 * and [filterDestinationIndex] matching. Shell/home roots are Compose (harness-only).
 */
class SettingsDestinationIndex10ETest {

    private fun pages(results: List<SettingsDestination>) = results.map { it.page }

    @Test
    fun indexCoversAll29PagesInShiinaOrderExactlyOnce() {
        assertEquals(29, SETTINGS_DESTINATION_INDEX.size)
        assertEquals(
            listOf(
                "Home", "Advanced", "AppAccess", "PhoneOps", "MessagingChannels",
                "Wechat", "Telegram", "Discord", "Slack", "AppPace", "Capsule",
                "CapsuleEntries", "Language", "Recommendations", "Sandbox",
                "Plugins", "EnvVars", "SelfCheck", "ComputerAccess", "McpServers",
                "Root", "Developer", "DeviceDirectories", "RunStats", "Proactive",
                "ProactiveDiag", "Backup", "WebSearch", "Permissions",
            ),
            SETTINGS_DESTINATION_INDEX.map { it.page.name },
        )
        assertEquals(29, SETTINGS_DESTINATION_INDEX.map { it.page }.toSet().size)
    }

    @Test
    fun mountedRowsNameARealHostTargetUnmountedRowsNameABlocker() {
        for (entry in SETTINGS_DESTINATION_INDEX) {
            if (entry.mounted) {
                assertTrue("${entry.page} target", entry.hostTarget.isNotBlank())
                assertEquals("${entry.page} blocker", "", entry.blocker)
            } else {
                assertEquals("${entry.page} target", "", entry.hostTarget)
                assertTrue("${entry.page} blocker", entry.blocker.isNotBlank())
            }
        }
        val byPage = SETTINGS_DESTINATION_INDEX.associateBy { it.page }
        assertEquals("Route.Settings", byPage.getValue(SettingsPage.Home).hostTarget)
        assertEquals(
            "Route.Feature:Connect a computer",
            byPage.getValue(SettingsPage.ComputerAccess).hostTarget,
        )
        assertTrue(byPage.getValue(SettingsPage.Wechat).mounted)
        assertEquals(
            "Route.Feature:Messaging channels#wechat",
            byPage.getValue(SettingsPage.Wechat).hostTarget,
        )
        assertEquals("Route.Sandbox", byPage.getValue(SettingsPage.Sandbox).hostTarget)
        assertTrue(byPage.getValue(SettingsPage.SelfCheck).mounted)
        assertEquals("Route.SelfCheck", byPage.getValue(SettingsPage.SelfCheck).hostTarget)
    }

    @Test
    fun parentAndDepthFollowShiinaSettingsNavigation() {
        assertEquals(SettingsPage.Home, SettingsPage.Home.parent())
        assertEquals(SettingsPage.Home, SettingsPage.Permissions.parent())
        assertEquals(SettingsPage.MessagingChannels, SettingsPage.Telegram.parent())
        assertEquals(SettingsPage.Capsule, SettingsPage.CapsuleEntries.parent())
        assertEquals(SettingsPage.Advanced, SettingsPage.Developer.parent())
        assertEquals(SettingsPage.Plugins, SettingsPage.EnvVars.parent())
        assertEquals(SettingsPage.PhoneOps, SettingsPage.SelfCheck.parent())
        assertEquals(SettingsPage.Developer, SettingsPage.RunStats.parent())
        assertEquals(0, SettingsPage.Home.depth())
        assertEquals(1, SettingsPage.Permissions.depth())
        assertEquals(2, SettingsPage.Telegram.depth())
        assertEquals(3, SettingsPage.ProactiveDiag.depth())
    }

    @Test
    fun blankQueryReturnsWholeIndexAndTrims() {
        assertEquals(SETTINGS_DESTINATION_INDEX, filterDestinationIndex(SETTINGS_DESTINATION_INDEX, ""))
        assertEquals(SETTINGS_DESTINATION_INDEX, filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "   "))
        assertEquals(
            pages(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "backup")),
            pages(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "  BACKUP  ")),
        )
    }

    @Test
    fun filterMatchesNameLabelKeywordsAndTarget() {
        assertTrue(pages(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "backup")).contains(SettingsPage.Backup))
        assertTrue(
            pages(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "language & appearance"))
                .contains(SettingsPage.Language),
        )
        assertTrue(pages(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "sealed")).contains(SettingsPage.EnvVars))
        assertTrue(
            pages(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "feature:mcp"))
                .contains(SettingsPage.McpServers),
        )
        assertTrue(filterDestinationIndex(SETTINGS_DESTINATION_INDEX, "zzqqxx-nope").isEmpty())
        assertTrue(filterDestinationIndex(emptyList(), "anything").isEmpty())
    }

    @Test
    fun labelsAreShiinaTitlesNotEnumNames() {
        val byPage = SETTINGS_DESTINATION_INDEX.associateBy { it.page }
        assertEquals("Phone control", byPage.getValue(SettingsPage.PhoneOps).label)
        assertEquals("Language & appearance", byPage.getValue(SettingsPage.Language).label)
        assertEquals("Backup & data", byPage.getValue(SettingsPage.Backup).label)
        assertEquals("Connect a computer", byPage.getValue(SettingsPage.ComputerAccess).label)
    }

    @Test
    fun unindexedPlaceholdersAreExactlyTheOnesWithoutAPage() {
        assertTrue(UNINDEXED_PLACEHOLDER_TITLES.contains("Persona"))
        assertTrue(UNINDEXED_PLACEHOLDER_TITLES.contains("Memory"))
        assertFalse(UNINDEXED_PLACEHOLDER_TITLES.contains("Web search"))
        assertFalse(UNINDEXED_PLACEHOLDER_TITLES.contains("MCP servers"))
        assertEquals(UNINDEXED_PLACEHOLDER_TITLES.sorted(), UNINDEXED_PLACEHOLDER_TITLES)
    }
}
