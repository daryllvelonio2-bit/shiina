package com.example.shiina.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppLockTest {

    @Test
    fun protectedAreasRespectSelections() {
        val all = Area.DEFAULTS
        assertTrue(Area.isProtected("Memory", all))
        assertTrue(Area.isProtected("Providers", all))
        assertTrue(Area.isProtected("PhoneOps", all))
        assertTrue(Area.isProtected("Backup & data", all))
        assertTrue(Area.isProtected("ModelsParity", all))
        assertFalse(Area.isProtected("Chat", all))
    }

    @Test
    fun deselectedAreaIsNotProtected() {
        val areas = Area.DEFAULTS - Area.MEMORY
        assertFalse(Area.isProtected("Memory", areas))
        assertTrue(Area.isProtected("Providers", areas))
    }
}
