package com.example.shiina.core.screen.uistate

import com.example.shiina.core.device.shell.KeyInjection
import com.example.shiina.core.prompt.Feedback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M30 — injection-denial reporting: a refused key press becomes [KeyInjectDenied.REASON] with the
 * vendor fix attached; ref_expired stays; a success completed another way keeps its result and gains
 * the reminder. No denial on the switch names the vendor fix.
 */
class KeyInjectDeniedTest {

    @Test fun deniedFailureIsRewrittenWithVendorFix() {
        val r = KeyInjectDenied.annotate(ActionResult.Failed("operation_failed", "inner"), KeyInjection.VENDOR_FIX)
        val f = r as ActionResult.Failed
        assertEquals(KeyInjectDenied.REASON, f.reason)
        assertTrue(f.hint.orEmpty().contains(KeyInjection.VENDOR_SWITCH))
        assertTrue(f.hint.orEmpty().contains("inner"))
    }

    @Test fun refExpiredIsLeftAlone() {
        val gone = ActionResult.Failed("ref_expired", "gone")
        assertEquals(gone, KeyInjectDenied.annotate(gone, KeyInjection.VENDOR_FIX))
    }

    @Test fun successKeepsResultAndGainsReminderPlusFix() {
        val ok = ActionResult.Ok(hint = "typed anyway")
        val r = KeyInjectDenied.annotate(ok, KeyInjection.VENDOR_FIX) as ActionResult.Ok
        assertTrue(r.hint.orEmpty().contains("typed anyway"))
        assertTrue(r.hint.orEmpty().contains(Feedback["key_inject_denied"]))
        assertTrue(r.hint.orEmpty().contains(KeyInjection.VENDOR_FIX))
    }

    @Test fun denialReasonAndVendorSwitchAreSingleSourced() {
        assertEquals("key_inject_denied", KeyInjectDenied.REASON)
        assertEquals("USB debugging (Security settings)", KeyInjection.VENDOR_SWITCH)
        assertTrue(KeyInjection.VENDOR_FIX.contains(KeyInjection.VENDOR_SWITCH))
        assertTrue(KeyInjection.diagnostics(KeyInjection.DENIED).contains(KeyInjection.VENDOR_SWITCH))
        assertNull(KeyInjection.diagnostics(KeyInjection.OK).takeIf { it.contains(KeyInjection.VENDOR_SWITCH) })
    }

    @Test fun failureMessageForTheReasonNamesTheRefusal() {
        assertTrue(Feedback["failure.key_inject_denied"].contains("refused"))
    }
}
