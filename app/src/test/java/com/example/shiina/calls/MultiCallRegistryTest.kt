package com.example.shiina.calls

import android.telecom.Call
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-141 pure tests: epoch-vs-duration (`connectTimeMillis` is an epoch
 * instant, never a duration) and the per-call [LiveCallRegistry] —
 * a second call must not overwrite the first's number/duration, and
 * removing call 1 promotes call 2 with ITS OWN snapshot (number,
 * connect duration, audio route/mute) intact.
 */
class MultiCallRegistryTest {

    private fun live(
        id: String,
        number: String,
        connectDurationMillis: Long?,
        audioRoute: Int = -1,
        audioMuted: Boolean = false,
    ) = CallStateHolder.LiveCall(
        telecomId = id,
        phoneCallId = "phone-$id",
        number = number,
        direction = "incoming",
        state = Call.STATE_ACTIVE,
        startedAtMillis = 1_700_000_000_000L + id.length,
        connectedAtMillis = 1_700_000_010_000L,
        connectDurationMillis = connectDurationMillis,
        audioRoute = audioRoute,
        audioMuted = audioMuted,
        supportedAudioRoutes = 7,
    )

    // ---- epoch-vs-duration ----

    @Test fun elapsedSinceConnectIsNowMinusConnectNotEpoch() {
        val connect = 1_700_000_000_000L
        // 90 s after connect: the epoch value itself must never surface.
        assertEquals(90_000L, elapsedSinceConnectMillis(connect, connect + 90_000L))
        assertEquals(0L, elapsedSinceConnectMillis(connect, connect))
        // Clock skew clamps at 0, never negative.
        assertEquals(0L, elapsedSinceConnectMillis(connect + 5_000L, connect))
    }

    @Test fun elapsedSinceConnectNullOrZeroIsNull() {
        assertNull(elapsedSinceConnectMillis(null, 1_700_000_000_000L))
        assertNull(elapsedSinceConnectMillis(0L, 1_700_000_000_000L))
        assertNull(elapsedSinceConnectMillis(-1L, 1_700_000_000_000L))
    }

    // ---- per-call registry / promotion ----

    @Test fun secondCallDoesNotOverwriteFirstNumberOrDuration() {
        val registry = LiveCallRegistry()
        val call1 = live("1000", "+15550001111", 60_000L, audioRoute = 2, audioMuted = true)
        val call2 = live("2000", "+15550002222", 5_000L, audioRoute = 1)
        registry.put(call1.telecomId, call1)
        registry.put(call2.telecomId, call2)

        // Primary stays call 1; call 2 keeps its OWN entry.
        assertEquals("1000", registry.primary()?.telecomId)
        assertEquals("+15550001111", registry.get("1000")?.number)
        assertEquals(60_000L, registry.get("1000")?.connectDurationMillis)
        assertEquals(true, registry.get("1000")?.audioMuted)
        assertEquals("+15550002222", registry.get("2000")?.number)
        assertEquals(5_000L, registry.get("2000")?.connectDurationMillis)
        assertEquals(2, registry.get("2000")?.audioRoute)
        assertEquals(2, registry.size())
    }

    @Test fun removingPrimaryPromotesNextWithItsOwnSnapshot() {
        val registry = LiveCallRegistry()
        val call1 = live("1000", "+15550001111", 60_000L)
        val call2 = live("2000", "+15550002222", 5_000L, audioRoute = 4, audioMuted = true)
        registry.put(call1.telecomId, call1)
        registry.put(call2.telecomId, call2)

        registry.remove(call1.telecomId)

        val promoted = registry.primary()
        assertEquals("2000", promoted?.telecomId)
        assertEquals("+15550002222", promoted?.number)
        assertEquals(5_000L, promoted?.connectDurationMillis)
        // Mute/route state of the survivor survives promotion (controls
        // keep working on the promoted call).
        assertEquals(4, promoted?.audioRoute)
        assertEquals(true, promoted?.audioMuted)
        assertEquals(1, registry.size())
        assertNull(registry.get("1000"))
    }

    @Test fun removingNonPrimaryLeavesPrimaryUntouched() {
        val registry = LiveCallRegistry()
        val call1 = live("1000", "+15550001111", 60_000L)
        val call2 = live("2000", "+15550002222", 5_000L)
        registry.put(call1.telecomId, call1)
        registry.put(call2.telecomId, call2)

        registry.remove(call2.telecomId)

        assertEquals("1000", registry.primary()?.telecomId)
        assertEquals(60_000L, registry.primary()?.connectDurationMillis)
        assertEquals(1, registry.size())
    }

    @Test fun updatingOneEntryDoesNotTouchTheOther() {
        val registry = LiveCallRegistry()
        registry.put("1000", live("1000", "+15550001111", 60_000L))
        registry.put("2000", live("2000", "+15550002222", 5_000L))

        registry.update("2000") { it.copy(audioMuted = true, audioRoute = 2) }

        assertEquals(false, registry.get("1000")?.audioMuted)
        assertEquals(true, registry.get("2000")?.audioMuted)
        assertTrue(registry.entries().map { it.telecomId } == listOf("1000", "2000"))
    }

    @Test fun clearEmptiesRegistry() {
        val registry = LiveCallRegistry()
        registry.put("1000", live("1000", "+15550001111", 60_000L))
        registry.clear()
        assertEquals(0, registry.size())
        assertNull(registry.primary())
    }
}
