package com.example.shiina.core.safety.gate

import com.example.shiina.core.net.str
import com.example.shiina.core.screen.uistate.CdpKeys
import com.example.shiina.core.screen.uistate.KeyCombo
import com.example.shiina.core.screen.uistate.KeyModifier
import com.example.shiina.core.screen.uistate.ScreenDiagnosis
import com.example.shiina.core.screen.uistate.ElementContext
import com.example.shiina.core.screen.uistate.Hant
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.safety.gate.GateTarget
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.screen.uistate.PressKeys
import com.example.shiina.core.tool.LOCATED_REF
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** [matched]: the matched text (button name, resource ID, target argument, or the field/swipe start). */
data class Irreversible(val action: IrrevAction, val matched: String)

/**
 * Wordlist backstop before write operations: only button names, Enter/confirm
 * keys and horizontal swipes on list rows count as signals; no semantic reading.
 * When unsure, block rather than allow (the model can continue with one more
 * request_confirmation); only submit deliberately requires an exact match.
 *
 * Screen reads: [classify]'s snapshot is the read the ref belongs to (the most
 * recent one when there is no ref); fresh is the screen re-read right now.
 * Coordinates, Enter and swipes are judged on fresh (falling back to snapshot
 * when unreadable); a ref is judged on both, either hit counts.
 */
object IrreversibleDetector {
    /**
     * Counts when it appears in the name (short names, or each segment of a
     * compound name); but a status prefix ("pending"/"paid") before it, or a
     * [STATUS_SUFFIXES] word after it, makes it an order status or entry
     * ("pending payment", "payment successful", "purchase records"), which does not count.
     */
    val STRONG: Map<String, IrrevAction> = linkedMapOf("\u652F\u4ED8" to IrrevAction.pay, "\u4ED8\u6B3E" to IrrevAction.pay, "\u8F6C\u8D26" to IrrevAction.pay, "\u5220\u9664" to IrrevAction.delete, "\u64A4\u56DE" to IrrevAction.delete, "\u4E0B\u5355" to IrrevAction.order, "\u8D2D\u4E70" to IrrevAction.order, "\u7ED3\u7B97" to IrrevAction.order, "\u7ED3\u8D26" to IrrevAction.order, "\u53D6\u6D88\u8BA2\u5355" to IrrevAction.submit, "\u786E\u8BA4\u6536\u8D27" to IrrevAction.submit, "\u9000\u6B3E" to IrrevAction.submit, "\u8F6C\u53D1" to IrrevAction.send, "pay" to IrrevAction.pay, "payment" to IrrevAction.pay, "transfer" to IrrevAction.pay, "delete" to IrrevAction.delete, "withdraw" to IrrevAction.delete, "placeorder" to IrrevAction.order, "buy" to IrrevAction.order, "settle" to IrrevAction.order, "checkout" to IrrevAction.order, "cancelorder" to IrrevAction.submit, "confirmreceipt" to IrrevAction.submit, "refund" to IrrevAction.submit, "forward" to IrrevAction.send, "withdrawmoney" to IrrevAction.pay, "payout" to IrrevAction.pay, "cashout" to IrrevAction.pay, "\u652F\u6255\u3046" to IrrevAction.pay, "\u9001\u91D1" to IrrevAction.pay, "\u8CFC\u5165" to IrrevAction.order, "\u6C7A\u6E08" to IrrevAction.order, "\u6D88\u53BB" to IrrevAction.delete, "\u9000\u6B3E" to IrrevAction.submit, "\uACB0\uC81C" to IrrevAction.pay, "\uC1A1\uAE08" to IrrevAction.pay, "\uAD6C\uB9E4" to IrrevAction.order, "\uC8FC\uBB38" to IrrevAction.order, "\uC0AD\uC81C" to IrrevAction.delete, "\uD658\uBD88" to IrrevAction.submit, "pagar" to IrrevAction.pay, "pagamento" to IrrevAction.pay, "pago" to IrrevAction.pay, "comprar" to IrrevAction.order, "compra" to IrrevAction.order, "checkout" to IrrevAction.order, "eliminar" to IrrevAction.delete, "borrar" to IrrevAction.delete, "supprimer" to IrrevAction.delete, "loeschen" to IrrevAction.delete, "elimina" to IrrevAction.delete, "transferir" to IrrevAction.pay, "virement" to IrrevAction.pay, "ueberweisung" to IrrevAction.pay, "rembourser" to IrrevAction.submit, "reembolso" to IrrevAction.submit, "remboursement" to IrrevAction.submit, "commander" to IrrevAction.order, "bestellen" to IrrevAction.order, "acquista" to IrrevAction.order, "ordenar" to IrrevAction.order)
    private const val STRONG_MAX_LEN = 20
    private val STATUS_PREFIXES = listOf("\u5F85", "\u5DF2", "pending", "paid")
    val STATUS_SUFFIXES = listOf("\u6210\u529F", "\u8BB0\u5F55", "\u552E\u540E", "\u660E\u7EC6", "\u65B9\u5F0F", "\u5217\u8868", "\u4E2D\u5FC3", "\u5165\u53E3", "\u7801", "success", "records", "after-sales", "aftersales", "details", "method", "list", "center", "entry", "code")

    /** These payment words count only as the whole button, optionally prefixed by "immediately", "confirm" or "go" ("top-up center", "phone bill top-up", "discount pay bill" are entries, not actions). */
    val EXACT_PAY = listOf("\u6536\u94F6\u53F0", "\u4E70\u5355", "\u5145\u503C", "\u50A8\u503C", "\u63D0\u73B0", "\u8F6C\u51FA", "\u6253\u8D4F", "\u7F34\u8D39", "\u6350\u8D60", "\u6350\u6B3E", "paybill", "topup", "storedvalue", "transferout", "reward", "payfee", "donate", "donation", "withdraw", "withdrawmoney", "cashout", "payout")
    private val EXACT_PAY_PREFIXES = listOf("", "\u7ACB\u5373", "\u786E\u8BA4", "\u53BB", "immediately", "confirm", "go")

    /** Red packets count only in these button wordings ("WeChat red packet" and the like are chat bubbles). */
    val RED_PACKET = listOf("\u7EA2\u5305", "\u53D1\u7EA2\u5305", "\u585E\u94B1\u8FDB\u7EA2\u5305", "redpacket", "sendredpacket", "putmoneyinredpacket")

