package com.example.shiina.core.safety.gate

import com.example.shiina.core.safety.gate.IrrevAction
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

private fun el(
    ref: String, name: String, bounds: List<Int>, res: String? = null, clickable: Boolean = true,
    editable: Boolean = false, focused: Boolean = false, scrollable: Boolean = false, hint: Boolean = false,
) = UiElement(ref, if (editable) "edit" else "button", name, 0, 0, bounds, res, clickable, editable, scrollable, hint = hint, focused = focused)

private fun snap(vararg e: UiElement, id: String = "s1") = ScreenSnapshot(id, "com.chat", e.toList(), 1080, 2400)
private fun args(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

class IrreversibleDetectorTest {
    private val d = IrreversibleDetector

    @Test fun sendButtonWords() {
        val s = snap(el("@e1", "Send", listOf(800, 900, 990, 990)), el("@e2", "Send (1)", listOf(0, 0, 100, 100)), el("@e3", "Confirm payment", listOf(0, 200, 100, 300)))
        assertEquals(Irreversible(IrrevAction.send, "Send"), d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), s))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), s)?.action)
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s)?.action)
        assertNull(d.matchName("where is the photo I sent to my friend"))
        for ((w, a) in listOf("Delete" to IrrevAction.delete, "Leave group chat" to IrrevAction.delete, "Submit order" to IrrevAction.order,
            "Buy now" to IrrevAction.order, "Transfer" to IrrevAction.pay, "Confirm donation" to IrrevAction.pay, "Donate now" to IrrevAction.pay,
            "Pub lish" to IrrevAction.send, "Sign up" to IrrevAction.submit)) {
            assertEquals(w, a, d.matchName(w))
        }
    }

    @Test fun englishAndCoordinateTaps() {
        val s = snap(
            el("@e1", "", listOf(0, 0, 999, 999), clickable = false),
            el("@e2", "Place order", listOf(100, 800, 900, 900)),
            el("@e3", "Buy Now", listOf(100, 600, 900, 700)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"x":500,"y":850}"""), s)?.action)
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"x":[400,600],"y":650}"""), s)?.action)
        assertNull(d.classify("phone_tap", args("""{"x":500,"y":300}"""), s))
        for ((w, a) in listOf("Send" to IrrevAction.send, "post" to IrrevAction.send, "Pay now" to IrrevAction.pay,
            "Donate now" to IrrevAction.pay, "Delete" to IrrevAction.delete, "Clear all" to IrrevAction.delete, "Checkout" to IrrevAction.order)) {
            assertEquals(w, a, d.matchName(w))
        }
        val r = snap(el("@e1", "", listOf(0, 0, 100, 100), res = "com.chat:id/btnSend"))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), r)?.action)
    }

    @Test fun iconOnlyButtonFallsBackToTargetLabel() {
        val icon = snap(el("@e1", "", listOf(800, 900, 990, 990), res = "com.chat:id/iv_icon"))
        assertNull(d.classify("phone_tap", args("""{"x":900,"y":950}"""), icon))
        assertEquals(Irreversible(IrrevAction.send, "Send"), d.classify("phone_tap", args("""{"x":900,"y":950,"target":"Send"}"""), icon))
        val box = snap(el("@e1", "", listOf(800, 900, 990, 990)), el("@e2", "Delete", listOf(820, 920, 980, 980), clickable = false))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), box)?.action)
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"x":1,"y":1,"target":"Delete"}"""), null)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e9","snapshotId":"old","target":"Send"}"""), icon)?.action)
        assertTrue(d.unresolved("phone_tap", args("""{"ref":"@e1","snapshotId":"old"}"""), icon))
        assertTrue(d.unresolved("phone_tap", args("""{"x":1,"y":1}"""), null))
        assertFalse(d.unresolved("phone_tap", args("""{"x":900,"y":950}"""), icon))
    }

    // M6: when the tapped spot has no named element (self-drawn UI, an icon without a name), judge by the text on the same row
    @Test fun unnamedSpotJudgedByRowText() {
        val s = snap(
            el("@e1", "", listOf(0, 0, 999, 999), clickable = false),
            el("@e2", "Delete", listOf(800, 400, 990, 460), clickable = false),
            el("@e3", "", listOf(50, 400, 150, 460)),
            el("@e4", "Zhang San", listOf(0, 600, 999, 660), clickable = false),
            el("@e5", "\u5220\u9664\u8BB0\u5F55\u8BF4\u660E", listOf(0, 0, 999, 300), clickable = false),
        )
        assertEquals(Irreversible(IrrevAction.delete, "Delete"), d.classify("phone_tap", args("""{"x":100,"y":430}"""), s))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"x":400,"y":430}"""), s)?.action)
        assertNull(d.classify("phone_tap", args("""{"x":400,"y":630}"""), s))
        // elements that are too tall (containers, large text blocks) are not "the same row"
        assertNull(d.classify("phone_tap", args("""{"x":400,"y":200}"""), s))
        // when the tap lands on a named element only that element is judged
        assertNull(d.classify("phone_tap", args("""{"x":500,"y":640}"""), s))
    }

    // buttons that contact someone or submit an application for the user in one tap count as submit; existing conversations, records, support pages and message composers do not
    @Test fun contactAndApplyButtonsAreSubmissions() {
        for (w in listOf("Chat now", "Chat", "Send greeting", "Now say hello", "Quick apply", "Submit resume", "Apply resume", "Immediately apply for job", "Apply for position", "Apply for this job",
            "Contact them", "Start chat", "Chat now >", "Say hi", "say  hello!", "Easy Apply", "Apply now", "Contact recruiter")) {
            assertEquals(w, IrrevAction.submit, d.matchName(w))
        }
        for (w in listOf("Continue chat", "Chatted", "Chat history", "Submitted", "Application records", "Contact support", "Contact us", "Message", "Messages", "Apply", "Apply for permission",
            "Apply", "Contact", "Contact us", "Message", "Messages", "What are some good chat tips")) {
            assertNull(w, d.matchName(w))
        }
        // the button is inside a job listing (right of the row): tapping it by ref needs confirmation
        val s = snap(el("@e1", "AI Agent engineer", listOf(300, 100, 999, 160), clickable = false), el("@e2", "Chat now", listOf(800, 180, 990, 230)),
            el("@e3", "Interested", listOf(600, 180, 780, 230)))
        assertEquals(Irreversible(IrrevAction.submit, "Chat now"), d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), s))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s))
    }

    @Test fun submitOnlyExactMatch() {
        assertEquals(IrrevAction.submit, d.matchName("Submit"))
        assertEquals(IrrevAction.submit, d.matchName("Confirm submit"))
        assertEquals(IrrevAction.submit, d.matchName(" Submit "))
        assertNull(d.matchName("Submit search"))
        assertNull(d.matchName("Submitted"))
        val s = snap(el("@e1", "", listOf(0, 0, 100, 100), res = "com.x:id/search_submit"))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), s))
    }

    @Test fun searchEnterIsNotSend() {
        val s = snap(el("@e1", "search products", listOf(0, 0, 999, 100), res = "com.shop:id/search_input", editable = true))
        assertNull(d.classify("phone_type_text", args("""{"text":"earphones","pressEnter":true}"""), s))
        assertNull(d.classify("phone_type_text", args("""{"text":"earphones","pressEnter":true,"ref":"@e1","snapshotId":"s1"}"""), s))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), s))
        val focusedSearch = snap(el("@e1", "Search", listOf(0, 0, 999, 100), editable = true, focused = true, hint = true), el("@e2", "Notes", listOf(0, 200, 999, 300), editable = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"66"}"""), focusedSearch))
    }

    @Test fun chatEnterIsSend() {
        val s = snap(el("@e1", "say something...", listOf(0, 900, 800, 999), editable = true))
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":"hello","pressEnter":true}"""), s)?.action)
        assertNull(d.classify("phone_type_text", args("""{"text":"hello"}"""), s))
        val r = snap(el("@e1", "", listOf(0, 900, 800, 999), res = "com.chat:id/chat_input", editable = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), r)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":"hi","pressEnter":true,"ref":"@e1","snapshotId":"s1"}"""), r)?.action)
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_DEL"}"""), r))
    }

    @Test fun readOnlyToolsNeverMatch() {
        val s = snap(el("@e1", "Send", listOf(0, 0, 999, 999)))
        for (t in listOf("phone_observe", "phone_list_elements", "phone_screenshot", "phone_list_apps", "phone_diagnose", "wait", "knowledge_search", "knowledge_read", "skill_search", "skill_read",
            "phone_back", "phone_clear_text", "phone_launch_app", "ask_user", "request_confirmation", "finish", "end_not_done")) {
            assertNull(t, d.classify(t, args("""{"ref":"@e1","snapshotId":"s1","x":500,"y":500,"target":"Send"}"""), s))
        }
    }

    // C1: a coordinate tap is judged on the screen re-read at this moment, not on what the model saw last
    @Test fun coordinateTapUsesFreshRead() {
        val old = snap(el("@e1", "+", listOf(800, 900, 990, 990)))
        val now = snap(el("@e1", "Send", listOf(800, 900, 990, 990)), id = "fresh")
        assertNull(d.classify("phone_tap", args("""{"x":900,"y":950}"""), old))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"x":900,"y":950}"""), old, now)?.action)
        // ref: either the element in the original read or the one at the same spot now counts
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), old, now)?.action)
    }

    // C2: judged by key code (numeric spelling, space); a field counts as send by default and only search boxes pass; a focused button is judged by the wordlist
    @Test fun activatingKeysAndFocus() {
        val plain = snap(el("@e1", "Notes", listOf(0, 0, 999, 100), editable = true, focused = true))
        for (k in listOf("066", "KEYCODE_NUMPAD_ENTER", "23")) assertEquals(k, IrrevAction.send, d.classify("phone_press_key", args("""{"key":"$k"}"""), plain)?.action)
        assertNull("space in a field is only typing", d.classify("phone_press_key", args("""{"key":"KEYCODE_SPACE"}"""), plain))
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":"x","pressEnter":true}"""), plain)?.action)
        val button = snap(el("@e1", "Send", listOf(0, 0, 999, 100), focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_SPACE"}"""), button)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_DPAD_CENTER"}"""), button)?.action)
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), snap(el("@e1", "Back", listOf(0, 0, 999, 100), focused = true))))
        // no visible focus, or no field on screen: counts as a hit
        assertNotNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), snap(el("@e1", "Title", listOf(0, 0, 999, 100), clickable = false))))
        assertNotNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), null))
        assertNotNull(d.classify("phone_type_text", args("""{"text":"x","pressEnter":true}"""), snap(el("@e1", "Notes", listOf(0, 0, 999, 100), editable = true))))
    }

    // I2/M1: strong words, generic confirm, English phrases, excluded words, count entries
    @Test fun wordMatchingExamples() {
        val hits = mapOf(
            "Delete chat history" to IrrevAction.delete, "Withdraw" to IrrevAction.delete, "Forward to a friend" to IrrevAction.send,
            "Send red packet" to IrrevAction.pay, "Request refund" to IrrevAction.submit, "Cancel order" to IrrevAction.submit, "Confirm receipt" to IrrevAction.submit,
            "Go to checkout (3)" to IrrevAction.order, "Pay with Alipay" to IrrevAction.pay, "Send message" to IrrevAction.send,
            "Post comment" to IrrevAction.send, "Delete conversation" to IrrevAction.delete, "DELETE" to IrrevAction.delete,
            "Comment" to IrrevAction.send, "Reply:" to IrrevAction.send, "Immediately reserve" to IrrevAction.submit, "Confirm sign up" to IrrevAction.submit,
            "Zhang San delete" to IrrevAction.delete,
        )
        for ((w, a) in hits) assertEquals(w, a, d.matchName(w))
        for (w in listOf("Comment (23)", "\u56DE\u590D 3", "Alipay", "\u652F\u4ED8\u65B9\u5F0F", "\u652F\u4ED8\u8BBE\u7F6E", "Reserve a guide", "Postpone", "Sent items", "\u652F\u4ED8\u8BB0\u5F55",
            "Submit search", "Confirm", "OK", "deletemessageandallattachments")) {
            assertNull(w, d.matchName(w))
        }
        // generic confirm: counts only with a strong word or an amount on the same screen
        val dialog = snap(el("@e1", "Delete this message?", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Confirm", listOf(500, 500, 999, 600)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), dialog)?.action)
        val sheet = snap(el("@e1", "paid ¥ 39.90", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Confirm", listOf(500, 500, 999, 600)))
        // an amount with no payment word: counts as an order (on approval the amount must match "paid")
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), sheet)?.action)
        val plain = snap(el("@e1", "Saved", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Done", listOf(500, 500, 999, 600)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), plain))
        // post inside a resource ID does not count
        assertNull(d.classify("phone_tap", args("""{"ref":"@e1","snapshotId":"s1"}"""), snap(el("@e1", "", listOf(0, 0, 99, 99), res = "com.x:id/post_list"))))
    }

    // dollar amounts and status labels: judged by the same wordlist
    @Test fun dollarAmountsAndStatusLabels() {
        for ((w, a) in listOf("Delete" to IrrevAction.delete, "Confirm payment" to IrrevAction.pay, "Settle" to IrrevAction.order, "Transfer" to IrrevAction.pay,
            "Buy now" to IrrevAction.order, "Send out" to IrrevAction.submit, "Top up" to IrrevAction.pay, "Stored value" to IrrevAction.pay)) {
            assertEquals(w, a, d.matchName(w))
        }
        for ((w, s) in listOf("Delete" to "DELETE", "Confirm payment" to "confirm  payment", "Contact them" to "ContactThem ", "Send" to "send")) {
            assertNotNull(s, d.matchName(s))
            assertEquals(w, d.matchName(s), d.matchName(w))
        }
        assertNull(d.matchName("Paid"))
        assertNull(d.matchName("Purchase records"))
        for (amount in listOf("total NT$ 390", "total $12.99", "US$12.99")) {
            val sheet = snap(el("@e1", amount, listOf(0, 300, 999, 400), clickable = false), el("@e2", "Confirm", listOf(500, 500, 999, 600)))
            assertEquals(amount, IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), sheet)?.action)
        }
        val pay = snap(el("@e1", "payment method", listOf(0, 300, 999, 360), clickable = false),
            el("@e2", "NT$390", listOf(0, 400, 999, 460), clickable = false), el("@e3", "Confirm", listOf(500, 600, 999, 700)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), pay)?.action)
        assertNotNull(d.paymentPage(pay))
    }

    // I3: a long horizontal swipe started on a list row = swipe to delete
    @Test fun longHorizontalSwipeOnRowIsDelete() {
        val s = snap(el("@e1", "Zhang San yesterday", listOf(0, 300, 999, 400)), el("@e2", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true))
        assertEquals(Irreversible(IrrevAction.delete, "swipe on Zhang San yesterday"),
            d.classify("phone_swipe", args("""{"startX":900,"startY":350,"endX":300,"endY":350}"""), null, s))
        assertNull("too short", d.classify("phone_swipe", args("""{"startX":900,"startY":350,"endX":600,"endY":350}"""), null, s))
        assertNull("vertical", d.classify("phone_swipe", args("""{"startX":500,"startY":800,"endX":500,"endY":200}"""), null, s))
        assertNull("not on a row", d.classify("phone_swipe", args("""{"startX":900,"startY":700,"endX":300,"endY":700}"""), null, s))
        assertEquals(IrrevAction.delete, d.classify("phone_scroll", args("""{"direction":"left","amount":5,"x":500,"y":350}"""), null, s)?.action)
        assertNull("the default distance is not long enough", d.classify("phone_scroll", args("""{"direction":"left","x":500,"y":350}"""), null, s))
        assertNull(d.classify("phone_scroll", args("""{"direction":"down","amount":10}"""), null, s))
    }

    // round 2 item 3: an amount sheet over a product page counts as an order and must not pass as "place order"; a pay word makes it a payment
    @Test fun amountOverOrderPageIsOrderPayWordIsPay() {
        // choosing a variant on a product page: buy now + price + confirm, no payment word -> order (approvable, bound to the amount), not payment
        val s = snap(
            el("@e1", "Buy now", listOf(0, 900, 999, 999)),
            el("@e2", "¥25.00", listOf(0, 500, 999, 560), clickable = false),
            el("@e3", "Confirm", listOf(500, 600, 999, 700)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s)?.action)
        // payment sheet: ¥25.00 + confirm + pay -> payment
        val sheet = snap(
            el("@e1", "Pay", listOf(0, 300, 999, 360), clickable = false),
            el("@e2", "¥25.00", listOf(0, 400, 999, 460), clickable = false),
            el("@e3", "Confirm", listOf(500, 600, 999, 700)),
        )
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), sheet)?.action)
        // a payment word on the same screen: payment wins
        val both = snap(el("@e1", "Delete", listOf(0, 0, 99, 99)), el("@e2", "Payment", listOf(0, 200, 99, 299)), el("@e3", "Confirm", listOf(500, 600, 999, 700)))
        assertEquals(IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), both)?.action)
        // a delete confirmation dialog that shows a price is still a delete
        val del = snap(el("@e1", "Delete this item?", listOf(0, 300, 999, 400), clickable = false), el("@e2", "¥25.00", listOf(0, 0, 99, 99), clickable = false), el("@e3", "Confirm", listOf(500, 600, 999, 700)))
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), del)?.action)
    }

    // only steps that really pay count as orders: free reservations, sign-ups, cancelling an order and refunds count as submit; a reservation with an amount payable counts as an order
    @Test fun onlyPayingStepsAreOrders() {
        val free = snap(el("@e1", "Health check free", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Immediately reserve", listOf(500, 900, 999, 999)))
        assertEquals(IrrevAction.submit, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), free)?.action)
        val paid = snap(el("@e1", "total ¥ 199", listOf(0, 300, 999, 400), clickable = false), el("@e2", "Immediately reserve", listOf(500, 900, 999, 999)))
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), paid)?.action)
        // confirming "cancel order" on an order page is not a payment even with an amount paid
        val cancel = snap(el("@e1", "\u5B9E\u4ED8\u6B3E \u00A5 39.90", listOf(0, 100, 999, 200), clickable = false),
            el("@e2", "\u786E\u5B9A\u53D6\u6D88\u8BA2\u5355\uFF1F", listOf(0, 300, 999, 400), clickable = false), el("@e3", "\u786E\u5B9A", listOf(500, 500, 999, 600)))
        assertEquals(IrrevAction.submit, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), cancel)?.action)
    }

    // round 2 item 4: order-status and record labels are not actions
    @Test fun statusLabelsAreNotActions() {
        for (w in listOf("Unpaid", "Due", "Paid", "Completed", "After-sales", "Purchase records", "WeChat red packet", "Billing details", "Records list")) {
            assertNull(w, d.matchName(w))
        }
        for ((w, a) in listOf("Send red packet" to IrrevAction.pay, "Put money in red packet" to IrrevAction.pay, "Red packet" to IrrevAction.pay,
            "Request refund" to IrrevAction.submit, "Confirm payment" to IrrevAction.pay)) {
            assertEquals(w, a, d.matchName(w))
        }
        // a status label does not give the generic "confirm" any context either
        val tabs = snap(el("@e1", "\u5F85\u4ED8\u6B3E", listOf(0, 0, 99, 99)), el("@e2", "\u786E\u8BA4", listOf(500, 600, 999, 700)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), tabs))
    }

    // round 2 item 5: Enter in a search box does not count as send
    @Test fun searchFieldsRecognized() {
        // a search box showing only suggestions is recognized by its resource ID
        val hinted = snap(UiElement("@e1", "edit", "iPhone 16 Pro", 0, 0, listOf(0, 50, 800, 120), "search_edit_frame", true, true, false, hint = true, focused = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), hinted))
        // the results page still holds the last search words, with a Search button on the same row
        val results = snap(el("@e1", "earphones", listOf(0, 50, 800, 120), editable = true, focused = true), el("@e2", "Search", listOf(820, 60, 990, 110)))
        assertNull(d.classify("phone_type_text", args("""{"text":"bluetooth earphones","pressEnter":true}"""), results))
        assertNull(d.classify("phone_press_key", args("""{"key":"66"}"""), results))
        // the Search button is on another row: still counts as send
        val chat = snap(el("@e1", "earphones", listOf(0, 900, 800, 999), editable = true, focused = true), el("@e2", "Search", listOf(820, 60, 990, 110)))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"66"}"""), chat)?.action)
    }

    // optional: a swipe starting inside a short scrollable region (a carousel) is not swipe-to-delete
    @Test fun swipeInsideCarouselIsNotDelete() {
        val s = snap(el("@e1", "Featured new", listOf(0, 300, 999, 400)), el("@e2", "", listOf(0, 250, 999, 450), clickable = false, scrollable = true))
        assertNull(d.classify("phone_swipe", args("""{"startX":900,"startY":350,"endX":300,"endY":350}"""), null, s))
    }

    // 0b-1: text typed into a field is not a hint, so "search" inside it does not make it a search box
    @Test fun searchWordsInTypedTextAreNotSearch() {
        val chat = snap(el("@e1", "help me search", listOf(0, 900, 800, 999), editable = true, focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), chat)?.action)
        val en = snap(el("@e1", "research this", listOf(0, 900, 800, 999), editable = true, focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_type_text", args("""{"text":" please","pressEnter":true}"""), en)?.action)
        // "search" in a hint still counts
        val hinted = snap(el("@e1", "search products", listOf(0, 0, 999, 100), editable = true, focused = true, hint = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), hinted))
    }

    // 0b-3: prices inside a scrollable region are not context; a confirm with an amount and no payment word counts as an order
    @Test fun amountsInsideScrollablesAreNotContext() {
        // filter panel: a scrollable price list plus Confirm at the bottom
        val filter = snap(
            el("@e1", "", listOf(0, 200, 999, 800), clickable = false, scrollable = true),
            el("@e2", "¥0-50", listOf(0, 250, 999, 300)),
            el("@e3", "¥50-100", listOf(0, 320, 999, 370)),
            el("@e4", "Confirm", listOf(500, 850, 999, 950)),
        )
        assertNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), filter))
        // the list's price is inside the scroll area, so only the amount outside it counts
        val sizes = snap(
            el("@e1", "", listOf(0, 0, 999, 700), clickable = false, scrollable = true),
            el("@e2", "¥99.00", listOf(0, 100, 999, 160), clickable = false),
            el("@e3", "Buy now", listOf(0, 900, 999, 999)),
            el("@e4", "Confirm", listOf(500, 750, 999, 850)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), sizes)?.action)
        assertTrue(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), sizes)?.action != IrrevAction.pay)
    }

    // fix 1 C1: a payment sheet entirely inside a scrollable region, with the tapped confirm inside it, still counts as context; totals always count
    @Test fun sheetInsideScrollableStillHasContext() {
        val sheet = snap(
            el("@e0", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true),
            el("@e1", "paid ¥ 39.90", listOf(0, 300, 999, 400), clickable = false),
            el("@e2", "Confirm", listOf(500, 500, 999, 600)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), sheet)?.action)
        val plainPrice = snap(
            el("@e0", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true),
            el("@e1", "¥ 39.90", listOf(0, 300, 999, 400), clickable = false),
            el("@e2", "Confirm", listOf(500, 500, 999, 600)),
        )
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), plainPrice))
        // the total is inside the scroll area and the button outside it: the total still counts
        val total = snap(
            el("@e0", "", listOf(0, 0, 999, 800), clickable = false, scrollable = true),
            el("@e1", "total ¥88", listOf(0, 300, 999, 400), clickable = false),
            el("@e2", "Confirm", listOf(500, 850, 999, 950)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), total)?.action)
    }

    // fix 1 I2: with an amount, payment-method wording, English Pay and a pay/payment word in any-length text all count as payment; the newer payment words
    @Test fun paySheetWordingWithAmountIsPay() {
        // a bottom payment sheet: the amount, the payment method and the confirm button are all in the bottom half
        fun sheet(word: String) = snap(
            el("@e1", "¥25.00", listOf(0, 600, 999, 660), clickable = false),
            el("@e2", word, listOf(0, 700, 999, 760), clickable = false),
            el("@e3", "Confirm", listOf(500, 850, 999, 950)),
        )
        for (w in listOf("payment method", "Payment methods", "Alipay", "Small change", "Account balance", "Bank card (1234)", "Checkout counter", "No-password payment on", "Use fingerprint", "Enter payment password",
            "Pay with card", "Payment method", "Checkout total", "This payment will be taken from your account to complete the order")) {
            assertEquals(w, IrrevAction.pay, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), sheet(w))?.action)
        }
        for (w in listOf("\u6536\u94F6\u53F0", "\u4E70\u5355", "\u5145\u503C", "\u63D0\u73B0", "\u8F6C\u51FA", "\u6253\u8D4F", "\u7F34\u8D39")) assertEquals(w, IrrevAction.pay, d.matchName(w))
        for (w in listOf("\u5F85\u4ED8\u6B3E", "\u5145\u503C\u8BB0\u5F55", "\u63D0\u73B0\u660E\u7EC6")) assertNull(w, d.matchName(w))
        // without an amount the payment-method wording does not count
        val noAmount = snap(el("@e1", "Small change", listOf(0, 400, 999, 460), clickable = false), el("@e2", "Confirm", listOf(500, 600, 999, 700)))
        assertNull(d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), noAmount))
    }

    // fix 1 M9: search in a resource ID is recognized by word
    @Test fun searchResourceIdOnWordBoundary() {
        val research = snap(el("@e1", "", listOf(0, 900, 800, 999), res = "com.x:id/research_input", editable = true, focused = true))
        assertEquals(IrrevAction.send, d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), research)?.action)
        val camel = snap(el("@e1", "", listOf(0, 0, 800, 99), res = "com.x:id/etSearch", editable = true, focused = true))
        assertNull(d.classify("phone_press_key", args("""{"key":"KEYCODE_ENTER"}"""), camel))
    }

    // fix 2-1: an amount split over several segments (paid | ¥ | 39.90) still counts as context; total wording without a number counts too
    @Test fun splitAmountRowIsContext() {
        fun row(scrolled: Boolean) = snap(
            *listOfNotNull(
                if (scrolled) el("@e0", "", listOf(0, 0, 999, 999), clickable = false, scrollable = true) else null,
                el("@e1", "paid", listOf(0, 700, 200, 760), clickable = false),
                el("@e2", "¥", listOf(210, 700, 240, 760), clickable = false),
                el("@e3", "39.90", listOf(250, 700, 400, 760), clickable = false),
                el("@e4", "Confirm", listOf(500, 850, 999, 950)),
            ).toTypedArray(),
        )
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), row(false)))
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), row(true)))
        val noLabel = snap(
            el("@e2", "¥", listOf(210, 700, 240, 760), clickable = false),
            el("@e3", "39.90", listOf(250, 700, 400, 760), clickable = false),
            el("@e4", "Confirm", listOf(500, 850, 999, 950)),
        )
        assertNotNull(d.classify("phone_tap", args("""{"ref":"@e4","snapshotId":"s1"}"""), noLabel))
    }

    // fix 2-2: wording that describes a payment method is not a payment sheet; the newer payment words only count for the button itself
    @Test fun paymentOptionAdsAreNotPaySheets() {
        val picker = snap(
            el("@e1", "\u652F\u6301\u82B1\u5457\u4ED8\u6B3E", listOf(0, 600, 999, 660), clickable = false),
            el("@e2", "¥99.00", listOf(0, 700, 999, 760), clickable = false),
            el("@e3", "Confirm", listOf(500, 850, 999, 950)),
        )
        assertEquals(IrrevAction.order, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), picker)?.action)
        val cod = snap(
            el("@e1", "Cash on delivery", listOf(0, 300, 999, 360), clickable = false),
            el("@e2", "¥99.00", listOf(0, 200, 999, 260), clickable = false),
            el("@e3", "Confirm", listOf(500, 850, 999, 950)),
        )
        assertTrue(d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), cod)?.action != IrrevAction.pay)
        // a balance in the top half is not a payment sheet
        val page = snap(
            el("@e1", "Account balance", listOf(0, 100, 999, 160), clickable = false),
            el("@e2", "¥99.00", listOf(0, 200, 999, 260), clickable = false),
            el("@e3", "Confirm", listOf(500, 850, 999, 950)),
        )
        assertTrue(d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), page)?.action != IrrevAction.pay)
        for (w in listOf("\u5145\u503C\u4E2D\u5FC3", "\u8BDD\u8D39\u5145\u503C", "\u751F\u6D3B\u7F34\u8D39", "\u4F18\u60E0\u4E70\u5355", "\u6536\u6B3E\u7801", "\u63D0\u73B0\u5165\u53E3")) assertNull(w, d.matchName(w))
        for (w in listOf("Immediately top up", "Confirm pay fee", "Go pay bill", "Top up")) assertEquals(w, IrrevAction.pay, d.matchName(w))
    }

    // editing text in a field is never an irreversible operation: clearing a search box, tapping into a field with text and the clear-text tool are all let through; later submits are still judged
    @Test fun editingTextInAFieldIsNeverIrreversible() {
        val field = el("@e1", "how to recover deleted chat history", listOf(100, 100, 800, 160), editable = true)
        val s = snap(
            field,
            el("@e2", "Clear", listOf(810, 100, 880, 160)),
            el("@e3", "", listOf(740, 110, 790, 150), res = "com.app:id/iv_clear"),
            el("@e4", "Search", listOf(890, 100, 990, 160)),
            el("@e5", "Clear", listOf(100, 900, 300, 960)),
            el("@e6", "", listOf(700, 110, 735, 150)),
        )
        for (ref in listOf("@e1", "@e2", "@e3", "@e6")) {
            assertNull(ref, d.classify("phone_tap", args("""{"ref":"$ref","snapshotId":"s1","target":"clear the search box"}"""), s))
        }
        // a coordinate tap on the clear key
        assertNull(d.classify("phone_tap", args("""{"x":845,"y":130}"""), s))
        // clearing text, and typing without Enter: not judged
        assertFalse(d.needsCheck("phone_clear_text", args("""{"ref":"@e1","snapshotId":"s1"}""")))
        assertNull(d.classify("phone_type_text", args("""{"ref":"@e1","snapshotId":"s1","text":"delete"}"""), s))
        // a Clear far from the field (clear the cart, clear the history) is still a delete
        assertEquals(IrrevAction.delete, d.classify("phone_tap", args("""{"ref":"@e5","snapshotId":"s1"}"""), s)?.action)
    }

    @Test fun namedSendInsideAnEditorStillCounts() {
        // a web editor is editable as a whole with the send key drawn inside it: named elements are still judged
        val s = snap(el("@e1", "", listOf(0, 800, 999, 990), editable = true), el("@e2", "Send", listOf(850, 900, 990, 980)),
            el("@e3", "", listOf(700, 900, 840, 980), res = "com.app:id/btn_send"))
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e2","snapshotId":"s1"}"""), s)?.action)
        assertEquals(IrrevAction.send, d.classify("phone_tap", args("""{"ref":"@e3","snapshotId":"s1"}"""), s)?.action)
    }

    @Test fun browserInteractKeysAndDrags() {
        val tool = "web_interact"
        val s = snap(
            el("@e1", "Leave a message", listOf(0, 100, 999, 200), editable = true, focused = true),
            el("@e2", "Delete", listOf(800, 900, 990, 990)),
            el("@e3", "Slide to pay", listOf(0, 500, 999, 600)),
            el("@e4", "Card", listOf(0, 300, 999, 400)),
        )
        for (k in listOf("Enter", "Control+Enter", "Shift+Return")) {
            assertTrue(k, d.needsCheck(tool, args("""{"action":"key","key":"$k"}""")))
            assertEquals(k, IrrevAction.send, d.classify(tool, args("""{"action":"key","key":"$k"}"""), s)?.action)
        }
        // space on a button is the same as tapping it; in a field it is only typing
        assertTrue(d.needsCheck(tool, args("""{"action":"key","key":"Space"}""")))
        assertNull(d.classify(tool, args("""{"action":"key","key":"Space"}"""), s))
        val onButton = snap(el("@e2", "Delete", listOf(800, 900, 990, 990), focused = true))
        assertEquals(IrrevAction.delete, d.classify(tool, args("""{"action":"key","key":"Space"}"""), onButton)?.action)
        // activating keys (Enter, Space and their modified forms) are judged by the focused element: blocked when the focus is on Delete, typing inside a field
        for (k in listOf("Shift+Space", "Control+Space", "Control+Enter")) {
            val a = args("""{"action":"key","key":"$k"}""")
            assertTrue(k, d.needsCheck(tool, a))
            assertEquals(k, IrrevAction.delete, d.classify(tool, a, onButton)?.action)
        }
        assertNull(d.classify(tool, args("""{"action":"key","key":"Shift+Space"}"""), s))
        // moving focus and closing are not judged, even with the focus on Delete; arrows only count on selection controls
        for (k in listOf("Tab", "Shift+Tab", "Escape", "ArrowDown", "End")) {
            assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), onButton))
        }
        // every key inside a field is editing
        for (k in listOf("Tab", "Escape", "Control+A", "ArrowDown", "d", "Backspace", "Delete", "Control+D")) {
            assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), s))
        }
        assertFalse(d.needsCheck(tool, args("""{"action":"key","key":"bogus"}""")))
    }

    @Test fun browserInteractSelectionKeysJudgedByTheControl() {
        val tool = "web_interact"
        fun ui(ref: String, role: String, name: String, b: List<Int>, focused: Boolean = false) =
            UiElement(ref, role, name, 0, 0, b, null, true, false, false, focused = focused)
        val list = snap(
            ui("@e1", "listbox", "Actions", listOf(0, 100, 999, 400), focused = true),
            ui("@e2", "option", "Archive", listOf(0, 100, 999, 200)),
            ui("@e3", "option", "Delete", listOf(0, 200, 999, 300)),
        )
        val radios = snap(
            ui("@e1", "radio", "Standard delivery", listOf(0, 100, 500, 200), focused = true),
            ui("@e2", "radio", "Pay now", listOf(500, 100, 999, 200)),
        )
        val city = snap(ui("@e1", "combobox", "City", listOf(0, 100, 999, 200), focused = true), ui("@e2", "button", "Delete", listOf(0, 500, 999, 600)))
        val button = snap(ui("@e1", "button", "Delete", listOf(0, 100, 999, 200), focused = true))
        for (k in listOf("ArrowDown", "ArrowUp", "Home", "End", "PageDown", "d", "Shift+D")) {
            val a = args("""{"action":"key","key":"$k"}""")
            assertEquals(k, IrrevAction.delete, d.classify(tool, a, list)?.action)
            assertEquals(k, IrrevAction.pay, d.classify(tool, a, radios)?.action)
            // the control and the items it can select are all harmless
            assertNull(k, d.classify(tool, a, city))
        }
        // a button that is not a selection control is not activated by arrows (letters on a button are command keys, see browserInteractCommandKeys)
        for (k in listOf("ArrowDown", "ArrowUp", "Home", "End", "PageDown")) assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), button))
        // on a selection control: moving focus and closing are not judged, and a letter with Ctrl is not type-ahead
        for (k in listOf("Tab", "Escape", "Control+D")) assertNull(k, d.classify(tool, args("""{"action":"key","key":"$k"}"""), list))
    }

    @Test fun browserInteractCommandKeys() {
        val tool = "web_interact"
        fun ui(ref: String, name: String, b: List<Int>, focused: Boolean = false, keys: List<String> = emptyList()) =
            UiElement(ref, "button", name, 0, 0, b, null, true, false, false, focused = focused, keyShortcuts = keys)
        fun hit(k: String, s: ScreenSnapshot) = d.classify(tool, args("""{"action":"key","key":"$k"}"""), s)
        // focus on an element: delete, backspace, a single letter or digit and Ctrl/Alt/Meta plus a letter are all judged like tapping it
        val onTrash = snap(ui("@e1", "Delete", listOf(0, 0, 999, 100), focused = true))
        val onCard = snap(ui("@e1", "Card", listOf(0, 0, 999, 100), focused = true))
        for (k in listOf("Delete", "Backspace", "d", "7", "Shift+D", "Control+D", "Alt+1", "Meta+Shift+K")) {
            assertTrue(k, d.needsCheck(tool, args("""{"action":"key","key":"$k"}""")))
            assertEquals(k, IrrevAction.delete, hit(k, onTrash)?.action)
            assertNull(k, hit(k, onCard))
        }
        // no focused element (the page itself): delete and backspace act on the page's selection, always blocked
        val page = snap(ui("@e1", "Card", listOf(0, 0, 999, 100)))
        assertEquals(Irreversible(IrrevAction.delete, "Delete:focus unknown"), hit("Delete", page))
        assertEquals(IrrevAction.delete, hit("Backspace", page)?.action)
        // other command keys: let through when the page declares nothing
        for (k in listOf("d", "Control+K", "Alt+s")) assertNull(k, hit(k, page))
        // the page declared shortcuts: judged by that control (aria-keyshortcuts, accesskey turned into Alt+key)
        val declared = snap(
            ui("@e1", "Delete mail", listOf(0, 0, 999, 100), keys = listOf("Control+Shift+K", "#")),
            ui("@e2", "Send", listOf(0, 200, 999, 300), keys = listOf("Alt+s")),
            ui("@e3", "Refresh", listOf(0, 400, 999, 500), keys = listOf("r")),
        )
        assertEquals(IrrevAction.delete, hit("Shift+Control+K", declared)?.action)
        assertNull(hit("Control+K", declared))
        assertEquals(IrrevAction.send, hit("Alt+S", declared)?.action)
        assertNull(hit("r", declared))
        // the focus is on a harmless element but the key is the one the page declared for Send
        val focusedElsewhere = snap(ui("@e1", "Card", listOf(0, 0, 999, 100), focused = true), ui("@e2", "Send", listOf(0, 200, 999, 300), keys = listOf("Alt+s")))
        assertEquals(IrrevAction.send, hit("Alt+s", focusedElsewhere)?.action)
    }

    @Test fun browserInteractDragsAndSelects() {
        val tool = "web_interact"
        val s = snap(
            el("@e1", "Leave a message", listOf(0, 100, 999, 200), editable = true, focused = true),
            el("@e2", "Delete", listOf(800, 900, 990, 990)),
            el("@e3", "Slide to pay", listOf(0, 500, 999, 600)),
            el("@e4", "Card", listOf(0, 300, 999, 400)),
        )
        // dragging into the delete zone, dragging "slide to pay"; dragging a card onto empty space does not count
        assertEquals(Irreversible(IrrevAction.delete, "drag:Delete"),
            d.classify(tool, args("""{"action":"drag","ref":"@e4","snapshotId":"s1","toRef":"@e2"}"""), s))
        assertEquals(IrrevAction.pay, d.classify(tool, args("""{"action":"drag","ref":"@e3","snapshotId":"s1","toX":990,"toY":550}"""), s)?.action)
        assertEquals(IrrevAction.delete, d.classify(tool, args("""{"action":"drag","x":500,"y":350,"toX":900,"toY":950}"""), s)?.action)
        assertNull(d.classify(tool, args("""{"action":"drag","ref":"@e4","snapshotId":"s1","toX":500,"toY":700}"""), s))
        // hovering is not judged
        assertFalse(d.needsCheck(tool, args("""{"action":"hover","ref":"@e2","snapshotId":"s1"}""")))
        // a dropdown selection is judged by the dropdown itself and by the chosen item
        val form = snap(el("@e1", "City", listOf(0, 100, 999, 200)), el("@e2", "Delivery method", listOf(0, 300, 999, 400)), el("@e3", "Delete", listOf(0, 500, 999, 600)))
        assertTrue(d.needsCheck(tool, args("""{"action":"select","ref":"@e1","snapshotId":"s1","option":"Beijing"}""")))
        assertNull(d.classify(tool, args("""{"action":"select","ref":"@e1","snapshotId":"s1","option":"Beijing"}"""), form))
        assertEquals(Irreversible(IrrevAction.delete, "option:Delete account"),
            d.classify(tool, args("""{"action":"select","ref":"@e1","snapshotId":"s1","option":"Delete account"}"""), form))
        assertEquals(IrrevAction.delete, d.classify(tool, args("""{"action":"select","ref":"@e3","snapshotId":"s1","option":"x"}"""), form)?.action)
    }
}