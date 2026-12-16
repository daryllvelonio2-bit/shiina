package com.example.shiina.core.safety.gate

import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import com.example.shiina.core.testing.verb

/** When asking, only the spending step needs approval: the pages below all carry a payable amount of ¥25, and every declaration carries it too. */
class ConfirmationGateTest {
    private fun req(action: IrrevAction, app: String, target: String = "Zhang San", content: String = "see you tomorrow") =
        ConfirmationRequest(action, target, content, "¥25", app)
    private fun hit(action: IrrevAction) = Irreversible(action, "x")
    private fun el(name: String, editable: Boolean = false, top: Int = 0) =
        UiElement("@e1", "v", name, 0, 0, listOf(0, top, 999, top + 60), null, true, editable, false)
    /** The chat page with [peer]: the title is at the top and the input box holds [typed]. */
    private fun chat(app: String = "com.a", typed: String = "see you tomorrow", peer: String = "Zhang San", vararg more: UiElement) =
        ScreenSnapshot("s", app, listOf(el(peer, top = 30), el("¥25", top = 800), el(typed, editable = true, top = 900), el("Send", top = 900)) + more, 1080, 2400)

    private fun approved(r: ConfirmationRequest, step: Int = 1) = ConfirmationGate().apply {
        assertEquals(DeclareResult.Pending, declare(r, r.app)); decide(true, step)
    }