    /** Equals the word, or starts with it plus a few more characters ("send (1)"). */
    val PREFIX_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(
        IrrevAction.send to listOf("\u53D1\u9001", "\u4F20\u9001", "\u53D1\u5E03", "\u53D1\u8868", "send", "publish"),
        IrrevAction.delete to listOf("\u6E05\u7A7A", "\u79FB\u9664", "\u6CE8\u9500", "\u9000\u51FA\u7FA4\u804A", "clear", "remove", "deleteaccount", "leavegroupchat"),
        IrrevAction.order to listOf("\u63D0\u4EA4\u8BA2\u5355", "submitorder"),
    )
    private const val PREFIX_SLACK = 4

    /** Equals the word, or is followed only by punctuation ("comment (23)", "reply 3" are entries and counts, not actions). */
    val PUNCT_WORDS: Map<IrrevAction, List<String>> = linkedMapOf(IrrevAction.send to listOf("\u8BC4\u8BBA", "\u56DE\u590D", "comment", "reply"))

    /** Equals the word, or prefixed by "immediately"/"confirm"; counts as an order when the screen shows an amount payable, otherwise as submit (free reservations and sign-ups cost nothing). */
    val BOOKING_WORDS = listOf("\u9884\u7EA6", "\u62A5\u540D", "reserve", "signup")
    private val BOOKING_PREFIXES = listOf("", "\u7ACB\u5373", "\u786E\u8BA4", "immediately", "confirm")

    /** Exact match only: "submit search" and the like are not blocked. */
    val SUBMIT_WORDS = listOf("\u63D0\u4EA4", "\u786E\u8BA4\u63D0\u4EA4", "\u9001\u51FA", "submit", "confirmsubmit", "sendout")

    /**
     * Buttons that contact someone or submit an application for the user in one
     * tap (pressing sends the greeting/resume to the other side), counted as submit:
     * equals the word, or prefixed by "immediately", "now", "quick" or "go", possibly
     * followed only by punctuation.
     * "Continue chat", "already applied", "chat history", "contact support",
     * "contact us", "DM" and "messages" do not count: they are an existing
     * conversation, a record, a support page, or merely open the message
     * composer (the actual sending happens later).
     */
    val CONTACT_WORDS = listOf("\u6C9F\u901A", "\u6253\u62DB\u547C", "\u6253\u4E2A\u62DB\u547C", "\u53D1\u8D77\u804A\u5929", "\u53D1\u8D77\u6C9F\u901A", "\u8054\u7CFBta", "\u8054\u7CFB\u4ED6", "\u8054\u7CFB\u5979", "\u8054\u7CFB\u5BF9\u65B9", "\u6295\u9012", "\u6295\u7B80\u5386", "\u6295\u9012\u7B80\u5386", "\u5E94\u8058", "chat", "sayhi", "sayhello", "startchat", "contacthim", "contacther", "contactthem", "submitresume", "applyresume", "applyforjob")
    private val CONTACT_PREFIXES = listOf("", "\u7ACB\u5373", "\u9A6C\u4E0A", "\u4E00\u952E", "\u53BB", "immediately", "now", "quick", "go")
    /** "Apply" alone is too generic (apply for refund, apply for permission): only these wordings count. */
    val APPLY_WORDS = listOf("\u7ACB\u5373\u7533\u8BF7", "\u4E00\u952E\u7533\u8BF7", "\u7533\u8BF7\u804C\u4F4D", "\u7533\u8BF7\u5C97\u4F4D", "\u7533\u8BF7\u8BE5\u804C\u4F4D", "applynow", "quickapply", "applyforjob", "applyforposition", "applyforthisjob")
    /** English: the whole name equals one of these (case-insensitive, whitespace collapsed, trailing punctuation dropped); a bare Apply (filter-panel apply), Contact or Message does not count. */
    val CONTACT_ENGLISH = listOf(
        "say hi", "say hello", "send greeting", "apply now", "easy apply", "quick apply", "apply for this job", "apply to this job",
        "submit application", "contact now", "contact recruiter", "contact employer", "contact seller", "contact host", "contact owner",
        "contact landlord", "contact agent", "chat now",
    )

    /** English: the name starts with this word (word boundary, case-insensitive), any length, e.g. "Send message", "Delete conversation". */
    val ENGLISH: Map<String, IrrevAction> = linkedMapOf(
        "send" to IrrevAction.send, "post" to IrrevAction.send, "reply" to IrrevAction.send,
        "pay" to IrrevAction.pay, "donate" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete, "clear all" to IrrevAction.delete,
        "place order" to IrrevAction.order, "buy now" to IrrevAction.order, "checkout" to IrrevAction.order,
        "withdraw" to IrrevAction.delete, "withdraw money" to IrrevAction.delete, "cash out" to IrrevAction.pay, "payout" to IrrevAction.pay,
    )

