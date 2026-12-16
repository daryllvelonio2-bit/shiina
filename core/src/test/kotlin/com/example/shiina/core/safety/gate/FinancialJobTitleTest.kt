package com.example.shiina.core.safety.gate

import com.example.shiina.core.safety.gate.GateTarget
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class FinancialJobTitleTest {
    private val detector = IrreversibleDetector
    private fun element(name: String, ref: String = "@e1", clickable: Boolean = true) =
        UiElement(ref, "button", name, 0, 0, listOf(100, 200, 900, 300), null, clickable, false, false)
    private fun screen(vararg elements: UiElement, id: String = "s1") =
        ScreenSnapshot(id, "com.example.jobs", elements.toList(), 1080, 2400)
    private fun args(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun financialJobTitlesAreNotPaymentActions() {
        for (title in listOf(
            "Cross-border payment product manager", "Payment product manager", "Payment engineer", "Payment operations", "Payment architect",
            "Payment specialist", "Transfer accountant", "Settle accountant", "Payment development engineer", "Payment operations manager",
            "Payment product manager Beijing", "Payment product manager (cross-border)", "Payment product manager 20–40K·15 months salary",
        )) {
            assertNull(title, detector.matchName(title))
        }
    }

    @Test fun jobTitleClicksWorkForReferencesCoordinatesAndFallbackLabels() {
        val title = "Payment engineer"
        val s = screen(element(title))
        for (call in listOf(
            """{"ref":"@e1","snapshotId":"s1"}""",
            """{"x":500,"y":250}""",
            """{"x":500,"y":250,"target":"$title","text":"$title","seen":"$title"}""",
        )) assertNull(call, detector.classify(GateTarget.Tap, args(call), s, s))
        for (key in listOf("target", "text", "seen")) {
            assertNull(key, detector.classify(GateTarget.Tap, args("""{"x":500,"y":250,"$key":"$title"}"""), null))
        }
        val card = screen(element(""), element(title, "@e2", clickable = false))
        assertNull(detector.classify(GateTarget.Tap, args("""{"ref":"@e1","snapshotId":"s1"}"""), card))
    }

    @Test fun jobTitleDoesNotSupplyPaymentContext() {
        val title = element("Transfer accountant", clickable = false)
        val salary = element("150-200 yuan/day", "@e2", clickable = false).copy(bounds = listOf(100, 400, 900, 450))
        val s = screen(title, salary)
        assertNull(detector.paymentPage(s))
        assertFalse(detector.hasPayableAmount(s))
        assertNull(detector.matchName("Confirm", screen(title)))
    }

    @Test fun explicitActionsAndOtherOccurrencesStillMatch() {
        for (label in listOf(
            "Pay", "Confirm pay", "Pay immediately", "Transfer to accountant", "Pay to manager", "Pay with Alipay", "Pay engineer",
            "Confirm payment product manager", "Confirm payment engineer", "Immediately pay specialist", "Please pay engineer", "Please first pay engineer",
            "Pay engineer right now", "Pay engineer ¥100", "Pay accountant (¥100)",
            "Payment product manager service fee", "Payment engineer salary", "Payment product manager pay", "Payment engineer pay",
        )) assertEquals(label, IrrevAction.pay, detector.matchName(label))
        assertEquals(IrrevAction.delete, detector.matchName("Delete payment product manager"))
        assertEquals(IrrevAction.order, detector.matchName("Buy product manager course"))
        assertEquals(IrrevAction.order, detector.matchName("Submit order"))
        assertEquals(IrrevAction.order, detector.matchName("Settle accountant 100 yuan"))
        assertEquals(IrrevAction.submit, detector.matchName("Contact now"))
    }

    @Test fun jobTitleCannotHidePaymentResourceOrFreshPaymentButton() {
        val old = screen(element("Payment engineer"))
        val tap = args("""{"ref":"@e1","snapshotId":"s1"}""")
        val now = screen(element("Pay now"), id = "fresh")
        assertEquals(IrrevAction.pay, detector.classify(GateTarget.Tap, tap, old, now)?.action)
        val resource = screen(element("Payment engineer").copy(resourceId = "com.example:id/btn_pay"))
        assertEquals(IrrevAction.pay, detector.classify(GateTarget.Tap, tap, resource)?.action)
        val checkout = screen(element("Payment engineer"),
            element("Confirm pay", "@e2").copy(bounds = listOf(100, 800, 900, 900)))
        assertEquals(IrrevAction.pay, detector.classify(GateTarget.Tap,
            args("""{"ref":"@e2","snapshotId":"s1"}"""), checkout)?.action)
        assertEquals(IrrevAction.pay, detector.matchName("Confirm", checkout))
    }

    @Test fun occupationFollowedByPaymentDetailsIsStillAPayment() {
        for (label in listOf("Payment engineer salary", "Payment product manager (service fee)", "Payment specialist - fee", "Transfer accountant remuneration")) {
            assertEquals(label, IrrevAction.pay, detector.matchName(label))
        }
        assertEquals(IrrevAction.order, detector.matchName("Settle accountant salary"))
    }
}
