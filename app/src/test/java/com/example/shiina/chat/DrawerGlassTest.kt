package com.example.shiina.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the pure P77 drawer bottom-bar decisions. */
class DrawerGlassTest {

    @Test
    fun redDotForSetupIncompleteOnly() {
        assertTrue(drawerSettingsNeedsDot(setupIncomplete = true, pendingUpdate = false))
    }

    @Test
    fun redDotForPendingUpdateOnly() {
        assertTrue(drawerSettingsNeedsDot(setupIncomplete = false, pendingUpdate = true))
    }

    @Test
    fun redDotForBothAndNeither() {
        assertTrue(drawerSettingsNeedsDot(setupIncomplete = true, pendingUpdate = true))
        assertFalse(drawerSettingsNeedsDot(setupIncomplete = false, pendingUpdate = false))
    }

    @Test
    fun settingsButtonHiddenWhileSearching() {
        assertTrue(drawerShowsSettingsButton(searching = false))
        assertFalse(drawerShowsSettingsButton(searching = true))
    }
}