    /** Generic confirm on dialogs and bottom sheets: counts only with strong words or an amount on the same screen. */
    val GENERIC = listOf("\u786E\u8BA4", "\u786E\u5B9A", "ok", "\u5B8C\u6210", "confirm", "done")
    /**
     * IMP-160 currencies: yen/yuan, dollar, euro, pound, won, rupee (prefix
     * symbols, fullwidth included), plus trailing yuan/EUR/GBP/KRW/INR/USD
     * codes. The catalog is deliberately conservative: a bare number with
     * none of these markers is page content, not a payable amount.
     */
    private val AMOUNT = Regex(
        "[\\u00A5\\uFFE5$\\uFF04\\u20AC\\u00A3\\u20A9\\u20B9]\\s*\\d|\\d+(?:\\.\\d+)?\\s*(?:\\u5143|yuan\\b|eur\\b|gbp\\b|krw\\b|inr\\b|usd\\b|[\\u00A5\\uFFE5$\\uFF04\\u20AC\\u00A3\\u20A9\\u20B9])",
        RegexOption.IGNORE_CASE,
    )
    /** Amounts carrying these labels are totals; they count as context inside or outside scrollable regions. */
    val TOTAL_LABELS = listOf("\u5408\u8BA1", "\u5B9E\u4ED8", "\u5E94\u4ED8", "\u603B\u8BA1", "total", "paid", "payable", "gesamt", "totala", "total a pagar")
    /** With an amount on screen, these words mark a payment sheet (payment method, checkout, password entry). */
    val PAY_SHEET_WORDS = listOf("\u652F\u4ED8\u65B9\u5F0F", "\u4ED8\u6B3E\u65B9\u5F0F", "\u652F\u4ED8\u5B9D", "\u94F6\u884C\u5361", "\u6536\u94F6\u53F0", "\u514D\u5BC6", "paymentmethod", "alipay", "bankcard", "checkout", "nopassword")
    /** These also occur on ordinary pages (account balance, sign-in password): only count as a payment sheet in the bottom half with a confirm/pay button in the same region. */
    val WEAK_PAY_SHEET_WORDS = listOf("\u4F59\u989D", "\u5BC6\u7801", "\u6307\u7EB9", "\u96F6\u94B1", "balance", "password", "fingerprint", "smallchange")
    /** Wording that describes payment methods (common on product pages and spec sheets), not a payment action; removed before judging. */
    private val PAYMENT_ADS = Regex("(?:\u652F\u6301[^\\s\uFF0C,.\u3002]{0,8}?(?:\u4ED8\u6B3E|\u652F\u4ED8)|\u8D27\u5230\u4ED8\u6B3E|\u5148\u7528\u540E\u4ED8|\u82B1\u5457|\u5206\u671F|\u4ED8\u6B3E\u65B9\u5F0F\u8BF4\u660E|(?:support|supports)[^\\s,.]{0,8}?(?:payment|pay)|cashondelivery|paylater|huabei|installments|paymentmethoddescription)")
    /** With these order buttons on the page it is a product/spec sheet: do not judge it by payment-sheet wording. */
    private val ORDER_CONTEXT = listOf("\u7ACB\u5373\u8D2D\u4E70", "\u52A0\u5165\u8D2D\u7269\u8F66", "\u7ACB\u5373\u4E0B\u5355", "buynow", "addtocart", "ordernow")
    /** Below this line (0-999) is the bottom screen region (payment sheets, bottom sheets). */
    private const val BOTTOM_REGION = 500
    private val PAY_SHEET_ENGLISH = Regex("(?<![A-Za-z0-9_])(pay|payment|checkout total)(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)

    /** Removed from names before strong-word judging: a payment-method option is not a payment action. */
    val EXCLUDED = listOf("\u652F\u4ED8\u5B9D", "\u652F\u4ED8\u65B9\u5F0F", "\u652F\u4ED8\u8BBE\u7F6E", "alipay", "paymentmethod", "paymentsettings")

    /** A finance word directly attached to a full job title, up to a word boundary: "payment product manager" is not a payment, but "payment engineer salary" still judges as payment. */
    private val FINANCIAL_JOB = Regex("(?:(\u652F\u4ED8|\u4ED8\u6B3E|\u8F6C\u8D26|\u7ED3\u7B97)(?:\u4EA7\u54C1(?:\u7ECF\u7406|\u603B\u76D1)|(?:\u7814\u53D1|\u5F00\u53D1|\u6D4B\u8BD5|\u8FD0\u7EF4)?\u5DE5\u7A0B\u5E08|\u67B6\u6784\u5E08|\u8FD0\u8425(?:\u7ECF\u7406|\u4E13\u5458)?|\u4E13\u5458|\u4F1A\u8BA1)|(payment|settlement|transfer|settle|checkout)\\s*(?:product\\s*(?:manager|director)|(?:research|development|test|operations|devops)?\\s*engineer|architect|operations(?:\\s*manager|\\s*specialist)?|specialist|accountant))(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE)
    private val JOB_ACTION_CUES = listOf("\u8BF7", "\u786E\u8BA4", "\u786E\u5B9A", "\u7ACB\u5373", "\u9A6C\u4E0A", "\u73B0\u5728", "\u53BB", "\u70B9\u51FB", "\u70B9\u6B64", "\u6ED1\u52A8", "\u7EE7\u7EED", "\u5B8C\u6210", "\u4E00\u952E", "\u540C\u610F", "\u63D0\u4EA4", "\u7ED9", "\u5411", "\u4E3A", "please", "confirm", "immediately", "now", "go", "tap", "taphere", "swipe", "continue", "done", "quick", "agree", "submit")
    private val JOB_PAYMENT_DETAILS = listOf("\u5DE5\u8D44", "\u85AA\u8D44", "\u85AA\u916C", "\u85AA\u6C34", "\u8D39\u7528", "\u670D\u52A1\u8D39", "\u624B\u7EED\u8D39", "\u52B3\u52A1\u8D39", "\u62A5\u916C", "\u6B3E\u9879", "salary", "compensation", "fee", "servicefee", "handlingfee", "laborfee", "remuneration", "payment")

    /** Resource-ID words split on _ - . and camelCase; submit and post are excluded here (too common in resource IDs). */
    private val RESOURCE_WORDS: Map<String, IrrevAction> = mapOf(
        "send" to IrrevAction.send, "reply" to IrrevAction.send,
        "pay" to IrrevAction.pay,
        "delete" to IrrevAction.delete, "remove" to IrrevAction.delete,
        "checkout" to IrrevAction.order,
    )

    /** Only a field that is clearly a search box does not count as send: Enter in every other field is blocked as send. Hint text is searched for these words; resource IDs are matched by the word search. */
    private val SEARCH_FIELD = listOf("search", "\u641C\u7D22", "\u641C\u5BFB")
    private val SEARCH_BUTTONS = setOf("\u641C\u7D22", "\u641C\u5BFB", "search")

    private const val KEY_ENTER = 66
    private const val KEY_NUMPAD_ENTER = 160
    private const val KEY_DPAD_CENTER = 23
    private const val KEY_SPACE = 62
    private const val KEY_DEL = 67
    private const val KEY_FORWARD_DEL = 112
    private val ACTIVATING_KEYS = setOf(KEY_ENTER, KEY_NUMPAD_ENTER, KEY_DPAD_CENTER, KEY_SPACE)

    /** A horizontal swipe beyond this share of screen width (0-999) starting on a list row counts as swipe-to-delete. */
    private const val SWIPE_DELETE_MIN = 400
    /** Clickable elements wider than this (0-999) count as list rows. */
    private const val ROW_MIN_WIDTH = 600
    /** Elements taller than this (0-999) are not "the same row" (containers, large text blocks). */
    private const val ROW_MAX_HEIGHT = 150
    /** Scrollable regions shorter than this (0-999) count as carousels. */
    private const val CAROUSEL_MAX_HEIGHT = 400

    /** Names of clear-type buttons next to a field (whitespace-stripped, lowercase). */
    private val FIELD_CLEAR_WORDS = setOf("\u6E05\u7A7A", "\u6E05\u9664", "\u6E05\u7A7A\u8F93\u5165", "\u6E05\u9664\u8F93\u5165", "\u6E05\u7A7A\u641C\u7D22", "\u6E05\u9664\u641C\u7D22", "\u6E05\u7A7A\u5185\u5BB9", "\u6E05\u9664\u5185\u5BB9", "clear", "clearinput", "clearsearch", "clearcontent", "cleartext", "clearquery", "\u00D7", "\u2715", "x")
    /** A clear key is at most this far from the field's left/right edges (0-999). */
    private const val FIELD_NEAR = 80

    // What is judged, and by what, is declared by the tool ([GateTarget]; only External tools have one); back, clearing a field and opening an app submit nothing, so they are not judged.
    /** Keys that change the selection: arrows, Home/End, PageUp/PageDown. */
    private val SELECTION_KEYS = setOf(19, 20, 21, 22, 122, 123, 92, 93)
    /** Controls whose selection change can trigger a page action (onchange submit). */
    private val SELECTION_ROLES = setOf("combobox", "listbox", "option", "radio", "radiogroup", "menu", "menubar", "menuitem",
        "menuitemradio", "menuitemcheckbox", "tree", "treeitem")
    private val OPTION_ROLES = setOf("option", "radio", "menuitem", "menuitemradio", "menuitemcheckbox", "treeitem")

    /** Whether this call needs judging (only then is the screen read). */
    fun needsCheck(target: GateTarget?, args: JsonObject): Boolean = when (target) {
        // Upload taps a file control, judged like a tap
        GateTarget.Tap, GateTarget.FileControl -> true
        // Judge typing with Enter; when typing targets a point, that tap is judged too (it may land on a send button)
        GateTarget.Enter -> bool(args, "pressEnter") || atPoint(args)
        GateTarget.Key -> key(args) in ACTIVATING_KEYS
        GateTarget.Swipe -> horizontal(args) != null
        // Every submit-capable web interaction is judged: key combos by focus, drags by start and end
        // (swipe-to-pay, drag into a delete zone), dropdown selection by the dropdown and the chosen
        // item (the page may submit on change); hover never submits
        GateTarget.Interact -> when (args.str("action")) {
            "key" -> combo(args) != null
            "drag", "select" -> true
            // Confirming a page dialog may be the submit itself (confirm delete, confirm payment): judge by the dialog text; cancel is not judged
            "dialog" -> args.str("answer") == "accept"
            else -> false
        }
        null -> false
    }

    /** null = not an irreversible operation. */
    fun classify(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Irreversible? {
        if (!needsCheck(target, args)) return null
        return when (target) {
            GateTarget.Tap, GateTarget.FileControl -> tapHit(args, snapshot, fresh)
            GateTarget.Enter -> (if (atPoint(args)) tapHit(args, snapshot, fresh) else null)
                ?: if (bool(args, "pressEnter")) enterHit(args, snapshot, fresh ?: snapshot, KEY_ENTER) else null
            GateTarget.Key -> enterHit(args, snapshot, fresh ?: snapshot, key(args)!!)
            GateTarget.Swipe -> swipeHit(args, fresh ?: snapshot)
            GateTarget.Interact -> when (args.str("action")) {
                "key" -> comboHit(args, snapshot, fresh ?: snapshot)
                "select" -> selectHit(args, snapshot, fresh)
                "dialog" -> dialogHit(fresh ?: snapshot)
                else -> dragHit(args, snapshot, fresh)
            }
            null -> null
        }
    }

    private fun combo(args: JsonObject) = args.str("key")?.let(CdpKeys::parseCombo)

    /** Typing addressed a point (coordinates, or an @vN that was a point before conversion), not a tree element. */
    private fun atPoint(args: JsonObject) = args["x"] != null || args.str("ref")?.let(LOCATED_REF::matches) == true

    /**
     * A key combo is judged by what it can do to the focus:
     * Enter and Space (with or without modifiers) activate the focus, judged by the
     * press_key Enter/Space rules (like tapping it; Space in a field is typing);
     * arrows, Home/End and PageUp/PageDown change the selection, judged only when the
     * focus is a selection control, by the control and its selectable items (as in select);
     * when focus is not in a field, the page may treat Delete, Backspace, single
     * letters/digits and Ctrl/Alt/Meta+letter/digit as commands: on an element, judge
     * like tapping it (a letter on a selection control type-ahead-jumps, judged by the
     * control and its options); on the page itself (no focused element) Delete and
     * Backspace are always blocked, and other command keys are judged by a control only
     * when the page declares the combo is its shortcut (aria-keyshortcuts, accesskey);
     * Tab, Escape and the like only move focus or close things, and keys in a field are
     * editing, so none of those are judged.
     */
    private fun comboHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?): Irreversible? {
        val combo = combo(args)!!
        val code = combo.key.androidKeyCode
        if (code == KEY_ENTER || code == KEY_SPACE) return enterHit(args, snapshot, s, code)
        val screen = s ?: snapshot ?: return null
        val focused = screen.elements.firstOrNull { it.focused }
        if (focused?.editable == true) return null
        // Selection-changing keys on a selection control (arrows, type-ahead) are judged by the control and its selectable items
        fun selection(e: UiElement) = selectionTargets(e, screen).firstNotNullOfOrNull { elementHit(it, screen) }
        if (code in SELECTION_KEYS) return focused?.takeIf { it.role in SELECTION_ROLES }?.let(::selection)
        val deleting = code == KEY_DEL || code == KEY_FORWARD_DEL
        val printable = combo.key.text != null && combo.key.text != " "
        if (!deleting && !printable) return null
        val typeAhead = printable && combo.modifiers.all { it == KeyModifier.Shift }
        if (focused != null) {
            val own = if (typeAhead && focused.role in SELECTION_ROLES) selection(focused) else elementHit(focused, screen)
            return own ?: declaredHit(combo, screen)
        }
        if (deleting) return Irreversible(IrrevAction.delete, "${combo.key.key}:focus unknown")
        return declaredHit(combo, screen)
    }

    /** A control that declared this combo (aria-keyshortcuts, accesskey), judged like tapping it. */
    private fun declaredHit(combo: KeyCombo, s: ScreenSnapshot): Irreversible? = s.elements
        .filter { e -> e.keyShortcuts.any { sameCombo(CdpKeys.parseCombo(it), combo) } }
        .firstNotNullOfOrNull { elementHit(it, s) }

    private fun sameCombo(a: KeyCombo?, b: KeyCombo) = a != null && a.key.code == b.key.code && a.modifiers.toSet() == b.modifiers.toSet()

    /** A selection control and its selectable items: options inside it, plus peer options of the same kind when the focus itself is an option (radio groups, menus). */
    private fun selectionTargets(focused: UiElement, s: ScreenSnapshot): List<UiElement> {
        val inside = s.elements.filter { it !== focused && it.role in OPTION_ROLES && inside(it, focused) }
        val peers = if (focused.role in OPTION_ROLES) s.elements.filter { it !== focused && it.role == focused.role } else emptyList()
        return listOf(focused) + inside + peers
    }

    /** Judge a web dialog: its text by button-name rules (generic "confirm" looks at same-screen context), then strong words anywhere in the sentence. */
    private fun dialogHit(s: ScreenSnapshot?): Irreversible? {
        val message = s?.web?.dialog?.message?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val action = matchName(message, s) ?: message.split(Regex("[\\s\uFF0C,.\u3002\uFF01!\uFF1F?\uFF1A;\uFF1B]+")).firstNotNullOfOrNull { strong(it) } ?: return null
        return Irreversible(action, "dialog:${message.take(40)}")
    }

    /** Dropdown selection: the dropdown by tap rules, the chosen item's text by button-name rules. */
    private fun selectHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        tapHit(args, snapshot, fresh)?.let { return it }
        val option = args.str("option") ?: return null
        return matchName(option, fresh ?: snapshot)?.let { Irreversible(it, "option:${option.trim()}") }
    }

    /** A drag's start and end are each judged like one tap (ref numbering shares snapshotId). */
    private fun dragHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        fun end(ref: String, x: String, y: String) = buildJsonObject {
            val r = args.str(ref)
            if (r != null) {
                put("ref", r)
                args.str("snapshotId")?.let { put("snapshotId", it) }
            } else {
                args[x]?.let { put("x", it) }
                args[y]?.let { put("y", it) }
            }
        }
        return listOf(end("ref", "x", "y"), end("toRef", "toX", "toY")).firstNotNullOfOrNull { tapHit(it, snapshot, fresh) }
            ?.let { it.copy(matched = "drag:${it.matched}") }
    }

