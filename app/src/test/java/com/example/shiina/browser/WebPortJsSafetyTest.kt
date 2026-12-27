package com.example.shiina.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-119 pure JVM tests for [WebPortJsSafety]: the selectOption selector
 * quoting (the unquoted `$PROBE_CANDIDATES` SyntaxError), the probe-query
 * embedding used by centre/setValue, and the literal-aware refusal scan
 * (code tokens block; the same text inside strings/comments does not;
 * tokens split across literal boundaries cannot smuggle past).
 */
class WebPortJsSafetyTest {

    // ---- selectOption quoting ------------------------------------------

    @Test
    fun selectOptionJsQuotesTheProbeSelector() {
        val js = WebPortJsSafety.selectOptionJs(probeIndex = 3, option = "Ada")
        // The selector must be a JS string literal, not raw code.
        assertTrue(js.contains("document.querySelectorAll('a[href],button,input,select"))
        assertFalse(js.contains("document.querySelectorAll(a[href]"))
        assertTrue(js.contains("const el = els[3];"))
        assertTrue(js.contains("o.text.trim() === \"Ada\""))
        assertTrue(js.contains("return 'applied';"))
        assertTrue(js.contains("return 'no_such_option';"))
    }

    @Test
    fun selectOptionJsEscapesTheOptionValueAsJson() {
        val js = WebPortJsSafety.selectOptionJs(probeIndex = 0, option = "O'Brien \"x\"\n")
        // JsonPrimitive escaping keeps the JS valid.
        assertTrue(js.contains("O'Brien"))
        assertFalse(js.contains("\n\"x\""))
    }

    @Test
    fun quotedProbeCandidatesIsASingleQuotedLiteral() {
        val q = WebPortJsSafety.quotedProbeCandidates()
        assertTrue(q.startsWith("'") && q.endsWith("'"))
        // Exactly the two delimiter quotes for this constant (no internal ').
        assertEquals(2, q.count { it == '\'' })
        assertTrue(q.contains("select"))
    }

    @Test
    fun escapeJsSingleQuotedEscapesQuotesBackslashesAndNewlines() {
        assertEquals("a\\'b\\\\c\\nd", WebPortJsSafety.escapeJsSingleQuoted("a'b\\c\nd"))
    }

    // ---- refusal scan ----------------------------------------------------

    @Test
    fun networkTokensInCodeAreBlocked() {
        assertEquals("blocked_network", WebPortJsSafety.evaluateRefusal("fetch('/x')")?.error)
    }

    @Test
    fun navigationTokensInCodeAreBlocked() {
        val refused = WebPortJsSafety.evaluateRefusal("location.href = '/away'")
        assertNotNull(refused)
        assertEquals("blocked_navigation", refused!!.error)
    }

    @Test
    fun secretReadTokensInCodeAreBlocked() {
        assertNotNull(WebPortJsSafety.evaluateRefusal("return document.cookie"))
        assertNotNull(WebPortJsSafety.evaluateRefusal("localStorage.getItem('k')"))
    }

    @Test
    fun mutationTokensInCodeAreBlocked() {
        assertNotNull(WebPortJsSafety.evaluateRefusal("el.innerHTML = '<b>x</b>'"))
        assertNotNull(WebPortJsSafety.evaluateRefusal("button.click()"))
    }

    @Test
    fun tokensInsideStringsDoNotBlock() {
        assertNull(WebPortJsSafety.evaluateRefusal("return 'fetch(' + document.title"))
        assertNull(WebPortJsSafety.evaluateRefusal("""return "document.cookie is a string""""))
        assertNull(WebPortJsSafety.evaluateRefusal("return `location.href =`"))
    }

    @Test
    fun tokensInsideCommentsDoNotBlock() {
        assertNull(WebPortJsSafety.evaluateRefusal("// fetch( here\nreturn document.title"))
        assertNull(WebPortJsSafety.evaluateRefusal("/* document.cookie */ return 1"))
    }

    @Test
    fun benignReadScriptsPass() {
        assertNull(WebPortJsSafety.evaluateRefusal("return document.querySelectorAll('a').length"))
        assertNull(WebPortJsSafety.evaluateRefusal("return document.body.innerText.slice(0, 100)"))
    }

    @Test
    fun caseIsInsensitive() {
        assertNotNull(WebPortJsSafety.evaluateRefusal("FETCH('/x')"))
        assertNotNull(WebPortJsSafety.evaluateRefusal("Document.Cookie"))
    }

    @Test
    fun tokenSplitAcrossLiteralBoundaryDoesNotSmuggle() {
        // `doc` + 'ument.cookie' — blanking the literal leaves only `doc`, so
        // the full token never appears; the scan must not reconstruct it.
        val stripped = WebPortJsSafety.stripJsLiteralsAndComments("doc'ument.cookie'")
        assertFalse(stripped.contains("document.cookie"))
        assertNull(WebPortJsSafety.evaluateRefusal("doc'ument.cookie'"))
    }

    @Test
    fun stripPreservesCodeAndBlankSameLength() {
        val src = "a = 'x'; // fetch(\nb = \"y\""
        val out = WebPortJsSafety.stripJsLiteralsAndComments(src)
        assertEquals(src.length, out.length)
        assertFalse(out.contains("fetch("))
        assertTrue(out.contains("a ="))
        assertTrue(out.contains("b ="))
    }
}
