package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-173 pure model: tab cap, world/apk parsing, argv safety, tab labels.
 */
class TerminalTabsTest {

    @Test
    fun tabCapIsThree() {
        assertEquals(3, TerminalTabs.MAX_TABS)
        assertTrue(TerminalTabs.canAdd(0))
        assertTrue(TerminalTabs.canAdd(2))
        assertFalse(TerminalTabs.canAdd(3))
        assertFalse(TerminalTabs.canAdd(4))
    }

    @Test
    fun worldParsingSplitsWhitespaceAndKeepsConstraints() {
        assertEquals(
            listOf("curl", "git>=2.40", "jq"),
            TerminalTabs.parseWorld("curl git>=2.40\njq  \n"),
        )
        assertEquals(emptyList<String>(), TerminalTabs.parseWorld("  \n "))
    }

    @Test
    fun installedParsingTakesFirstTokensAndDedupes() {
        val output = "curl-8.5.0\njq 1.7\n\n curl-8.5.0 \ngit\n"
        assertEquals(listOf("curl-8.5.0", "jq", "git"), TerminalTabs.parseInstalled(output))
        assertEquals(emptyList<String>(), TerminalTabs.parseInstalled(""))
    }

    @Test
    fun packageNamesAreValidatedBeforeArgvUse() {
        assertTrue(TerminalTabs.isSafePackageName("curl"))
        assertTrue(TerminalTabs.isSafePackageName("libstdc++"))
        assertFalse(TerminalTabs.isSafePackageName("curl; rm -rf /"))
        assertFalse(TerminalTabs.isSafePackageName("a b"))
        assertFalse(TerminalTabs.isSafePackageName("-evil"))
        assertFalse(TerminalTabs.isSafePackageName(""))
    }

    @Test
    fun apkArgvIsDirectNotShellSpliced() {
        assertEquals(
            listOf("/bin/sh", "-c", "exec apk \"$@\"", "sh", "add", "curl"),
            TerminalTabs.shellArgv(TerminalTabs.apkArgsForAdd("curl")),
        )
        assertEquals(listOf("info"), TerminalTabs.apkArgsForInfo())
        assertEquals(listOf("upgrade"), TerminalTabs.apkArgsForUpgrade())
    }

    @Test
    fun tabLabelsShortenLongWorkspaces() {
        assertEquals("Project alpha", TerminalTabs.tabLabel("p:alpha"))
        assertEquals("short", TerminalTabs.tabLabel("short"))
        assertEquals("Chat", TerminalTabs.tabLabel("a-conversation-id-that-is-long"))
        assertEquals("Chat", TerminalTabs.tabLabel("0df28bef-c8ee-4a1b-9c2d-0123456789ab"))
    }

    @Test
    fun apkDelAndSearchArgvAndValidation() {
        assertEquals(listOf("del", "curl"), TerminalTabs.apkArgsForDel("curl"))
        assertEquals(listOf("search", "cur*"), TerminalTabs.apkArgsForSearch("cur*"))
        assertTrue(TerminalTabs.isSafeSearchQuery("cur*"))
        assertTrue(TerminalTabs.isSafeSearchQuery("python3"))
        assertFalse(TerminalTabs.isSafeSearchQuery("curl; rm -rf /"))
        assertFalse(TerminalTabs.isSafeSearchQuery("a b"))
        assertFalse(TerminalTabs.isSafeSearchQuery(""))
    }

    @Test
    fun searchResultsParseLikeInstalledNames() {
        assertEquals(
            listOf("curl-8.5.0-r0", "curl-dev-8.5.0-r0"),
            TerminalTabs.parseSearchResults("curl-8.5.0-r0\ncurl-dev-8.5.0-r0\n"),
        )
    }

    @Test
    fun tabSpecsRoundTripAndRejectMalformed() {
        assertEquals(
            TerminalTab(2, "p:alpha"),
            TerminalTabs.decodeTabSpec(TerminalTabs.encodeTabSpec(TerminalTab(2, "p:alpha"))),
        )
        assertEquals(null, TerminalTabs.decodeTabSpec("x|alpha"))
        assertEquals(null, TerminalTabs.decodeTabSpec("2|"))
        assertEquals(null, TerminalTabs.decodeTabSpec("no-separator"))
    }

    @Test
    fun closeTabKeepsOneTabAndSlidesActive() {
        val a = TerminalTab(1, "c-a")
        val b = TerminalTab(2, "c-b")
        val cTab = TerminalTab(3, "c-c")
        // Closing the only tab is a no-op (restore always keeps ≥1 tab).
        assertEquals(listOf(a) to 1, TerminalTabs.closeTab(listOf(a), 1, 1))
        // Closing the active middle tab activates the tab that slid in.
        assertEquals(listOf(a, cTab) to 3, TerminalTabs.closeTab(listOf(a, b, cTab), 2, 2))
        // Closing the active last tab falls back to the previous one.
        assertEquals(listOf(a, b) to 2, TerminalTabs.closeTab(listOf(a, b, cTab), 3, 3))
        // Closing a background tab keeps the active id.
        assertEquals(listOf(b, cTab) to 3, TerminalTabs.closeTab(listOf(a, b, cTab), 1, 3))
        // Unknown id is a no-op.
        assertEquals(listOf(a, b) to 1, TerminalTabs.closeTab(listOf(a, b), 99, 1))
    }

    @Test
    fun openTabSwitchesExistingAndRefusesAtCap() {
        val a = TerminalTab(1, "c-a")
        val b = TerminalTab(2, "c-b")
        val cTab = TerminalTab(3, "c-c")
        // Already-open workspace: switch, never duplicate.
        assertEquals(
            Triple(listOf(a, b), 1, true),
            TerminalTabs.openTab(listOf(a, b), "c-a", 9, 2),
        )
        // Under the cap: append with the supplied id and activate.
        assertEquals(
            Triple(listOf(a, b, TerminalTab(9, "p:proj")), 9, true),
            TerminalTabs.openTab(listOf(a, b), "p:proj", 9, 1),
        )
        // At the cap: unchanged, not opened.
        assertEquals(
            Triple(listOf(a, b, cTab), 2, false),
            TerminalTabs.openTab(listOf(a, b, cTab), "c-d", 9, 2),
        )
    }

    @Test
    fun finishedEntryWorkspaceLeavesSwitcherSeed() {
        val tabs = listOf(TerminalTab(1, "c-a"), TerminalTab(2, "c-b"))
        assertEquals("c-a", TerminalTabs.finishWorkspaceTabs("c-a", tabs))
        // Entry tab closed: no seed, so the switcher cannot resurrect it.
        assertEquals(null, TerminalTabs.finishWorkspaceTabs("c-a", listOf(TerminalTab(2, "c-b"))))
        assertEquals(null, TerminalTabs.finishWorkspaceTabs("c-a", emptyList()))
    }
}