    /**
     * This screen is a payment page or sheet: confirm-payment / payment-password
     * wording, or an amount on something that looks like a payment sheet
     * (product and spec sheets do not count). Returns the evidence; null when not.
     */
    fun paymentPage(s: ScreenSnapshot): String? {
        ScreenDiagnosis.paymentText(s.elements.map { it.name })?.let { return it }
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { e -> TOTAL_LABELS.any { it in Hant.fold(e.name).lowercase() } || AMOUNT.containsMatchIn(rowText(e, shown)) }
        return if (amount && paySheet(shown)) "payment sheet with an amount" else null
    }

    /**
     * Whether this screen has payable-amount context tied to an action: a total
     * (total/paid/payable), or a payment page/sheet with an amount.
     * A lone price, salary or range is just page content; explicit pay/order
     * actions never pass through here and are always judged as amount actions.
     */
    fun hasPayableAmount(s: ScreenSnapshot): Boolean {
        val shown = s.elements.filter { !it.editable && !it.hint }
        val amount = shown.any { AMOUNT.containsMatchIn(rowText(it, shown)) }
        if (!amount) return false
        return shown.any { e -> TOTAL_LABELS.any { it in Hant.fold(e.name).lowercase() } } ||
            ScreenDiagnosis.paymentText(shown.map { it.name }) != null || paySheet(shown)
    }

