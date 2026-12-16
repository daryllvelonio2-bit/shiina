package com.example.shiina.notifications

import com.example.shiina.core.proactive.NoticeFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM tests for the P191/P193 app-side pure seams: [NoticeAllowStore]
 * persistence semantics, [ProactivePrefs]-free [AllowEdits] replay logic
 * (via a real store + temp prefs file stand-in), [AppAutoPick], and the
 * whitelist gate order (package gate before content).
 */
class ProactiveAllowStoreTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun store(): NoticeAllowStore = NoticeAllowStore(File(tmp.root, "allow.json"))

    @Test
    fun defaultListIsEmptyAndReadable() {
        val s = store()
        assertTrue(s.current().isEmpty())
        assertTrue(s.readable)
        assertFalse(s.dirty)
    }

    @Test
    fun addThenRemovePersistsAcrossInstances() {
        val s = store()
        assertTrue(s.setAllowed("com.example.chat", true))
        assertEquals(setOf("com.example.chat"), store().current())
        assertTrue(s.setAllowed("com.example.chat", false))
        assertTrue(store().current().isEmpty())
    }

    @Test
    fun corruptFileReadsEmptyButUnreadable() {
        val f = File(tmp.root, "allow.json")
        f.writeText("{not json")
        val s = NoticeAllowStore(f)
        assertTrue(s.current().isEmpty())
        assertFalse(s.readable)
    }

    @Test
    fun packageGateRunsBeforeContent() {
        // Not whitelisted -> dropped before any content check matters.
        val rec = com.example.shiina.core.proactive.NoticeRecord(
            key = "k", packageName = "com.other", postedAtMs = 1, title = "t", text = "body",
        )
        assertEquals(
            com.example.shiina.core.proactive.NoticeDecision.NotWhitelisted,
            NoticeFilter.decidePackage(rec.packageName, setOf("com.keep"), emptySet()),
        )
        assertEquals(
            com.example.shiina.core.proactive.NoticeDecision.Keep,
            NoticeFilter.decidePackage("com.keep", setOf("com.keep"), emptySet()),
        )
        // Self package never readable even when whitelisted.
        assertEquals(
            com.example.shiina.core.proactive.NoticeDecision.SelfPackage,
            NoticeFilter.decidePackage("com.example.shiina", setOf("com.example.shiina"), emptySet()),
        )
    }

    @Test
    fun autoPickRules() {
        assertEquals(setOf("com.sms"), AppAutoPick.onEnable(edited = false, current = emptySet(), defaultSms = "com.sms"))
        assertEquals(null, AppAutoPick.onEnable(edited = true, current = emptySet(), defaultSms = "com.sms"))
        assertEquals(null, AppAutoPick.onEnable(edited = false, current = setOf("com.x"), defaultSms = "com.sms"))
        assertTrue(AppAutoPick.adds(auto = true, pkg = "com.chat", allowed = emptySet(), message = true))
        assertFalse(AppAutoPick.adds(auto = true, pkg = "com.chat", allowed = emptySet(), message = false))
        assertFalse(AppAutoPick.adds(auto = false, pkg = "com.chat", allowed = emptySet(), message = true))
        assertFalse(AppAutoPick.adds(auto = true, pkg = "com.example.shiina", allowed = emptySet(), message = true))
    }

    @Test
    fun classifierLanguageCoversChineseScripts() {
        assertEquals("Traditional Chinese", classifierLanguage(java.util.Locale.forLanguageTag("zh-TW")))
        assertEquals("Simplified Chinese", classifierLanguage(java.util.Locale.forLanguageTag("zh-CN")))
        assertEquals("English", classifierLanguage(java.util.Locale.ENGLISH))
    }
}
