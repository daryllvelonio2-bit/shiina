package com.example.shiina.files.sandbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-122 seams: forwarder allowlist + per-launch secret (pure helpers). */
class ZenFreeTransportTest {

    @Test
    fun targetAllowedAcceptsOpencodeHttps() {
        assertTrue(ZenFreeTransport.targetAllowed(null))
        assertTrue(ZenFreeTransport.targetAllowed(ZenFreeTransport.DEFAULT_TARGET))
        assertTrue(ZenFreeTransport.targetAllowed("https://opencode.ai/inference/openai/v1/chat/completions"))
        assertTrue(ZenFreeTransport.targetAllowed("https://api.opencode.ai/v1/chat/completions"))
    }

    @Test
    fun targetAllowedRejectsSsrfTargets() {
        assertFalse(ZenFreeTransport.targetAllowed("http://opencode.ai/v1/chat/completions"))
        assertFalse(ZenFreeTransport.targetAllowed("https://example.com/v1"))
        assertFalse(ZenFreeTransport.targetAllowed("https://127.0.0.1:8080/admin"))
        assertFalse(ZenFreeTransport.targetAllowed("https://10.0.0.5/"))
        assertFalse(ZenFreeTransport.targetAllowed("https://169.254.169.254/latest/meta-data/"))
        assertFalse(ZenFreeTransport.targetAllowed("https://opencode.ai.evil.com/v1"))
        assertFalse(ZenFreeTransport.targetAllowed("https://evilopencode.ai/v1"))
        assertFalse(ZenFreeTransport.targetAllowed("file:///etc/passwd"))
        assertFalse(ZenFreeTransport.targetAllowed("not a url"))
    }

    @Test
    fun secretMatchesIsExactAndNullSafe() {
        val s = ZenFreeTransport.newSecret()
        assertTrue(s.length == 64)
        assertTrue(ZenFreeTransport.secretMatches(s, s))
        val other = if (s.last() == '0') '1' else '0'
        assertFalse(ZenFreeTransport.secretMatches(s.dropLast(1) + other, s))
        assertFalse(ZenFreeTransport.secretMatches(s, s + "x"))
        assertFalse(ZenFreeTransport.secretMatches(null, s))
        assertFalse(ZenFreeTransport.secretMatches(s, null))
        assertFalse(ZenFreeTransport.secretMatches("", s))
        assertFalse(ZenFreeTransport.secretMatches(s, ""))
    }

    @Test
    fun newSecretIsFreshPerCall() {
        assertTrue(ZenFreeTransport.newSecret() != ZenFreeTransport.newSecret())
    }

    @Test
    fun allowlistPrefixMatchesDefaultTarget() {
        assertEquals("https://opencode.ai/", ZenFreeTransport.ALLOWED_TARGET_PREFIX)
        assertTrue(ZenFreeTransport.DEFAULT_TARGET.startsWith(ZenFreeTransport.ALLOWED_TARGET_PREFIX))
    }
}
