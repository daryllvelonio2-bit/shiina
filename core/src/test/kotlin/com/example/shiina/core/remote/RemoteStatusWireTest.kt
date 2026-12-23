package com.example.shiina.core.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M7 contract: [RemoteStatus.ofWire] treats any unknown/null wire status
 * as still in progress (RUNNING) so a newer phone build adding a status
 * name cannot break an older companion client. Pinned here so core
 * status additions stay additive.
 */
class RemoteStatusWireTest {

    @Test
    fun knownStatusesPassThroughUnchanged() {
        for (known in RemoteStatus.KNOWN) {
            assertEquals(known, RemoteStatus.ofWire(known))
        }
    }

    @Test
    fun unknownAndMissingStatusesCountAsRunning() {
        assertEquals(RemoteStatus.RUNNING, RemoteStatus.ofWire(null))
        assertEquals(RemoteStatus.RUNNING, RemoteStatus.ofWire(""))
        assertEquals(RemoteStatus.RUNNING, RemoteStatus.ofWire("some_future_status"))
        assertEquals(RemoteStatus.RUNNING, RemoteStatus.ofWire("DONE")) // case-sensitive wire names
    }

    @Test
    fun terminalStatusesAreExactlyTheKnownFinishedOnes() {
        assertTrue(RemoteStatus.finished(RemoteStatus.DONE))
        assertTrue(RemoteStatus.finished(RemoteStatus.FAILED))
        assertTrue(RemoteStatus.finished(RemoteStatus.CANCELLED))
        for (live in listOf(
            RemoteStatus.STARTING, RemoteStatus.RUNNING, RemoteStatus.QUEUED,
            RemoteStatus.PAUSED, RemoteStatus.WAITING_FOR_ANSWER, RemoteStatus.WAITING_ON_PHONE,
        )) {
            assertFalse(live, RemoteStatus.finished(live))
        }
    }

    @Test
    fun ofWireNeverTurnsUnknownIntoFinished() {
        assertFalse(RemoteStatus.finished(RemoteStatus.ofWire("brand_new_terminal_name")))
        assertFalse(RemoteStatus.finished(RemoteStatus.ofWire(null)))
    }
}