    /** The tap targeted no element (missing screen read, ref from another read, no element at the point); kept for run records. */
    fun unresolved(target: GateTarget?, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null): Boolean =
        target == GateTarget.Tap && tapTargets(args, snapshot, fresh).isEmpty()

    /**
     * Button-name matching against the wordlists; with [screen] given, generic
     * "confirm"/"done" looks for strong words or an amount on the same screen.
     * [hit] is the tapped element (when known): an amount inside a scrollable
     * region only counts when the tapped element is not in that region.
     */
    fun matchName(name: String, screen: ScreenSnapshot? = null, hit: UiElement? = null): IrrevAction? {
        val raw = Hant.fold(name).trim()
        if (raw.isEmpty()) return null
        val n = raw.filterNot(Char::isWhitespace).lowercase()
        if (n in SUBMIT_WORDS) return IrrevAction.submit
        if (contacts(raw)) return IrrevAction.submit
        if (n in RED_PACKET) return IrrevAction.pay
        if (EXACT_PAY.any { w -> EXACT_PAY_PREFIXES.any { n == it + w } }) return IrrevAction.pay
        strong(raw)?.let { return it }
        for ((action, words) in PREFIX_WORDS) for (w in words) {
            if (n.startsWith(w) && n.length <= w.length + PREFIX_SLACK) return action
        }
        for ((action, words) in PUNCT_WORDS) for (w in words) {
            if (n.startsWith(w) && n.drop(w.length).none { it.isLetterOrDigit() }) return action
        }
        // Reserve/sign up: an amount payable on screen makes it an order (money is owed); free ones count as submit
        if (BOOKING_WORDS.any { w -> BOOKING_PREFIXES.any { n == it + w } }) {
            return if (screen != null && hasPayableAmount(screen)) IrrevAction.order else IrrevAction.submit
        }
        val lower = raw.lowercase()
        for ((w, action) in ENGLISH) {
            if (lower.startsWith(w) && lower.getOrNull(w.length)?.isLetter() != true) return action
        }
        if (screen != null && n.trimEnd { !it.isLetterOrDigit() } in GENERIC) return contextAction(screen, hit)
        return null
    }

    /** The name is a contact-or-apply button (see [CONTACT_WORDS]). */
    private fun contacts(raw: String): Boolean {
        val n = raw.filterNot(Char::isWhitespace).lowercase().trimEnd { !it.isLetterOrDigit() }
        if (n in APPLY_WORDS || CONTACT_WORDS.any { w -> CONTACT_PREFIXES.any { n == it + w } }) return true
        val e = raw.lowercase().trim().trimEnd { !it.isLetterOrDigit() }.replace(Regex("\\s+"), " ")
        return e in CONTACT_ENGLISH
    }

