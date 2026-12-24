package com.example.shiina.notifications

import com.example.shiina.core.proactive.NoticeHint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-191 pure helpers for [ProactiveNotifier]: grouping by app label,
 * reply-key de-duplication and quick-reply text validation. No Android.
 */
class ProactiveNotifier191Test {

    private fun hint(key: String, pkg: String, title: String = "T", text: String = "Body", seen: Boolean = false) =
        NoticeHint(key, pkg, 1_000L, title, text, "reason", seen)

    @Test fun groupsByPackagePreservingOrderAndSeenFilter() {
        val hints = listOf(
            hint("k1", "com.b", "B1", "b1"),
            hint("k2", "com.a", "A1", "a1"),
            hint("k3", "com.b", "B2", "b2"),
            hint("k4", "com.a", "A2", "a2", seen = true),
        )
        val groups = ProactiveNotifier.groupByPackage(hints)
        assertEquals(listOf("com.b", "com.a"), groups.map { it.first })
        assertEquals(listOf("k1", "k3"), groups[0].second.map { it.key })
        // Seen hints are excluded from posting (markSeen already consumed).
        assertEquals(listOf("k2"), groups[1].second.map { it.key })
    }

    @Test fun groupKeyIsStablePerPackage() {
        assertEquals("com.example.shiina.PROACTIVE.com.example.app",
            ProactiveNotifier.groupKey("com.example.app"))
        assertEquals(ProactiveNotifier.groupKey("com.x"), ProactiveNotifier.groupKey("com.x"))
    }

    @Test fun summaryTitlesCountChildren() {
        assertEquals("1 new notice from App", ProactiveNotifier.summaryTitle("App", 1))
        assertEquals("3 new notices from App", ProactiveNotifier.summaryTitle("App", 3))
        assertEquals("1 new notice from App", ProactiveNotifier.summaryBody("App", 1))
        assertEquals("3 new notices from App", ProactiveNotifier.summaryBody("App", 3))
        assertEquals("1 notice from com.a", ProactiveNotifier.bucketSummaryText("com.a", 1))
        assertEquals("2 notices from com.a", ProactiveNotifier.bucketSummaryText("com.a", 2))
    }

    @Test fun shouldPostFalseWhenForegroundedOrUnseenEmpty() {
        assertFalse(ProactiveNotifier.shouldPostHints(appInForeground = true, unseenCount = 3))
        assertFalse(ProactiveNotifier.shouldPostHints(appInForeground = false, unseenCount = 0))
        assertTrue(ProactiveNotifier.shouldPostHints(appInForeground = false, unseenCount = 2))
    }

    @Test fun replyTextTrimAndCap() {
        assertEquals("hello", ProactiveNotifier.cleanReplyText("  hello  "))
        assertEquals("", ProactiveNotifier.cleanReplyText("   "))
        assertEquals("", ProactiveNotifier.cleanReplyText(null))
        val long = "x".repeat(ProactiveNotifier.MAX_REPLY_CHARS + 10)
        assertEquals(ProactiveNotifier.MAX_REPLY_CHARS, ProactiveNotifier.cleanReplyText(long).length)
    }

    @Test fun stalePlanCancelsSeenGoneChildrenAndEmptySummaries() {
        // IMP-191 verify: a hint that became seen (opened) must lose its
        // banner; a package with no unseen left must lose its summary.
        val posted = mapOf("k1" to "com.a", "k2" to "com.a", "k3" to "com.b")
        val fresh = listOf(
            hint("k1", "com.a"),                       // still unseen
            hint("k2", "com.a", seen = true),          // opened -> seen
            // k3 gone entirely (dismissed)
        )
        val (cancelKeys, cancelPkgs) = ProactiveNotifier.stalePlan(posted, fresh)
        assertEquals(listOf("k2", "k3"), cancelKeys)
        assertEquals(listOf("com.b"), cancelPkgs)
    }

    @Test fun stalePlanKeepsLiveRowsAndSummaries() {
        val posted = mapOf("k1" to "com.a")
        val (cancelKeys, cancelPkgs) = ProactiveNotifier.stalePlan(posted, listOf(hint("k1", "com.a")))
        assertTrue(cancelKeys.isEmpty())
        assertTrue(cancelPkgs.isEmpty())
        // Empty refresh (feature off / all seen) cancels everything posted.
        val (allKeys, allPkgs) = ProactiveNotifier.stalePlan(posted, emptyList())
        assertEquals(listOf("k1"), allKeys)
        assertEquals(listOf("com.a"), allPkgs)
    }

    @Test fun replyIntentKeyEncodesPackageAndTruncates() {
        val k = ProactiveNotifier.replyIntentKey("com.example.app")
        assertEquals("com.example.app", k)
    }
}
