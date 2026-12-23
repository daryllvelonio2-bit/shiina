package com.example.shiina.notifications

import com.example.shiina.core.proactive.NoticeRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-156 JVM tests for the ingest gates in [ProactiveRuntime]:
 * [BlockedApps] reads the persisted App Access block list (blocked wins
 * over allowed; blank never reads) instead of the old hardcoded
 * emptySet, and [ProactiveRulesGate] — the exact predicate the runtime
 * runs on every shaped record — enforces muted packages, muted keywords
 * (case-insensitive, title or text) and quiet hours on the POST time.
 */
class ProactiveIngestRulesTest {

    private fun record(
        pkg: String = "com.example.app",
        title: String = "Hello",
        text: String = "Body",
        postedAtMs: Long = 1_700_000_000_000L,
    ) = NoticeRecord(key = "k-$pkg", packageName = pkg, postedAtMs = postedAtMs, title = title, text = text)

    // -------------------------------------------------------------- BlockedApps

    @Test
    fun blockedPackageIsExcludedEvenWhenAllowed() {
        val allowed = setOf("com.a", "com.b")
        val blocked = setOf("com.b")
        assertTrue(BlockedApps.readable("com.a", allowed, blocked))
        assertFalse(BlockedApps.readable("com.b", allowed, blocked))
        assertTrue(BlockedApps.admits(record(pkg = "com.a"), allowed, blocked))
        assertFalse(BlockedApps.admits(record(pkg = "com.b"), allowed, blocked))
        assertEquals(setOf("com.a"), BlockedApps.blockedAllowed(allowed, blocked))
    }

    @Test
    fun unlistedAndBlankPackagesNeverRead() {
        val allowed = setOf("com.a")
        assertFalse(BlockedApps.readable("com.other", allowed, emptySet()))
        assertFalse(BlockedApps.readable("", allowed, emptySet()))
        assertFalse(BlockedApps.readable("  ", allowed, emptySet()))
        assertFalse(BlockedApps.admits(record(pkg = ""), allowed, emptySet()))
    }

    @Test
    fun emptyBlockedSetReadsAllowedPackages() {
        // The pre-IMP-156 behaviour the gate used to hardcode — still the
        // correct outcome when nothing is blocked.
        assertTrue(BlockedApps.readable("com.a", setOf("com.a"), emptySet()))
    }

    // ------------------------------------------------- notification rules (ingest)

    private fun postAt(hour: Int, minute: Int): Long =
        java.time.ZonedDateTime.of(2023, 11, 14, hour, minute, 0, 0, java.time.ZoneId.systemDefault())
            .toInstant().toEpochMilli()

    private fun passes(pkg: String, title: String, text: String, postedAtMs: Long, rules: NotificationRules): Boolean =
        ProactiveRulesGate.passes(pkg, title, text, postedAtMs, rules)

    @Test
    fun mutedPackageIsDroppedAtIngest() {
        val rules = NotificationRules(mutedPackages = listOf("com.example.app"))
        assertFalse(passes("com.example.app", "Hello", "Body", 1_700_000_000_000L, rules))
        assertTrue(passes("org.other", "Hello", "Body", 1_700_000_000_000L, rules))
    }

    @Test
    fun mutedKeywordIsDroppedCaseInsensitivelyInTitleOrText() {
        val rules = NotificationRules(mutedKeywords = listOf("SALE"))
        assertFalse(passes("com.a", "Big sale today", "Body", 1_700_000_000_000L, rules))
        assertFalse(passes("com.a", "Hi", "SALE ends soon", 1_700_000_000_000L, rules))
        assertTrue(passes("com.a", "Hello", "Body", 1_700_000_000_000L, rules))
        // Blank keywords never match.
        assertTrue(passes("com.a", "Hello", "Body", 1_700_000_000_000L, NotificationRules(mutedKeywords = listOf(" ", ""))))
    }

    @Test
    fun quietHoursMuteByPostedTimeNotByNow() {
        val rules = NotificationRules(quietStart = "22:00", quietEnd = "07:00")
        // Posted inside the window (23:30 local) -> muted; posted at noon
        // -> admitted. The gate tests the post time only.
        assertFalse(passes("com.a", "Hi", "Body", postAt(23, 30), rules))
        assertFalse(passes("com.a", "Hi", "Body", postAt(3, 0), rules))
        assertTrue(passes("com.a", "Hi", "Body", postAt(12, 0), rules))
        assertTrue(passes("com.a", "Hi", "Body", postAt(7, 0), rules))
        assertFalse(passes("com.a", "Hi", "Body", postAt(22, 0), rules))
    }

    @Test
    fun noRulesAdmitsEverything() {
        assertTrue(passes("com.a", "Anything", "At all", postAt(23, 30), NotificationRules()))
    }
}
