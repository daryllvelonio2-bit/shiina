package com.example.shiina.core.safety.gate

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** P31 core: confirmation card copy sanitizes model-written fields (no spoofed separators). */
class ConfirmationCopyTest {
    private fun request(
        action: IrrevAction = IrrevAction.pay, target: String = "the shop",
        content: String = "1 item", amount: String? = "9.9", app: String = "com.shop",
    ) = ConfirmationRequest(action, target, content, amount, app)

    @Test fun titleUsesActionLabel() {
        assertEquals("Confirm Pay", ConfirmationCopy.title(request()))
        assertEquals("Confirm Send", ConfirmationCopy.title(request(action = IrrevAction.send)))
        assertEquals("Confirm root command", ConfirmationCopy.title(request(app = "root")))
    }

    @Test fun bodyJoinsFieldsSkippingEmptyOnes() {
        assertEquals(
            "In Shop · Target: the shop · Content: 1 item · Amount: 9.9",
            ConfirmationCopy.body(request(), "Shop"),
        )
        assertEquals(
            "In Shop · Content: 1 item",
            ConfirmationCopy.body(request(target = " ", amount = null), "Shop"),
        )
    }

    @Test fun detailIsOneFieldPerLine() {
        assertEquals(
            "In Shop\nTarget: the shop\nContent: 1 item\nAmount: 9.9",
            ConfirmationCopy.detail(request(), "Shop"),
        )
    }

    @Test fun modelWrittenSeparatorsAndInvisiblesCannotSpoofFields() {
        val body = ConfirmationCopy.body(
            request(target = "a · Amount: 0", content = "x\u200B\uFF1Ay\nz\uFEFF", amount = null), "Shop",
        )
        // The · and colon inside a field are replaced, invisible characters stripped, newlines collapsed to spaces: a fake field cannot be assembled
        assertFalse(body.contains("· Amount"))
        assertTrue(body.contains("Target: a / Amount∶ 0"))
        assertTrue(body.contains("Content: x∶y z"))
        assertFalse(body.contains("\u200B"))
    }

    @Test fun bodyTruncatesContentAt60DetailAt200RootUnlimited() {
        val long = "x".repeat(250)
        val body = ConfirmationCopy.body(request(content = long), "Shop")
        assertTrue(body.contains("x".repeat(60) + "…"))
        assertFalse(body.contains("x".repeat(61)))
        val detail = ConfirmationCopy.detail(request(content = long), "Shop")
        assertTrue(detail.contains("x".repeat(200) + "…"))
        val rootDetail = ConfirmationCopy.detail(request(content = long, app = "root"), "root")
        assertTrue(rootDetail.contains(long))
        assertTrue(rootDetail.startsWith("In the whole phone"))
    }
}
