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

    @Test
    fun folderAndVendorRoutesShareTheirAreas() {
        val all = Area.DEFAULTS
        // Memory folder browser shows the same notes as Memory.
        assertTrue(Area.isProtected("MemoryFolder", all))
        // Vendor pages can reveal/edit provider keys.
        assertTrue(Area.isProtected("VendorDetail", all))
        assertTrue(Area.isProtected("VendorForm", all))
        // Phone control shares the phone_ops area with PhoneOps.
        assertTrue(Area.isProtected("PhoneControl", all))
        assertTrue(Area.isProtected("AppPace", all))
    }

    @Test
    fun deselectedAreaCoversItsFolderAndVendorRoutes() {
        val noMemory = Area.DEFAULTS - Area.MEMORY
        assertFalse(Area.isProtected("MemoryFolder", noMemory))
        assertTrue(Area.isProtected("VendorForm", noMemory))

        val noProviders = Area.DEFAULTS - Area.PROVIDERS
        assertFalse(Area.isProtected("VendorDetail", noProviders))
        assertFalse(Area.isProtected("VendorForm", noProviders))

        val noPhone = Area.DEFAULTS - Area.PHONE_OPS
        assertFalse(Area.isProtected("PhoneControl", noPhone))
        assertFalse(Area.isProtected("AppAccess", noPhone))
    }

    @Test
    fun promptStateDecidesUnlockedUnavailablePromptAndRetry() {
        // Lock not applying (off / area deselected / already unlocked).
        org.junit.Assert.assertEquals(Area.PromptState.UNLOCKED, Area.promptState(applies = false, intentAvailable = true, attempts = 0))
        org.junit.Assert.assertEquals(Area.PromptState.UNLOCKED, Area.promptState(applies = false, intentAvailable = false, attempts = 3))
        // Applies but no secure lock screen: honest unavailable fallback.
        org.junit.Assert.assertEquals(Area.PromptState.UNAVAILABLE, Area.promptState(applies = true, intentAvailable = false, attempts = 0))
        org.junit.Assert.assertEquals(Area.PromptState.UNAVAILABLE, Area.promptState(applies = true, intentAvailable = false, attempts = 2))
        // First mount prompts immediately.
        org.junit.Assert.assertEquals(Area.PromptState.PROMPT, Area.promptState(applies = true, intentAvailable = true, attempts = 0))
        // A cancel (attempt counted, still locked) stays locked with retry.
        org.junit.Assert.assertEquals(Area.PromptState.RETRY, Area.promptState(applies = true, intentAvailable = true, attempts = 1))
        org.junit.Assert.assertEquals(Area.PromptState.RETRY, Area.promptState(applies = true, intentAvailable = true, attempts = 5))
    }
}
