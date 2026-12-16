package com.example.shiina.core.safety.gate

import com.example.shiina.core.action.ClassifiedRisk
import com.example.shiina.core.safety.gate.GateTarget
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NumericKeypadEditingTest {
    private fun element(ref: String, name: String, x: Int, y: Int, width: Int = 178, height: Int = 75,
                        clickable: Boolean = true) = UiElement(
        ref, if (clickable) "button" else "view", name, x, y,
        listOf(x - width / 2, y - height / 2, x + width / 2, y + height / 2),
        resourceId = null,
        clickable = clickable,
        editable = false,
        scrollable = false,
    )

    private fun pricePad(extra: List<UiElement> = emptyList(), omit: String? = null): ScreenSnapshot {
        val keys = listOf(
            element("@decoration", "", 626, 223, 746, 67, false),
            element("@tip", "\u53EF\u4EE5\u8BBE\u300C\u7C89\u4E1D\u4EF7\u300D\u5566\uFF01\u5FEB\u53BB\u7ED9\u4F60\u7684\u7C89\u4E1D\u4E13\u5C5E\u4F18\u60E0\u5427\uFF01", 491, 301, 895, 23, false),
            element("@price", "\u4EF7\u683C\u8BBE\u7F6E3.9", 500, 367, 910, 60, false),
            element("@auction", "\u53D1\u8D77\u7ADE\u62CD", 864, 368, 183, 23),
            element("@fanPrice", "\u8BBE\u7F6E\u7C89\u4E1D\u4EF7", 197, 428, 306, 61, false),
            element("@original", "\u539F\u4EF7\u8BBE\u7F6E", 500, 491, 910, 60, false),
            element("@stock", "\u5E93\u5B58\u8BBE\u7F6E1", 500, 554, 910, 60, false),
            element("@fee", "\u9884\u4F30\u9C7C\u5C0F\u94FA\u8F6F\u4EF6\u670D\u52A1\u8D39 (1.6%)-\u00A50.06, \u9884\u4F30\u9C7C\u5C0F\u94FA\u8F6F\u4EF6\u670D\u52A1\u8D39 (1.6%)\n-\u00A50.06", 500, 611, 998, 50, false),
            element("@proceeds", "\u9884\u4F30\u5230\u624B\u4EF7(\u542B\u8FD0\u8D39) \u00A53.84, \u9884\u4F30\u5230\u624B\u4EF7(\u542B\u8FD0\u8D39) \u00A53.84", 500, 659, 998, 45, false),
            element("@1", "1", 125, 734), element("@2", "2", 375, 734), element("@3", "3", 625, 734),
            element("@4", "4", 125, 810), element("@5", "5", 375, 810), element("@6", "6", 625, 810),
            element("@7", "7", 125, 886), element("@8", "8", 375, 886), element("@9", "9", 625, 886),
            element("@dot", ".", 125, 962), element("@0", "0", 375, 962),
            element("@backspace", "\u5220\u9664", 875, 772),
            element("@hide", "\u6536\u8D77\u952E\u76D8", 625, 962),
            element("@done", "\u786E\u5B9A", 875, 924),
        ).filterNot { it.name == omit }
        return ScreenSnapshot("s1", "example.seller", keys + extra, 1080, 2400)
    }

    private fun tap(screen: ScreenSnapshot, ref: String, fresh: ScreenSnapshot? = null): Irreversible? {
        val args: JsonObject = Json.parseToJsonElement("""{"ref":"$ref","snapshotId":"s1"}""").jsonObject
        return IrreversibleDetector.classify(GateTarget.Tap, args, screen, fresh)
    }

    @Test fun decimalPriceKeypadBackspaceEditsText() {
        val screen = pricePad()
        val hit = tap(screen, "@backspace")
        assertNull(hit)
        assertFalse(ClassifiedRisk.assess(Verb.Tap, hit) { screen }.payment)
    }

    @Test fun decimalPriceKeypadDoneCommitsAnEditingField() {
        val screen = pricePad()
        val hit = tap(screen, "@done")
        assertNull(hit)
        assertFalse(ClassifiedRisk.assess(Verb.Tap, hit) { screen }.payment)
    }

    @Test fun incompleteOrAmbiguousKeypadDoesNotExemptDelete() {
        assertEquals(IrrevAction.delete, tap(pricePad(omit = "7"), "@backspace")?.action)
        val duplicate = element("@duplicate", "7", 140, 886)
        assertEquals(IrrevAction.delete, tap(pricePad(listOf(duplicate)), "@backspace")?.action)
    }

    @Test fun checkoutConfirmationRemainsGuardedEvenWithPriceEditorWords() {
        val screen = pricePad(listOf(element("@payment", "Confirm payment ¥3.99", 500, 200, 900, 70)))
        val hit = tap(screen, "@done")
        assertNotNull(hit)
        assertTrue(ClassifiedRisk.assess(Verb.Tap, hit) { screen }.payment)
        assertEquals(IrrevAction.pay, tap(screen, "@payment")?.action)
    }

    @Test fun genericAmountKeypadConfirmationRemainsGuarded() {
        val screen = pricePad().let { it.copy(elements = it.elements.filterNot { e -> e.ref == "@stock" }) }
        val hit = tap(screen, "@done")
        assertNotNull(hit)
        // The seller price page's "estimated service fee / payout" is page content, not the amount payable, so it is not judged as payment; it is still blocked as an irreversible action.
        assertFalse(ClassifiedRisk.assess(Verb.Tap, hit) { screen }.payment)
    }

    @Test fun deletingAnObjectOutsideKeypadRemainsGuarded() {
        val screen = pricePad(listOf(element("@deleteItem", "Delete item", 500, 100, 400, 70)))
        assertEquals(IrrevAction.delete, tap(screen, "@deleteItem")?.action)
        assertNotNull(tap(screen, "@done"))
    }

    @Test fun oversizedDeleteContainerIsNotAnEditingKey() {
        val screen = pricePad().let { old ->
            old.copy(elements = old.elements.map {
                if (it.ref == "@backspace") it.copy(bounds = listOf(0, 600, 999, 999)) else it
            })
        }
        assertEquals(IrrevAction.delete, tap(screen, "@backspace")?.action)
    }

    @Test fun aFreshDifferentTargetCannotReuseTheEditingExemption() {
        val before = pricePad()
        val after = before.copy(snapshotId = "s2", elements = before.elements.map {
            if (it.ref == "@backspace") it.copy(name = "Delete account") else it
        })
        assertEquals(IrrevAction.delete, tap(before, "@backspace", after)?.action)
    }

    @Test fun submitOrderIsNeverAnEditingConfirmation() {
        val screen = pricePad().let { old ->
            old.copy(elements = old.elements.map { if (it.ref == "@done") it.copy(name = "Place order") else it })
        }
        assertEquals(IrrevAction.order, tap(screen, "@done")?.action)
    }

    @Test fun unstableOrProtectedScreensDoNotExemptDelete() {
        val screen = pricePad()
        assertEquals(IrrevAction.delete, tap(screen.copy(changedDuringRead = true), "@backspace")?.action)
        assertEquals(IrrevAction.delete, tap(screen.copy(protected = true), "@backspace")?.action)
    }

    @Test fun explicitPaymentResourcePreventsAnEditingExemption() {
        val screen = pricePad().let { old ->
            old.copy(elements = old.elements.map {
                if (it.ref == "@done") it.copy(resourceId = "example:id/pay") else it
            })
        }
        assertNotNull(tap(screen, "@done"))
    }

    @Test fun publicationIsNeverAnEditingConfirmation() {
        val screen = pricePad().let { old ->
            old.copy(elements = old.elements.map { if (it.ref == "@done") it.copy(name = "Publish") else it })
        }
        assertEquals(IrrevAction.send, tap(screen, "@done")?.action)
    }
}
