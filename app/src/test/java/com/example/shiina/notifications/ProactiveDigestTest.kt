package com.example.shiina.notifications

import com.example.shiina.core.proactive.NoticeRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class ProactiveDigestTest {

    private val zone: ZoneId = ZoneOffset.UTC

    private fun at(iso: String): Long = Instant.parse(iso).toEpochMilli()

    private fun rec(pkg: String, title: String, text: String, postedAt: Long) =
        NoticeRecord(key = "$pkg/$postedAt", packageName = pkg, postedAtMs = postedAt, title = title, text = text)

    @Test
    fun composeGroupsBySourceAndCapsLatest() {
        val records = (1..10).map { rec("com.chat", "T$it", "hello $it", at("2026-12-23T07:00:00Z") + it) } +
            listOf(rec("com.mail", "Inbox", "3 unread", at("2026-12-23T07:30:00Z")))
        val text = ProactiveDigest.compose(ProactiveDigest.Slot.MORNING, records)!! 
        assertTrue(text.contains("Morning digest"))
        assertTrue(text.contains("11 notifications"))
        assertTrue(text.contains("com.chat"))
        assertTrue(text.contains("com.mail"))
    }

    @Test
    fun composeEmptyIsNull() {
        assertNull(ProactiveDigest.compose(ProactiveDigest.Slot.EVENING, emptyList()))
    }

    @Test
    fun dueSlotRespectsTimesAndDeliveredDays() {
        val morningDue = ProactiveDigest.dueSlot(at("2026-12-23T08:30:00Z"), "08:00", "20:00", Long.MIN_VALUE, Long.MIN_VALUE, zone)
        assertEquals(ProactiveDigest.Slot.MORNING, morningDue)
        val eveningDue = ProactiveDigest.dueSlot(at("2026-12-23T20:30:00Z"), "08:00", "20:00", Long.MIN_VALUE, Long.MIN_VALUE, zone)
        assertEquals(ProactiveDigest.Slot.EVENING, eveningDue)
        val deliveredDay = Instant.parse("2026-12-23T08:30:00Z").atZone(zone).toLocalDate().toEpochDay()
        assertNull(ProactiveDigest.dueSlot(at("2026-12-23T08:30:00Z"), "08:00", "20:00", deliveredDay, Long.MIN_VALUE, zone))
    }

    @Test
    fun nextSlotIsStrictlyAfterNow() {
        val next = ProactiveDigest.nextSlotMs(at("2026-12-23T08:30:00Z"), "08:00", "20:00", zone)
        assertEquals(at("2026-12-23T20:00:00Z"), next)
    }

    @Test
    fun emptyCardIsHonestPerSlot() {
        assertTrue(ProactiveDigest.emptyCard(ProactiveDigest.Slot.MORNING).contains("Morning digest"))
        assertTrue(ProactiveDigest.emptyCard(ProactiveDigest.Slot.EVENING).contains("no low-priority notifications"))
    }

    @Test
    fun dueSlotLaterSlotStillFiresWhenEarlierDelivered() {
        // Morning already delivered today; evening still due tonight.
        val day = Instant.parse("2026-12-23T08:30:00Z").atZone(zone).toLocalDate().toEpochDay()
        assertEquals(
            ProactiveDigest.Slot.EVENING,
            ProactiveDigest.dueSlot(at("2026-12-23T20:30:00Z"), "08:00", "20:00", day, Long.MIN_VALUE, zone),
        )
        // Evening delivered today blocks both slots (evening is checked last
        // and is the most recent due slot).
        assertNull(ProactiveDigest.dueSlot(at("2026-12-23T20:30:00Z"), "08:00", "20:00", Long.MIN_VALUE, day, zone))
    }

    @Test
    fun dueSlotNotYetDueIsNull() {
        assertNull(ProactiveDigest.dueSlot(at("2026-12-23T06:00:00Z"), "08:00", "20:00", Long.MIN_VALUE, Long.MIN_VALUE, zone))
    }

    @Test
    fun lowPriorityDropsFlaggedKeys() {
        val a = rec("com.a", "a", "x", 1L)
        val b = rec("com.b", "b", "y", 2L)
        assertEquals(listOf(b), ProactiveDigest.lowPriority(listOf(a, b), setOf(a.key)))
    }
}
