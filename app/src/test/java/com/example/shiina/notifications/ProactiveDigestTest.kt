package com.example.shiina.notifications

import com.example.shiina.core.proactive.NoticeRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    // IMP-194 follow-up: since-last window + exactly-once claim.

    @Test
    fun sinceKeepsOnlyAfterWindowStart() {
        val morning = at("2026-12-23T07:00:00Z")
        val evening = at("2026-12-23T19:00:00Z")
        val deliveredAt = at("2026-12-23T08:00:00Z")
        val records = listOf(
            rec("com.chat", "old", "before morning digest", morning),
            rec("com.chat", "new", "after morning digest", evening),
        )
        assertEquals(listOf(records[1]), ProactiveDigest.since(records, deliveredAt))
        // No delivery yet (0) keeps the whole inbox; the boundary itself is
        // exclusive (a record posted exactly at delivery time was in it).
        assertEquals(records, ProactiveDigest.since(records, 0L))
        assertEquals(listOf(records[1]), ProactiveDigest.since(records, evening - 1))
        assertEquals(emptyList<NoticeRecord>(), ProactiveDigest.since(records, evening))
    }

    @Test
    fun claimDueSlotHonoursDeliveredDays() {
        val day = 20_000L
        // Nothing delivered today: either slot may claim.
        assertTrue(ProactiveDigest.claimDueSlot(ProactiveDigest.Slot.MORNING, day, Long.MIN_VALUE, Long.MIN_VALUE))
        assertTrue(ProactiveDigest.claimDueSlot(ProactiveDigest.Slot.EVENING, day, Long.MIN_VALUE, Long.MIN_VALUE))
        // Morning delivered today: morning cannot re-claim, evening still can.
        assertEquals(false, ProactiveDigest.claimDueSlot(ProactiveDigest.Slot.MORNING, day, day, Long.MIN_VALUE))
        assertTrue(ProactiveDigest.claimDueSlot(ProactiveDigest.Slot.EVENING, day, day, Long.MIN_VALUE))
        // Evening delivered today (last slot): neither slot can claim again.
        assertEquals(false, ProactiveDigest.claimDueSlot(ProactiveDigest.Slot.MORNING, day, Long.MIN_VALUE, day))
        assertEquals(false, ProactiveDigest.claimDueSlot(ProactiveDigest.Slot.EVENING, day, Long.MIN_VALUE, day))
        // Yesterday's marks never block today.
        assertTrue(ProactiveDigest.claimDueSlot(ProactiveDigest.Slot.MORNING, day, day - 1, day - 1))
    }

    @Test
    fun sanitizedCapsAndStripsLikeIngest() {
        // Cold-start listener records pass through NoticeFilter.sanitize
        // before compose: over-long text caps at 2000 chars, title at 200,
        // control/bidi characters are stripped. Live-inbox records
        // (already sanitized on admit) are unchanged in effect.
        val longTitle = "T".repeat(300)
        val longText = "x".repeat(3_000) + "\u202E" + "y".repeat(10)
        val clean = rec("com.chat", "Short", "hello", 1L)
        val out = ProactiveDigest.sanitized(listOf(rec("com.chat", longTitle, longText, 2L), clean))
        assertEquals(200, out[0].title.length)
        assertEquals(2_000, out[0].text.length)
        assertFalse(out[0].text.contains("\u202E"))
        assertEquals(clean, out[1])
    }

    @Test
    fun tenNotificationsComposeOneGroupedCardWithSources() {
        // The IMP-194 Test line, as a pure composition: 10 notifications in,
        // one grouped card out, sources named (package + label).
        val base = at("2026-12-23T07:00:00Z")
        val records = (1..10).map { i ->
            rec(if (i % 2 == 0) "com.mail" else "com.chat", "T$i", "body $i", base + i * 1000L)
        }
        val text = ProactiveDigest.compose(ProactiveDigest.Slot.MORNING, records) { pkg ->
            if (pkg == "com.chat") "Chats" else "Mail"
        }!!
        assertTrue(text.contains("10 notifications"))
        assertTrue(text.contains("Chats (com.chat): 5"))
        assertTrue(text.contains("Mail (com.mail): 5"))
        assertTrue(text.contains("T10"))
    }
}
