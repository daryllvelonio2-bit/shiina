package com.example.shiina.core.run

import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P26: phone seats queue FIFO, honour a shrinking count, and never swallow a seat on cancel. */
class PhoneSeatsTest {
    @Test fun firstTakesSecondWaitsThenReleaseGrants() = runTest {
        val seats = PhoneSeats { 1 }
        seats.take("a") { }
        var waitedFor: List<String>? = null
        val second = async { seats.take("b") { waitedFor = it } }
        // let b enqueue and report holders
        testScheduler.runCurrent()
        assertEquals(listOf("a"), waitedFor)
        assertEquals(listOf("b"), seats.waiting())
        seats.release("a")
        second.await()
        assertTrue(seats.holds("b"))
        assertFalse(seats.holds("a"))
    }

    @Test fun cancelledWaiterHandsSeatOn() = runTest {
        val seats = PhoneSeats { 1 }
        seats.take("a") { }
        val b = async { seats.take("b") { } }
        val c = async { seats.take("c") { } }
        testScheduler.runCurrent()
        b.cancelAndJoin()
        assertEquals(listOf("c"), seats.waiting())
        seats.release("a")
        c.await()
        assertTrue(seats.holds("c"))
    }

    @Test fun shrinkingCountDoesNotEvictHolders() = runTest {
        var limit = 2
        val seats = PhoneSeats { limit }
        seats.take("a") { }
        seats.take("b") { }
        limit = 1
        // already-held seats stay; a third caller must wait until below the new limit
        val c = async { seats.take("c") { } }
        testScheduler.runCurrent()
        assertEquals(listOf("c"), seats.waiting())
        seats.release("a")
        testScheduler.runCurrent()
        // b still holds the only seat under the new limit
        assertEquals(listOf("c"), seats.waiting())
        seats.release("b")
        c.await()
        assertTrue(seats.holds("c"))
    }

    @Test fun parallelCapabilityClamps() {
        assertEquals(1, ParallelCapability.detect(sdk = 33, lowRam = false, userMax = 3).max)
        assertEquals(1, ParallelCapability.detect(sdk = 35, lowRam = true, userMax = 3).max)
        assertEquals(3, ParallelCapability.detect(sdk = 35, lowRam = false, userMax = 99).max)
        assertEquals(1, ParallelCapability.detect(sdk = 35, lowRam = false, userMax = 0).max)
        assertEquals(null, ParallelCapability.detect(sdk = 35, lowRam = false, userMax = 2).reason)
        assertEquals(4, TaskCapacity.max(lowRam = false))
        assertEquals(2, TaskCapacity.max(lowRam = true))
    }

    @Test fun seatCopyAndJump() {
        assertTrue(seatWaitCopy(null).contains("Another task"))
        assertTrue(seatWaitCopy("Chat 1").contains("Chat 1"))
        val held = com.example.shiina.core.agent.TaskState.Held(
            com.example.shiina.core.agent.GateReason.waitingSeat("busy", "other-thread"))
        assertEquals("other-thread", jumpTarget(held, "own-thread"))
        assertEquals("own-thread", jumpTarget(com.example.shiina.core.agent.TaskState.Idle, "own-thread"))
    }
}
