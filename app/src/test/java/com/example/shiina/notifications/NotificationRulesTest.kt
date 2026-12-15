package com.example.shiina.notifications

import com.example.shiina.a11y.ShiinaNotificationListener
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure read model in NotificationRules.kt (P189–P193):
 * [NotificationRules] quiet-hours maths and [NotificationReadModel]
 * filtering/grouping/catch-up over listener records.
 *
 * The records are the listener's own plain data class, so no Android is
 * needed. Quiet-hours `passes` checks use a post time of 0 (1970-01-01
 * 00:00 UTC): its local minute-of-day depends on the JVM default zone, so
 * quiet-hours pass/fail is asserted through explicit rules against
 * [NotificationRules.inQuietHours] (zone-free) and through package/keyword
 * filtering instead. Zone-dependent `passes` quiet branches are named in
 * the harness for device runs.
 */
class NotificationRulesTest {

    private fun recorded(
        key: String = "k1",
        packageName: String = "com.example.app",
        title: String? = "Hello",
        text: String? = "Body text",
        postTimeMs: Long = 1_000L,
    ) = ShiinaNotificationListener.Recorded(key, packageName, title, text, postTimeMs)

    // ------------------------------------------------------------ quiet hours

    @Test
    fun quietHoursAreOffUnlessBothEndsAreSet() {
        assertFalse(NotificationRules().quietHoursOn)
        assertFalse(NotificationRules(quietStart = "22:00").quietHoursOn)
        assertFalse(NotificationRules(quietEnd = "07:00").quietHoursOn)
        assertTrue(NotificationRules(quietStart = "22:00", quietEnd = "07:00").quietHoursOn)
        assertFalse(NotificationRules(quietStart = "22:00").inQuietHours(23 * 60))
    }

    @Test
    fun parseMinuteParsesHhMmAndRejectsGarbage() {
        assertEquals(0, NotificationRules.parseMinute("00:00"))
        assertEquals(22 * 60 + 5, NotificationRules.parseMinute("22:05"))
        assertEquals(23 * 60 + 59, NotificationRules.parseMinute(" 23:59 "))
        assertEquals(null, NotificationRules.parseMinute("nope"))
        assertEquals(null, NotificationRules.parseMinute("25:00"))
        assertEquals(null, NotificationRules.parseMinute(""))
    }

    @Test
    fun inWindowSameDayIsStartInclusiveEndExclusive() {
        val rules = NotificationRules(quietStart = "09:00", quietEnd = "17:00")
        assertTrue(rules.inQuietHours(9 * 60))
        assertTrue(rules.inQuietHours(12 * 60))
        assertFalse(rules.inQuietHours(17 * 60))
        assertFalse(rules.inQuietHours(8 * 60 + 59))
    }

    @Test
    fun inWindowWrappingMidnightCoversBothSides() {
        val rules = NotificationRules(quietStart = "22:00", quietEnd = "07:00")
        assertTrue(rules.inQuietHours(22 * 60))
        assertTrue(rules.inQuietHours(23 * 60 + 59))
        assertTrue(rules.inQuietHours(0))
        assertTrue(rules.inQuietHours(6 * 60 + 59))
        assertFalse(rules.inQuietHours(7 * 60))
        assertFalse(rules.inQuietHours(12 * 60))
    }

    @Test
    fun equalOrUnparseableEndsMeanNoQuietWindow() {
        assertFalse(NotificationRules(quietStart = "08:00", quietEnd = "08:00").inQuietHours(8 * 60))
        assertFalse(NotificationRules(quietStart = "bogus", quietEnd = "08:00").inQuietHours(8 * 60))
    }

    // ---------------------------------------------------------------- passes

    @Test
    fun passesFiltersMutedPackagesExactly() {
        val rules = NotificationRules(mutedPackages = listOf("com.example.app"))
        assertFalse(NotificationReadModel.passes(recorded(), rules, nowMs = 2_000L))
        assertTrue(
            NotificationReadModel.passes(recorded(packageName = "org.other"), rules, nowMs = 2_000L),
        )
    }

    @Test
    fun passesFiltersMutedKeywordsCaseInsensitivelyInTitleOrText() {
        val rules = NotificationRules(mutedKeywords = listOf("SALE"))
        assertFalse(
            NotificationReadModel.passes(recorded(title = "Big sale today"), rules, nowMs = 2_000L),
        )
        assertFalse(
            NotificationReadModel.passes(recorded(title = "Hi", text = "SALE ends soon"), rules, nowMs = 2_000L),
        )
        assertTrue(NotificationReadModel.passes(recorded(), rules, nowMs = 2_000L))
    }

    @Test
    fun passesToleratesNullTitleAndText() {
        assertTrue(
            NotificationReadModel.passes(
                recorded(title = null, text = null),
                NotificationRules(mutedKeywords = listOf("anything")),
                nowMs = 2_000L,
            ),
        )
    }

    @Test
    fun applyRulesKeepsOnlyPassingItemsInOrder() {
        val items = listOf(
            recorded(key = "a", packageName = "com.keep"),
            recorded(key = "b", packageName = "com.mute"),
            recorded(key = "c", packageName = "com.keep2"),
        )
        val kept = NotificationReadModel.applyRules(
            items,
            NotificationRules(mutedPackages = listOf("com.mute")),
            nowMs = 2_000L,
        )
        assertEquals(listOf("a", "c"), kept.map { it.key })
    }

