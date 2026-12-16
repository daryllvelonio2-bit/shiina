package com.example.shiina.core.frontdesk

import com.example.shiina.core.run.RunOrigin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The attribution line above a turn names the initiator the run record wrote, and nothing else. */
class DeskAttributionTest {
    @Test
    fun theRecordedOriginsNameTheirInitiator() {
        assertEquals(DeskInitiator.Computer, DeskAttribution.initiator(RunOrigin.Mcp.name.lowercase()))
        assertEquals(DeskInitiator.Channel, DeskAttribution.initiator(RunOrigin.Channel.name.lowercase()))
        assertEquals(DeskInitiator.Schedule, DeskAttribution.initiator(RunOrigin.Trigger.name.lowercase()))
    }

    /** Turns started on the phone and child runs write nothing, so no line is drawn. */
    @Test
    fun thePhoneAndChildOriginsNameNobody() {
        assertNull(DeskAttribution.initiator(null))
        assertNull(DeskAttribution.initiator(""))
        assertNull(DeskAttribution.initiator("   "))
        assertNull(DeskAttribution.initiator(RunOrigin.Ui.name.lowercase()))
        assertNull(DeskAttribution.initiator(RunOrigin.Child.name.lowercase()))
    }

    /** An origin added later is unknown here: no line, never a guessed one. */
    @Test
    fun anUnknownOriginIsNotGuessed() {
        assertNull(DeskAttribution.initiator("miniapp"))
        assertNull(DeskAttribution.initiator("browser"))
        assertNull(DeskAttribution.initiator("capsule"))
    }

    /** The name is read leniently (case and surrounding spaces), as records are hand-inspectable text. */
    @Test
    fun theNameIsReadLeniently() {
        assertEquals(DeskInitiator.Computer, DeskAttribution.initiator(" MCP "))
        assertEquals(DeskInitiator.Channel, DeskAttribution.initiator("Channel"))
    }

    /** What is written and what is read stay the same spelling. */
    @Test
    fun theRecordedNameIsWhatTheReaderKnows() {
        assertEquals(DeskInitiator.Computer, DeskAttribution.initiator(DeskAttribution.recordedName(RunOrigin.Mcp)))
        assertEquals(DeskInitiator.Channel, DeskAttribution.initiator(DeskAttribution.recordedName(RunOrigin.Channel)))
        assertEquals(DeskInitiator.Schedule, DeskAttribution.initiator(DeskAttribution.recordedName(RunOrigin.Trigger)))
        assertNull(DeskAttribution.initiator(DeskAttribution.recordedName(RunOrigin.Ui)))
        assertNull(DeskAttribution.initiator(DeskAttribution.recordedName(RunOrigin.Child)))
    }
}
