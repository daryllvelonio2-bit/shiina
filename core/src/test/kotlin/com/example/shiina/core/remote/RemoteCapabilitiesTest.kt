package com.example.shiina.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M9: the capability rows must never claim a capability this build does not
 * serve. With no phone tools wired in, every device/call/miniapp row is
 * unserved; the desk row is served only when a front-desk bridge exists.
 */
class RemoteCapabilitiesTest {

    private fun rows(desk: Boolean) = RemoteCapabilities.rows(
        phone = null,
        desk = desk,
        files = true,
        records = true,
        companion = true,
        history = true,
    )

    @Test
    fun deskRowIsHonestAboutTheBridge() {
        val without = rows(desk = false).single { it.key == "desk" }
        assertFalse(without.served)
        assertTrue(without.detail.contains("Not wired into this build"))
        val withDesk = rows(desk = true).single { it.key == "desk" }
        assertTrue(withDesk.served)
        assertTrue(withDesk.detail.contains("shiina_send"))
    }

    @Test
    fun unservedDeviceRowsStayUnservedWithoutTools() {
        val served = RemoteCapabilities.served(rows(desk = false))
        assertFalse("device_control" in served)
        assertFalse("calls" in served)
        assertFalse("miniapps" in served)
        assertFalse("miniapp_import" in served)
        // The always-served task surface is excluded from the home list by design.
        assertFalse("tasks" in served)
        assertEquals(listOf("files", "export", "console", "history"), served)
    }
}
