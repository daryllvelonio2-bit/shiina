package com.example.shiina.core.run

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P108 core: the origin -> capabilities table (Shiina OriginCapabilities), one place only. */
class OriginCapabilitiesTest {
    @Test fun uiGetsEverythingIncludingSelf() {
        val caps = OriginCapabilities.of(RunProvenance(RunOrigin.Ui))
        assertTrue(caps.childAgents && caps.selfPort && caps.deviceImports)
        assertTrue(caps.schedule && caps.scheduleAdmin && caps.notices && caps.channelOwner && caps.media)
    }

    @Test fun privateChannelIsOwnerTaskWithoutSelf() {
        val caps = OriginCapabilities.of(RunProvenance(RunOrigin.Channel))
        assertTrue(caps.childAgents && caps.deviceImports && caps.schedule && caps.media)
        assertFalse(caps.selfPort)
    }

    @Test fun groupChannelOnlySchedules() {
        val caps = OriginCapabilities.of(RunProvenance(RunOrigin.Channel, groupChat = true))
        assertTrue(caps.schedule && caps.scheduleAdmin)
        assertFalse(caps.childAgents || caps.deviceImports || caps.notices || caps.channelOwner || caps.media)
    }

    @Test fun triggerCannotScheduleItself() {
        val caps = OriginCapabilities.of(RunProvenance(RunOrigin.Trigger))
        assertTrue(caps.childAgents && caps.deviceImports && caps.notices && caps.media)
        assertFalse(caps.schedule || caps.scheduleAdmin || caps.selfPort)
    }

    @Test fun mcpOnlyChildAgents() {
        val caps = OriginCapabilities.of(RunProvenance(RunOrigin.Mcp))
        assertEquals(OriginCapabilities(childAgents = true), caps)
    }

    @Test fun plainChildGetsNothingOwnerChildInherits() {
        assertEquals(OriginCapabilities(), OriginCapabilities.of(RunProvenance(RunOrigin.Child)))
        val inherited = OriginCapabilities.of(RunProvenance(RunOrigin.Child, ownerParent = true))
        assertTrue(inherited.childAgents && inherited.deviceImports && inherited.media)
        assertFalse(inherited.selfPort)
        assertTrue(inherited.schedule)
    }
}
