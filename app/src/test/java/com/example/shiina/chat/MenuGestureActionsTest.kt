package com.example.shiina.chat

import com.example.shiina.ui.components.MenuGestureActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for the IMP-010 shared menu-anchor guardrails. */
class MenuGestureActionsTest {

    @Test
    fun startsClosed() {
        val actions = MenuGestureActions()
        assertNull(actions.openId)
        assertFalse(actions.isOpen("a"))
    }

    @Test
    fun openAnchorsExactlyOneMenu() {
        val actions = MenuGestureActions()
        actions.open("a")
        assertEquals("a", actions.openId)
        assertTrue(actions.isOpen("a"))
        // Opening a second row replaces the first: one menu at a time.
        actions.open("b")
        assertEquals("b", actions.openId)
        assertFalse(actions.isOpen("a"))
        assertTrue(actions.isOpen("b"))
    }

    @Test
    fun dismissClearsAnchor() {
        val actions = MenuGestureActions()
        actions.open("a")
        actions.dismiss()
        assertNull(actions.openId)
        assertFalse(actions.isOpen("a"))
    }

    @Test
    fun dismissIfOnlyClearsMatchingAnchor() {
        val actions = MenuGestureActions()
        actions.open("a")
        actions.dismissIf("b")
        assertEquals("a", actions.openId)
        actions.dismissIf("a")
        assertNull(actions.openId)
    }
}
