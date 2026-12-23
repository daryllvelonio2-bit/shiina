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
        assertTrue(TerminalTabs.tabLabel("a-conversation-id-that-is-long").length <= 16)
    }
}