    @Test fun approvalIsSingleUseAndScoped() {
        val g = approved(req(IrrevAction.send, "com.a"))
        assertEquals(Permit.Allowed, g.permits(hit(IrrevAction.send), chat(), 2))
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
        // another action or another app: no match, and the approval is dropped with it
        val kind = approved(req(IrrevAction.send, "com.a"))
        assertTrue(kind.permits(hit(IrrevAction.delete), chat(), 2) is Permit.Mismatch)
        assertEquals(Permit.NoGrant, kind.permits(hit(IrrevAction.send), chat(), 2))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(app = "com.b"), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), null, 2) is Permit.Mismatch)
    }

    @Test fun nonPayableAmountsDoNotCauseApprovalMismatchLoops() {
        val page = ScreenSnapshot("s", "com.a", listOf(
            el("Sample target", top = 200), el("150-200 yuan/day", top = 280), el("Submit", top = 900),
        ), 1080, 2400)
        fun request(amount: String?) = ConfirmationRequest(IrrevAction.submit, "Sample target", "submit application", amount, "com.a")
        val hit = Irreversible(IrrevAction.submit, "Submit")
        // a range, only one end declared, or no amount at all is not a mismatch; an approval still permits only once, leaving no grant behind to cause repeated checks
        for (amount in listOf("150-200 yuan/day", "150", "200 yuan", null)) {
            val gate = approved(request(amount))
            assertEquals(amount ?: "none", Permit.Allowed, gate.permits(hit, page, 2))
            assertEquals(amount ?: "none", Permit.NoGrant, gate.permits(hit, page, 2))
        }
        // the payable context does not skip the amount just because the action is called "submit": no amount or a wrong amount still does not permit
        val due = page.copy(elements = page.elements + el("Total ¥25", top = 800))
        assertTrue(approved(request(null)).permits(hit, due, 2) is Permit.Mismatch)
        assertTrue(approved(request("150-200 yuan/day")).permits(hit, due, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(request("¥25")).permits(hit, due, 2))
    }

    // contact and apply buttons are checked like submit: the target (role, company) may be anywhere on the screen, and there is no input text to check
    @Test fun contactButtonApprovalChecksTargetOnScreen() {
        val page = ScreenSnapshot("s", "www.jobs.example", listOf(el("Product manager · Some Company", top = 400), el("¥25", top = 430), el("Contact now", top = 460)), 1080, 2400)
        val r = req(IrrevAction.submit, "www.jobs.example", target = "product manager", content = "tap Contact now, which sends the preset greeting")
        assertEquals(Permit.Allowed, approved(r).permits(hit(IrrevAction.submit), page, 2))
        assertTrue(approved(r.copy(target = "operations specialist")).permits(hit(IrrevAction.submit), page, 2) is Permit.Mismatch)
    }

    @Test fun declineGrantsNothing() {
        val g = ConfirmationGate()
        g.declare(req(IrrevAction.send, "com.a"), "com.a")
        g.decide(false)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
        g.decide(true)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
    }

    @Test fun mismatchWhenForegroundDiffers() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Mismatch, g.declare(req(IrrevAction.send, "com.a"), "com.b"))
        assertEquals(DeclareResult.Mismatch, g.declare(req(IrrevAction.send, "com.a"), null))
        g.decide(true)
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 1))
    }

    @Test fun resetDropsUnusedApprovals() {
        val g = approved(req(IrrevAction.send, "com.a"))
        g.reset()
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 2))
    }

    // C3: an approval is bound to the declared target and content
    @Test fun approvalMustMatchTargetAndContent() {
        assertTrue(approved(req(IrrevAction.send, "com.a", target = "Li Si")).permits(hit(IrrevAction.send), chat(), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = "see you the day after"), 2) is Permit.Mismatch)
        // case B: the conversation holds "see you tomorrow" but the input box holds something else
        val bubble = chat(typed = "see you the day after", more = arrayOf(el("see you tomorrow", top = 500)))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), bubble, 2) is Permit.Mismatch)
        // case A: "see you tomorrow" was approved but what gets typed is "see you tomorrow plus a link"
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = "see you tomorrow http://x.example"), 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), chat(typed = ""), 2, typing = "see you tomorrow http://x.example") is Permit.Mismatch)
        // when the declared content was shortened (ending in …) the prefix is compared
        val long = "a rather long sentence".repeat(40)
        val capped = long.take(199) + "…"
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a", content = capped)).permits(hit(IrrevAction.send), chat(typed = long), 2))
        // phone_type_text with Enter: the text this step will type is what gets compared
        val empty = chat(typed = "")
        assertEquals(Permit.Allowed, approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), empty, 2, typing = "see you tomorrow"))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), empty, 2, typing = "something else") is Permit.Mismatch)
        // delete does not compare content; the target may be anywhere on the screen that is not editable
        val del = ScreenSnapshot("s", "com.a", listOf(el("Zhang San", top = 500), el("¥25", top = 550), el("Delete", top = 600)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(req(IrrevAction.delete, "com.a", content = "the whole conversation")).permits(hit(IrrevAction.delete), del, 2))
    }

    // round 2 item 2: for a send the target must be in the title bar, not only in the input box, and be at least two characters
    @Test fun targetBindingIsStrict() {
        // "Zhang San says see you tomorrow" typed in Li Si's chat
        val other = chat(peer = "Li Si", typed = "Zhang San says see you tomorrow")
        assertTrue(approved(req(IrrevAction.send, "com.a", content = "Zhang San says see you tomorrow")).permits(hit(IrrevAction.send), other, 2) is Permit.Mismatch)
        // Zhang San appearing only in the message body (not at the top) does not count either
        val body = chat(peer = "Li Si", more = arrayOf(el("Zhang San", top = 500)))
        assertTrue(approved(req(IrrevAction.send, "com.a")).permits(hit(IrrevAction.send), body, 2) is Permit.Mismatch)
        assertTrue(approved(req(IrrevAction.send, "com.a", target = "Z")).permits(hit(IrrevAction.send), chat(peer = "Z"), 2) is Permit.Mismatch)
    }

    // round 2 item 3: an order must carry an amount, and that amount must be on the screen
    @Test fun orderAmountMustBeOnScreen() {
        fun order(amount: String?) = ConfirmationRequest(IrrevAction.order, "earphones", "buy a pair of earphones", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(el("earphones", top = 300), el("¥25.00", top = 400), el("Buy now", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("25 yuan")).permits(hit(IrrevAction.order), page, 2))
        assertTrue(approved(order("¥39")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertTrue(approved(order(null)).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
    }

    @Test fun dollarTotalsBindTheAmount() {
        fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "earphones", "buy a pair of earphones", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(el("earphones", top = 300), el("shipping NT$60", top = 350), el("total NT$1,290", top = 400), el("checkout", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("NT$1290")).permits(hit(IrrevAction.order), page, 2))
        assertTrue(approved(order("NT$60")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
    }

    // the approval is for that step itself: tapping elsewhere, swiping or going back in between, or several steps passing, does not revoke it; it is gone once used
    @Test fun approvalSurvivesOtherGesturesAndIsUsedOnce() {
        val g = approved(req(IrrevAction.send, "com.a"), step = 1)
        assertEquals(Permit.Allowed, g.permits(hit(IrrevAction.send), chat(), 20))
        assertEquals(Permit.NoGrant, g.permits(hit(IrrevAction.send), chat(), 21))
    }

    // I1 / M2
    @Test fun paymentNeverApprovedAndDeclinedKindNotAskedAgain() {
        val g = ConfirmationGate()
        assertEquals(DeclareResult.Unsupported, g.declare(req(IrrevAction.pay, "com.a"), "com.a"))
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.send, "com.a"), "com.a"))
        g.decide(false)
        assertEquals(DeclareResult.Declined, g.declare(req(IrrevAction.send, "com.a", target = "Li Si"), "com.a"))
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.delete, "com.a"), "com.a"))
        g.reset()
        assertEquals(DeclareResult.Pending, g.declare(req(IrrevAction.send, "com.a"), "com.a"))
        // even with another approval granted, payment is not permitted
        g.decide(true)
        assertTrue(g.permits(hit(IrrevAction.pay), chat(), 1) is Permit.Mismatch)
    }

    // 0b-2: the amount is compared only with numbers that carry a currency; with a total present the total is used, otherwise the largest one outside the scroll area
    @Test fun orderAmountComparedWithCurrencyAmountsAndTotal() {
        fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "earphones", "buy a pair of earphones", amount, "com.a")
        val page = ScreenSnapshot("s", "com.a", listOf(
            el("earphones", top = 100), el("25 sold", top = 200), el("spend 25 save 3", top = 300), el("¥2,599", top = 400), el("Submit order", top = 900),
        ), 1080, 2400)
        assertTrue(approved(order("25")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertTrue(approved(order("3 yuan")).permits(hit(IrrevAction.order), page, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("2599 yuan")).permits(hit(IrrevAction.order), page, 2))
        // with a total present only the total counts (the label and the amount in one element, or the one right after the label)
        val total = ScreenSnapshot("s", "com.a", listOf(
            el("earphones", top = 100), el("¥2599", top = 200), el("shipping ¥10", top = 300), el("Total:", top = 900), el("¥2609", top = 900), el("Submit order", top = 900),
        ), 1080, 2400)
        assertTrue(approved(order("2599")).permits(hit(IrrevAction.order), total, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("¥2609.00")).permits(hit(IrrevAction.order), total, 2))
        val inline = ScreenSnapshot("s", "com.a", listOf(el("earphones", top = 100), el("paid ¥88", top = 900)), 1080, 2400)
        assertEquals(Permit.Allowed, approved(order("88 yuan")).permits(hit(IrrevAction.order), inline, 2))
        // prices inside the scroll area do not count
        val scrolled = ScreenSnapshot("s", "com.a", listOf(
            UiElement("@e9", "v", "", 0, 0, listOf(0, 0, 999, 800), null, false, false, true),
            el("earphones", top = 100), el("¥2599", top = 200), el("¥19", top = 850),
        ), 1080, 2400)
        assertTrue(approved(order("2599")).permits(hit(IrrevAction.order), scrolled, 2) is Permit.Mismatch)
        assertEquals(Permit.Allowed, approved(order("19")).permits(hit(IrrevAction.order), scrolled, 2))
    }

    private fun at(name: String, l: Int, t: Int, r: Int, b: Int, editable: Boolean = false, scrollable: Boolean = false, hint: Boolean = false) =
        UiElement("@e", "v", name, 0, 0, listOf(l, t, r, b), null, true, editable, scrollable, hint = hint)
    private fun order(amount: String) = ConfirmationRequest(IrrevAction.order, "earphones", "buy a pair of earphones", amount, "com.a")
    private fun page(vararg e: UiElement) = ScreenSnapshot("s", "com.a", listOf(at("earphones", 0, 100, 999, 160)) + e, 1080, 2400)

    // fix 1 I1(a): the total is split across several elements
    @Test fun splitTotalIsJoined() {
        val p = page(at("Total:", 0, 900, 150, 960), at("¥", 160, 900, 190, 960), at("1299", 200, 900, 300, 960), at(".00", 300, 900, 350, 960),
            at("Submit order", 700, 900, 999, 960))
        assertEquals(Permit.Allowed, approved(order("1299 yuan")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2))
        assertTrue(approved(order("1299.5")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2) is Permit.Mismatch)
        // the total label is there but no amount can be read: do not permit
        val unreadable = page(at("Total:", 0, 900, 150, 960), at("¥2599", 0, 300, 999, 360), at("Submit order", 700, 900, 999, 960))
        assertTrue(approved(order("2599")).permits(Irreversible(IrrevAction.order, "Submit order"), unreadable, 2) is Permit.Mismatch)
    }

    // fix 1 I1(b): "Total ¥1" typed into the notes box and each shop's subtotal in a list do not count; discount amounts do not count either
    @Test fun typedAndPerShopTotalsIgnored() {
        val p = page(
            at("", 0, 0, 999, 800, scrollable = true),
            at("shop subtotal total ¥30", 0, 200, 999, 260),
            at("Total ¥1", 0, 400, 999, 460, editable = true),
            at("saved ¥5", 0, 850, 400, 900),
            at("Total ¥95", 0, 900, 600, 960), at("Submit order", 700, 900, 999, 960),
        )
        assertEquals(Permit.Allowed, approved(order("95")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2))
        for (a in listOf("1", "30", "5")) assertTrue(a, approved(order(a)).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2) is Permit.Mismatch)
        // with no total present, discounts and shipping are not treated as the largest amount
        val noTotal = page(at("¥99", 0, 300, 999, 360), at("shipping ¥120", 0, 400, 999, 460), at("spend 200 save 150", 0, 500, 999, 560), at("Buy now", 0, 900, 999, 960))
        assertEquals(Permit.Allowed, approved(order("99")).permits(Irreversible(IrrevAction.order, "Buy now"), noTotal, 2))
    }

    // fix 1 I1(c): the totals are only inside the scroll area with a coupon outside it: take the total closest to the button
    @Test fun totalInsideScrollWithCouponOutside() {
        val p = page(
            at("", 0, 0, 999, 800, scrollable = true),
            at("Total ¥10", 0, 100, 999, 160),
            at("Total ¥88", 0, 700, 999, 760),
            at("coupon -¥10", 0, 820, 999, 880),
            at("Submit order", 700, 900, 999, 960),
        )
        assertEquals(Permit.Allowed, approved(order("88")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2))
        assertTrue(approved(order("10")).permits(Irreversible(IrrevAction.order, "Submit order"), p, 2) is Permit.Mismatch)
    }
}