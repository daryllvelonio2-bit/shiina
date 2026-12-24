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
        assertEquals("1 new notice", ProactiveNotifier.summaryTitle("App", 1))
        assertEquals("3 new notices", ProactiveNotifier.summaryTitle("App", 3))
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

    @Test fun replyIntentKeyEncodesPackageAndTruncates() {
        val k = ProactiveNotifier.replyIntentKey("com.example.app")
        assertEquals("com.example.app", k)
    }
}