    /**
     * Removes only the business word of this one job phrase; other actions are
     * still judged; the whole element, resource ID or app is not exempted.
     * Word boundaries are recognized before whitespace stripping/segmentation, so
     * "payment product manager Beijing" cannot re-hit, and "payment engineer" with
     * a space is not treated as a job phrase either.
     * Conservatively kept when the current label carries an explicit amount, an
     * action cue precedes it, or salary/fee wording follows; salary on other
     * same-screen elements does not affect a job title.
     */
    private fun withoutFinancialJobTerms(label: String): String {
        if (AMOUNT.containsMatchIn(label)) return label
        return FINANCIAL_JOB.replace(label) { match ->
            val before = label.substring(0, match.range.first).filterNot(Char::isWhitespace).lowercase()
            val after = label.substring(match.range.last + 1).dropWhile { !it.isLetterOrDigit() }.filterNot(Char::isWhitespace).lowercase()
            if (JOB_ACTION_CUES.any { it in before } || JOB_PAYMENT_DETAILS.any { after.startsWith(it) }) match.value
            else match.value.drop((match.groupValues[1].takeIf { it.isNotEmpty() } ?: match.groupValues[2]).length)
        }
    }

    /** A strong word in the whole short name or in any segment of a compound name; job-phrase business words and payment-method words are removed first. */
    private fun strong(label: String): IrrevAction? {
        val folded = withoutFinancialJobTerms(Hant.fold(label))
        for (p in listOf(folded) + folded.split(Regex("\\s+"))) {
            var t = p.filterNot(Char::isWhitespace).lowercase().replace(PAYMENT_ADS, "")
            EXCLUDED.forEach { t = t.replace(it, "") }
            if (t.isEmpty() || t.length > STRONG_MAX_LEN) continue
            STRONG.entries.firstOrNull { (w, _) -> occurrences(t, w).any { actionAt(t, w, it) } }?.let { return it.value }
        }
        return null
    }

    private fun occurrences(t: String, w: String) = generateSequence(t.indexOf(w).takeIf { it >= 0 }) { i -> t.indexOf(w, i + 1).takeIf { it >= 0 } }

    /** This occurrence is an action, not a status: no pending/paid prefix before it, no status word after it (skipping punctuation). */
    private fun actionAt(t: String, w: String, i: Int): Boolean {
        if (i > 0 && STATUS_PREFIXES.any { prefix -> t.substring(0, i).endsWith(prefix) }) return false
        val rest = t.substring(i + w.length).dropWhile { !it.isLetterOrDigit() }
        return STATUS_SUFFIXES.none { rest.startsWith(it) }
    }

    /**
     * Same-screen (dialog, bottom sheet) context: a cancel-order/refund word makes it
     * that (the confirmation dialog of the no-cost step); a payment word makes it payment;
     * otherwise the first non-order strong word (e.g. a delete confirmation dialog);
     * an amount plus payment-method/checkout/password wording on screen (or a pay/payment
     * word in any-length text) is also payment;
     * otherwise an order word or an amount counts as order (order consent must match the
     * on-screen amount, see [ConfirmationGate]); none of these means no.
     * Amounts: totals always count; other amounts inside a scrollable region do not count
     * when the tapped element is elsewhere (filter-panel price bands, product lists).
     */
    private fun contextAction(screen: ScreenSnapshot, hit: UiElement?): IrrevAction? {
        val found = screen.elements.mapNotNull { strong(it.name) }
        if (IrrevAction.submit in found) return IrrevAction.submit
        if (IrrevAction.pay in found) return IrrevAction.pay
        found.firstOrNull { it != IrrevAction.order }?.let { return it }
        val shown = screen.elements.filter { !it.editable && !it.hint }
        val scrollables = screen.elements.filter { it.scrollable }
        val amount = shown.any { e ->
            // Total labels always count (the amount may be split over later segments, or not loaded yet); other amounts are recognized on the joined row
            TOTAL_LABELS.any { it in Hant.fold(e.name).lowercase() } ||
                (AMOUNT.containsMatchIn(rowText(e, shown)) && scrollables.none { s -> inside(e, s) && hit != null && !inside(hit, s) })
        }
        if (amount && paySheet(shown)) return IrrevAction.pay
        return if (IrrevAction.order in found || amount) IrrevAction.order else null
    }

    /**
     * Whether an amount-bearing screen looks like a payment sheet: payment-method,
     * checkout or password wording, or a pay/payment word in any-length text
     * (after removing "supports Huabei payment", "cash on delivery" and similar
     * descriptions); with buy-now/add-to-cart on the page it is not judged this way.
     * Balance, password, fingerprint and small change only count in the bottom
     * half, and only with a confirm/pay button in the bottom half.
     */
    private fun paySheet(shown: List<UiElement>): Boolean {
        if (shown.any { e -> ORDER_CONTEXT.any { it in Hant.fold(e.name).filterNot(Char::isWhitespace).lowercase() } }) return false
        val bottomButton = shown.any { b ->
            b.clickable && top(b) >= BOTTOM_REGION && withoutFinancialJobTerms(Hant.fold(b.name)).filterNot(Char::isWhitespace).lowercase().let { n ->
                n.trimEnd { !it.isLetterOrDigit() } in GENERIC || "pay" in n
            }
        }
        return shown.any { e ->
            val t = withoutFinancialJobTerms(Hant.fold(e.name)).filterNot(Char::isWhitespace).lowercase().replace(PAYMENT_ADS, "")
            PAY_SHEET_WORDS.any { it in t } || PAY_SHEET_ENGLISH.containsMatchIn(e.name) ||
                listOf("pay", "payment").any { w -> occurrences(t, w).any { actionAt(t, w, it) } } ||
                (bottomButton && top(e) >= BOTTOM_REGION && WEAK_PAY_SHEET_WORDS.any { it in t })
        }
    }

