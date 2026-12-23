package com.example.shiina.mcpbridge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-154: saved MCP header values are masked in Edit mode — the editor never renders a
 * sealed/decrypted value, and leaving the mask untouched keeps the saved value on save.
 */
class McpHeaderMaskingTest {

    private val saved = mapOf(
        "Authorization" to "Bearer super-secret-token-value",
        "X-Api-Key" to "sk-live-secret-value",
    )

    @Test fun editTextMasksSavedValues() {
        val text = maskedHeaderLines(saved)
        // The IMP-154 expectation: header value masked, plaintext token nowhere in the text.
        assertFalse(text.contains("super-secret-token-value"))
        assertFalse(text.contains("sk-live-secret-value"))
        assertFalse(text.contains("Bearer super-secret"))
        assertEquals(
            "Authorization: $MASKED_HEADER_VALUE\nX-Api-Key: $MASKED_HEADER_VALUE",
            text,
        )
    }

    @Test fun untouchedMaskKeepsSavedValueOnSave() {
        val resolved = resolveEditedHeaders(maskedHeaderLines(saved), saved)
        assertEquals(saved, resolved)
    }

    @Test fun typedValueReplacesOnlyThatHeader() {
        val edited = "Authorization: Bearer brand-new-token\nX-Api-Key: $MASKED_HEADER_VALUE"
        val resolved = resolveEditedHeaders(edited, saved)
        assertEquals("Bearer brand-new-token", resolved["Authorization"])
        assertEquals("sk-live-secret-value", resolved["X-Api-Key"])
    }

    @Test fun deletedLineStaysDeletedAndUnknownMaskDropped() {
        val resolved = resolveEditedHeaders(
            "Authorization: $MASKED_HEADER_VALUE\nX-Unknown: $MASKED_HEADER_VALUE",
            saved,
        )
        assertEquals(mapOf("Authorization" to "Bearer super-secret-token-value"), resolved)
        assertTrue(resolveEditedHeaders("", saved).isEmpty())
        // A fresh (non-mask) value under a new name is kept as typed.
        assertEquals(
            mapOf("X-New" to "plain-value"),
            resolveEditedHeaders("X-New: plain-value", saved),
        )
    }
}