    // ------------------------------------------------------------------ dedup

    @Test
    fun dedupByKeyDropsExactRepeatsOfTheSameKeyAndPostTime() {
        val first = recorded(key = "dup", postTimeMs = 5_000L)
        val repeat = recorded(key = "dup", postTimeMs = 5_000L)
        val fresh = recorded(key = "dup", postTimeMs = 6_000L)
        val other = recorded(key = "other", postTimeMs = 5_000L)
        val kept = NotificationReadModel.dedupByKey(listOf(first, repeat, fresh, other))
        // NoticeDedup: same key + same post time is not fresh; a newer post
        // time for the same key is fresh again.
        assertEquals(listOf("dup", "dup", "other"), kept.map { it.key })
        assertEquals(5_000L, kept[0].postTimeMs)
        assertEquals(6_000L, kept[1].postTimeMs)
    }

    // --------------------------------------------------------------- grouping

    @Test
    fun groupByAppSortsGroupsByNewestItemAndItemsNewestFirst() {
        val items = listOf(
            recorded(key = "a1", packageName = "com.a", postTimeMs = 100L),
            recorded(key = "b1", packageName = "com.b", postTimeMs = 300L),
            recorded(key = "a2", packageName = "com.a", postTimeMs = 200L),
        )
        val groups = NotificationReadModel.groupByApp(items)
        assertEquals(listOf("com.b", "com.a"), groups.map { it.first })
        assertEquals(listOf("a2", "a1"), groups[1].second.map { it.key })
    }

    @Test
    fun groupByAppOfEmptyIsEmpty() {
        assertTrue(NotificationReadModel.groupByApp(emptyList()).isEmpty())
    }

    // ---------------------------------------------------------------- catch-up

    @Test
    fun catchUpGroupsIsEmptyWhenEitherWatermarkIsUnknown() {
        val items = listOf(recorded(postTimeMs = 10_000L))
        assertTrue(NotificationReadModel.catchUpGroups(items, enabledAtMs = 0L, lastLockedAtMs = 5_000L).isEmpty())
        assertTrue(NotificationReadModel.catchUpGroups(items, enabledAtMs = 5_000L, lastLockedAtMs = 0L).isEmpty())
        assertTrue(NotificationReadModel.catchUpGroups(items, enabledAtMs = 0L, lastLockedAtMs = 0L).isEmpty())
    }

    @Test
    fun catchUpGroupsKeepsOnlyItemsAfterBothWatermarks() {
        val items = listOf(
            recorded(key = "before", packageName = "com.a", postTimeMs = 1_000L),
            recorded(key = "at", packageName = "com.a", postTimeMs = 5_000L),
            recorded(key = "after", packageName = "com.b", postTimeMs = 9_000L),
        )
        // CatchUp.select keeps postedAtMs strictly greater than max(both).
        val groups = NotificationReadModel.catchUpGroups(items, enabledAtMs = 2_000L, lastLockedAtMs = 5_000L)
        assertEquals(1, groups.size)
        assertEquals("com.b", groups[0].first)
        assertEquals(listOf("after"), groups[0].second.map { it.key })

        val byEnabled = NotificationReadModel.catchUpGroups(items, enabledAtMs = 8_000L, lastLockedAtMs = 2_000L)
        assertEquals(listOf("after"), byEnabled.flatMap { it.second }.map { it.key })
    }

    // ---------------------------------------------------------------- display

    @Test
    fun displayTitleFallsBackTitleThenTextThenPackage() {
        assertEquals("Hello", NotificationReadModel.displayTitle(recorded()))
        assertEquals("Body text", NotificationReadModel.displayTitle(recorded(title = null)))
        assertEquals("Body text", NotificationReadModel.displayTitle(recorded(title = "")))
        assertEquals(
            "com.example.app",
            NotificationReadModel.displayTitle(recorded(title = null, text = null)),
        )
    }

    @Test
    fun displayTextReturnsBodyForNonChatPackages() {
        assertEquals("Body text", NotificationReadModel.displayText(recorded()))
        assertEquals("", NotificationReadModel.displayText(recorded(title = "T", text = null)))
    }

    @Test
    fun toCoreRecordMapsFieldsWithEmptyStringFallbacks() {
        val core = NotificationReadModel.toCoreRecord(recorded(title = null, text = null, postTimeMs = 77L))
        assertEquals("k1", core.key)
        assertEquals("com.example.app", core.packageName)
        assertEquals(77L, core.postedAtMs)
        assertEquals("", core.title)
        assertEquals("", core.text)
    }

    @Test
    fun watermarksKnownNeedsBothTimestamps() {
        assertFalse(CatchUpWatermarks().known)
        assertFalse(CatchUpWatermarks(enabledAtMs = 5L).known)
        assertFalse(CatchUpWatermarks(lastLockedAtMs = 5L).known)
        assertTrue(CatchUpWatermarks(enabledAtMs = 5L, lastLockedAtMs = 6L).known)
    }
}