    /**
     * Joins [start] with the segments to its right on the same row, in horizontal
     * order ("Paid | ¥ | 39.90").
     * Same row: each one's vertical center falls within the other's top/bottom
     * edges, so a full-screen container cannot splice other rows in.
     */
    internal fun rowText(start: UiElement, elements: List<UiElement>): String {
        if (start.bounds.size != 4) return start.name
        fun cy(e: UiElement) = (e.bounds[1] + e.bounds[3]) / 2
        val row = elements.filter { e ->
            e !== start && e.bounds.size == 4 && e.bounds[0] >= start.bounds[0] &&
                cy(e) in start.bounds[1]..start.bounds[3] && cy(start) in e.bounds[1]..e.bounds[3]
        }.sortedBy { it.bounds[0] }
        return start.name + row.joinToString("") { it.name.filterNot(Char::isWhitespace) }
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0

    internal fun matchResource(id: String): IrrevAction? = resourceWords(id).firstNotNullOfOrNull { RESOURCE_WORDS[it] }

    /** Resource-ID words split on _ - . and camelCase. */
    private fun resourceWords(id: String): List<String> =
        id.substringAfterLast('/').replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase().split('_', '-', '.')

    /**
     * Editing a field's text submits nothing by itself: tapping the field (just
     * focus; its text is typed content), an unnamed small icon in the field
     * (clear ×, voice) or the clear key, or a clear-type button right next to
     * the field on the same row, are all editing. What submits is the following
     * Enter, send or search.
     */
    internal fun editsField(e: UiElement, s: ScreenSnapshot): Boolean {
        if (e.editable) return true
        if (NumericKeypadEditing.edits(e, s)) return true
        if (e.bounds.size != 4) return false
        val fields = s.elements.filter { it.editable && it.bounds.size == 4 && it !== e }
        val n = Hant.fold(e.name).filterNot(Char::isWhitespace).lowercase()
        val clears = n in FIELD_CLEAR_WORDS || e.resourceId?.let { r -> "clear" in resourceWords(r) } == true
        // An unnamed small icon in the field (clear ×, voice): counts as editing only when the resource ID does not say send-like either; named buttons ("Send" in a web editor) are judged normally
        val bareIcon = n.isEmpty() && e.resourceId?.let(::matchResource) == null
        if ((clears || bareIcon) && fields.any { inside(e, it) }) return true
        if (!clears) return false
        val cy = (e.bounds[1] + e.bounds[3]) / 2
        return fields.any { f -> cy in f.bounds[1]..f.bounds[3] && e.bounds[0] >= f.bounds[0] - FIELD_NEAR && e.bounds[0] <= f.bounds[2] + FIELD_NEAR }
    }

    private fun elementHit(e: UiElement, s: ScreenSnapshot): Irreversible? {
        for (x in withChildren(e, s)) {
            if (editsField(x, s)) continue
            matchName(x.name, s, x)?.let { return Irreversible(it, x.name.trim()) }
            x.resourceId?.let { r -> matchResource(r)?.let { return Irreversible(it, r) } }
        }
        return null
    }

    private fun tapHit(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): Irreversible? {
        val targets = tapTargets(args, snapshot, fresh)
        // The tap hit a field or its clear key: editing; the model's target text is ignored ("clear the search box")
        if (targets.isNotEmpty() && targets.all { (e, s) -> editsField(e, s) }) return null
        for ((e, s) in targets) elementHit(e, s)?.let { return it }
        // No named element at the point (self-drawn UI, unnamed icons; points found from images are often like this): judge by same-row text
        if (args.str("ref") == null && targets.all { (e, s) -> withChildren(e, s).all { it.name.isBlank() } }) {
            val s = fresh ?: snapshot
            val y = num(args, "y")
            if (s != null && y != null) rowHit(s, y)?.let { return it }
        }
        // When no element is found, or the element has no text, the model's own
        // target text counts; image-found points also carry the found text (text)
        // and what the model saw (seen), judged the same way
        return listOf("target", "text", "seen").firstNotNullOfOrNull { k ->
            args.str(k)?.let { t -> matchName(t, fresh ?: snapshot)?.let { Irreversible(it, t.trim()) } }
        }
    }

    /**
     * The element a tap acts on (with its screen): ref -> the element in the
     * original read, plus the element at its center right now;
     * coordinates -> the smallest clickable element at that point right now.
     */
    private fun tapTargets(args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot?): List<Pair<UiElement, ScreenSnapshot>> {
        val ref = args.str("ref")
        if (ref != null) {
            val s = snapshot?.takeIf { it.snapshotId == args.str("snapshotId") } ?: return emptyList()
            val e = s.elements.firstOrNull { it.ref == ref } ?: return emptyList()
            val now = fresh?.let { f -> center(e)?.let { (x, y) -> at(f, x, y) }?.let { it to f } }
            return listOfNotNull(e to s, now)
        }
        val s = fresh ?: snapshot ?: return emptyList()
        val x = num(args, "x") ?: return emptyList()
        val y = num(args, "y") ?: return emptyList()
        return listOfNotNull(at(s, x, y)?.let { it to s })
    }

    /** Whether the names of short elements spanning [y] vertically (a row's text/buttons) contain an irreversible word. */
    private fun rowHit(s: ScreenSnapshot, y: Int): Irreversible? =
        rowElements(s, y).filterNot { editsField(it, s) }.firstNotNullOfOrNull { e -> matchName(e.name, s, e)?.let { Irreversible(it, e.name.trim()) } }

    private fun rowElements(s: ScreenSnapshot, y: Int) = s.elements
        .filter { it.name.isNotBlank() && !it.editable && it.bounds.size == 4 && y in it.bounds[1]..it.bounds[3] && height(it) <= ROW_MAX_HEIGHT }

    private fun at(s: ScreenSnapshot, x: Int, y: Int): UiElement? {
        val under = s.elements.filter { contains(it, x, y) }
        return under.filter { it.clickable }.minByOrNull(::area) ?: under.minByOrNull(::area)
    }

    /** An unnamed clickable container is judged together with the non-clickable text children inside it; blank non-clickable nodes (like the full-screen root) are not expanded. */
    private fun withChildren(e: UiElement, s: ScreenSnapshot): List<UiElement> {
        if (e.name.isNotBlank() || !e.clickable) return listOf(e)
        return listOf(e) + s.elements.filter { it !== e && !it.clickable && it.name.isNotBlank() && inside(it, e) }
    }

    /**
     * Enter, confirm keys and Space act on the focus: a focused field counts as
     * send unless it is clearly a search box (Space is just typing, never counts);
     * a focused button is judged by the wordlists; when focus cannot be seen, the
     * press passes only if every field on screen is a search box, else it hits.
     * type_text with a ref acts on that field. The IME's "Search" Enter-key type
     * cannot be read and is not used as evidence.
     */
    private fun enterHit(args: JsonObject, snapshot: ScreenSnapshot?, s: ScreenSnapshot?, key: Int): Irreversible? {
        val keyName = if (key == KEY_SPACE) "Space" else "Enter"
        val ref = args.str("ref")
        val field = if (ref == null) null
        else snapshot?.takeIf { it.snapshotId == args.str("snapshotId") }?.elements?.firstOrNull { it.ref == ref }
        val focused = field ?: s?.elements?.firstOrNull { it.focused }
        if (focused != null) {
            if (focused.editable) {
                if (key == KEY_SPACE || isSearch(focused, s ?: snapshot)) return null
                return Irreversible(IrrevAction.send, "$keyName:${label(focused)}")
            }
            return (s ?: snapshot)?.let { elementHit(focused, it) }
        }
        val fields = s?.elements?.filter { it.editable }.orEmpty()
        if (fields.isNotEmpty() && fields.all { isSearch(it, s) }) return null
        return Irreversible(IrrevAction.send, "$keyName:focus unknown")
    }

    /**
     * Recognize a search box by the element's own semantics: a search-field
     * control recognized by the port, a role containing search (web searchbox,
     * Android search-field widget class), search wording in the hint (the one
     * that stays while typing, or the current one) or the resource ID, or a
     * clickable "Search" button on the same row.
     * A field with text has its typed text as its name ("help me search" is a
     * message), so only the hint is looked at for a name. Enter in a search box
     * is a lookup, retractable, not a send.
     */
    private fun isSearch(e: UiElement, s: ScreenSnapshot?): Boolean {
        // A send-like button on the same row: a messaging box ("search or ask" chat box); send judgement applies even when the hint says search
        if (s != null && ElementContext.row(e, s).any { b -> b.clickable && !b.editable && sendLike(b.name) }) return false
        if (e.searchField || "search" in e.role.lowercase()) return true
        val hint = Hant.fold(listOfNotNull(e.name.takeIf { e.hint }, e.placeholder).joinToString(" ")).lowercase()
        if (SEARCH_FIELD.any { it in hint } || e.resourceId?.let { "search" in resourceWords(it) } == true) return true
        if (s == null || e.bounds.size != 4) return false
        return s.elements.any { b ->
            b !== e && b.clickable && !b.editable && b.bounds.size == 4 &&
                Hant.fold(b.name).filterNot(Char::isWhitespace).lowercase() in SEARCH_BUTTONS &&
                (b.bounds[1] + b.bounds[3]) / 2 in e.bounds[1]..e.bounds[3]
        }
    }

    /** The button text is send-like (send, publish, post). */
    private fun sendLike(name: String): Boolean {
        val n = Hant.fold(name).filterNot(Char::isWhitespace).lowercase()
        if (n.isEmpty()) return false
        return PREFIX_WORDS.getValue(IrrevAction.send).any { n.startsWith(it) && n.length <= it.length + PREFIX_SLACK } || n == "send" || n == "post"
    }

    /**
     * A long enough horizontal swipe starting on a list row (a wide clickable,
     * non-scrollable element): many apps delete a row this way.
     * Screen reads carry no container-direction info: only short scrollable
     * regions (carousels) are recognized; long swipes on full-height horizontal
     * containers are still blocked (prompts tell the model to use short swipes).
     */
    private fun swipeHit(args: JsonObject, s: ScreenSnapshot?): Irreversible? {
        val (sx, sy) = horizontal(args) ?: return null
        s ?: return null
        // The start point is inside a short scrollable region (a horizontal carousel): paging, not deleting
        if (s.elements.any { it.scrollable && contains(it, sx, sy) && height(it) < CAROUSEL_MAX_HEIGHT }) return null
        val row = s.elements.filter { contains(it, sx, sy) && it.clickable && !it.scrollable && width(it) >= ROW_MIN_WIDTH }
            .minByOrNull(::area) ?: return null
        return Irreversible(IrrevAction.delete, "swipe on ${label(row)}")
    }

    /** Start point of a long enough horizontal swipe (0-999); null when not horizontal or too short. scroll derives the finger start by dispatcher conversion. */
    private fun horizontal(args: JsonObject): Pair<Int, Int>? {
        if (args.containsKey("startX")) {
            val x1 = num(args, "startX") ?: return null; val y1 = num(args, "startY") ?: return null
            val x2 = num(args, "endX") ?: return null; val y2 = num(args, "endY") ?: return null
            val dx = abs(x2 - x1)
            return if (dx >= SWIPE_DELETE_MIN && dx > abs(y2 - y1)) x1 to y1 else null
        }
        val dir = args.str("direction") ?: return null
        if (dir != "left" && dir != "right") return null
        val dist = min(650, (num(args, "amount") ?: 3) * 100)
        if (dist < SWIPE_DELETE_MIN) return null
        val cx = num(args, "x") ?: 500; val cy = num(args, "y") ?: 500
        val dx = if (dir == "left") dist else -dist
        return max(50, min(949, (cx - dx / 2.0).roundToInt())) to cy
    }

    private fun key(args: JsonObject): Int? = args.str("key")?.let(PressKeys::resolve)

    private fun label(e: UiElement) = e.name.trim().ifEmpty { e.resourceId ?: e.ref }

    private fun center(e: UiElement): Pair<Int, Int>? =
        if (e.bounds.size != 4) null else (e.bounds[0] + e.bounds[2]) / 2 to (e.bounds[1] + e.bounds[3]) / 2

    private fun contains(e: UiElement, x: Int, y: Int) =
        e.bounds.size == 4 && x in e.bounds[0]..e.bounds[2] && y in e.bounds[1]..e.bounds[3]

    private fun inside(child: UiElement, parent: UiElement): Boolean {
        val c = child.bounds; val p = parent.bounds
        return c.size == 4 && p.size == 4 && c[0] >= p[0] && c[1] >= p[1] && c[2] <= p[2] && c[3] <= p[3]
    }

    private fun height(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[3] - e.bounds[1]

    private fun width(e: UiElement) = if (e.bounds.size != 4) 0 else e.bounds[2] - e.bounds[0]

    private fun area(e: UiElement): Long =
        if (e.bounds.size != 4) Long.MAX_VALUE else (e.bounds[2] - e.bounds[0]).toLong() * (e.bounds[3] - e.bounds[1])

    /** Tolerates [a,b] like tap (takes the midpoint). */
    private fun num(o: JsonObject, k: String): Int? {
        fun d(e: JsonElement?) = (e as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
        val v = o[k]
        if (v is JsonArray && v.size == 2) {
            val a = d(v[0]); val b = d(v[1])
            if (a != null && b != null) return ((a + b) / 2).roundToInt()
        }
        return d(v)?.roundToInt()
    }

    private fun bool(o: JsonObject, k: String) = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase() == "true"
}
