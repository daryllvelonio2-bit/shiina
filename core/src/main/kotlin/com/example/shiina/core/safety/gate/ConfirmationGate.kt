package com.example.shiina.core.safety.gate

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.screen.uistate.Hant
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import java.math.BigDecimal
import kotlin.math.abs

/** One money-spending action declared by the model; fields are trimmed and capped, shown as-is on the card. [app] is a package name. */
data class ConfirmationRequest(val action: IrrevAction, val target: String, val content: String, val amount: String?, val app: String)

sealed interface DeclareResult {
    /** The declared app differs from the foreground app (or the foreground cannot be read); never shown to the user. */
    data object Mismatch : DeclareResult
    /** The user already declined this kind of action for the same app in this task; do not ask again. */
    data object Declined : DeclareResult
    /** Payments never go through here; they go to takeover. */
    data object Unsupported : DeclareResult
    data object Pending : DeclareResult
}

sealed interface Permit {
    data object Allowed : Permit
    /** No grant. */
    data object NoGrant : Permit
    /** A grant exists but does not match this step (or expired); the grant is voided. */
    data class Mismatch(val reason: String) : Permit
}

/**
 * The user's consent to one action that must be asked about (spending, dialing,
 * reset/clearing): releases the one matching action it was granted for.
 * The consent binds to the declared content: same foreground app, same kind of
 * action, target present on screen (in the title bar for sends), the text to be
 * sent equal to the declaration, and the declared amount present in a payable
 * context on screen; prices, salaries and ranges on ordinary pages are not
 * amounts payable and take no part in checking;
 * the next action that must be asked about consumes it, match or not. Taps
 * elsewhere, swipes and back in between never void it (the step itself is what
 * was consented to).
 * It consents to this once only, and lives only within one task; [reset] runs
 * at task start and end.
 * Exception: for a confirmation that can be "allow this kind for this task"
 * (see [com.example.shiina.core.action.Risk.taskWide]), once the user picks
 * that, later steps of the same kind ([sameKind]) are not asked about
 * ([allowsForTask]), likewise until the task ends.
 * Task loop and UI answers may run on different threads; every access is locked.
 */
class ConfirmationGate {
    private var pending: ConfirmationRequest? = null
    private var grant: ConfirmationRequest? = null
    private val declined = mutableSetOf<Pair<IrrevAction, String>>()
    /** Whether the pending ask may offer "allow this kind for this task". */
    private var pendingTaskWide = false
    /** Kinds the user allowed with "allow this kind for this task" in this task. */
    private val taskGrants = mutableSetOf<SameKind>()

    /** [taskWide]: whether this confirmation offers "allow this kind for this task" (see [com.example.shiina.core.action.Risk.taskWide]). */
    @Synchronized fun declare(req: ConfirmationRequest, foregroundApp: String?, taskWide: Boolean = false): DeclareResult {
        if (req.action == IrrevAction.pay) return DeclareResult.Unsupported
        if (req.action to req.app in declined) return DeclareResult.Declined
        if (foregroundApp == null || foregroundApp != req.app) return DeclareResult.Mismatch
        pending = req
        pendingTaskWide = taskWide
        return DeclareResult.Pending
    }

    /** This step (a tool-declared ask) is of a kind already allowed with "allow this kind for this task" in this task. */
    @Synchronized fun allowsForTask(ask: ConfirmationRequest): Boolean = sameKind(ask) in taskGrants

    /** [step] is the step the answer belongs to (grants do not expire by step; the parameter only keeps callers uniform). */
    fun decide(approved: Boolean, step: Int = 0) {
        decide(if (approved) ConfirmChoice.Once else ConfirmChoice.Deny, step)
    }

    /** Records a one-time grant from the user's choice. */
    @Synchronized fun decide(choice: ConfirmChoice, step: Int) {
        val req = pending ?: return
        pending = null
        if (!choice.approved) {
            declined += req.action to req.app
            return
        }
        // Allow-this-kind-for-this-task: record the kind, store no one-time grant (otherwise this release would not consume it and it would linger, mismatched, onto another step)
        if (choice == ConfirmChoice.Task && pendingTaskWide) taskGrants += sameKind(req) else grant = req
    }

    /**
     * [screen] is the current screen; [typing] is the text this step types and
     * confirms with Enter (for type_text).
     * [seen] is the seen text re-confirmed for an image-found point: when the
     * screen read has no text (self-drawn UI), the target can be checked against
     * it, and unreadable to-send text is simply not checked (picture text cannot
     * be checked). With a grant present, it is consumed regardless of outcome.
     * Payments are never released.
     */
    @Synchronized fun permits(hit: Irreversible, screen: ScreenSnapshot?, step: Int, typing: String? = null, seen: List<String> = emptyList()): Permit {
        val g = grant ?: return Permit.NoGrant
        grant = null
        val r = g
        val reason = when {
            hit.action == IrrevAction.pay -> "payment is never approved here"
            hit.action != r.action -> "approved ${r.action.name} but this step is ${hit.action.name}"
            screen?.packageName == null || screen.packageName != r.app -> "approved in ${r.app} but the screen shows ${screen?.packageName ?: "unknown"}"
            !targetShown(r, screen) && !(textless(screen) && seenShows(r, seen)) -> "the target \"${r.target}\" is not shown " + (if (r.action == IrrevAction.send) "in the title area" else "on the screen")
            r.action == IrrevAction.send && !contentMatches(r.content, screen, typing) && !(textless(screen) && seenShows(r, seen)) -> "the text to send is not exactly what was approved"
            amountBinds(hit, screen) && !amountShown(r.amount, screen, hit.matched) -> "the approved amount ${r.amount ?: "(none)"} is not on the screen"
            else -> return Permit.Allowed
        }
        return Permit.Mismatch(reason)
    }

    /**
     * A step not on screen (a tool-declared ask, e.g. a root command that
     * changes things): the consent covers exactly this one; release only when
     * declaration and ask are identical, character for character.
     * With a grant present, it is consumed regardless of outcome.
     */
    @Synchronized fun permitsExactly(ask: ConfirmationRequest, step: Int): Permit {
        val g = grant ?: return Permit.NoGrant
        grant = null
        return when {
            g != ask -> Permit.Mismatch("approved a different action than this one")
            else -> Permit.Allowed
        }
    }

    /** The screen read has no element with text at all (self-drawn UI, canvas). */
    private fun textless(s: ScreenSnapshot) = s.elements.none { it.name.isNotBlank() }

    /** The declared target appears in the re-confirmed seen text (at least two characters). */
    private fun seenShows(r: ConfirmationRequest, seen: List<String>): Boolean {
        val t = norm(r.target).take(MATCH_CHARS)
        return t.length >= 2 && seen.any { t in norm(it) }
    }

    /** An approved, not-yet-consumed action exists. */
    val hasGrant: Boolean @Synchronized get() = grant != null

    /** The approved, not-yet-consumed action; null when there is none. */
    val granted: ConfirmationRequest? @Synchronized get() = grant

    @Synchronized fun reset() {
        pending = null
        grant = null
        declined.clear()
        taskGrants.clear()
    }

    /**
     * The target must be in non-editable screen text (text typed into a field
     * does not count), at least two characters;
     * for sends only the title bar at the top of the screen counts (the chat
     * partner's name lives there); every other action may be anywhere on screen.
     */
    private fun targetShown(r: ConfirmationRequest, s: ScreenSnapshot): Boolean {
        val t = norm(r.target).take(MATCH_CHARS)
        if (t.length < 2) return false
        return s.elements.any { e ->
            !e.editable && t in norm(e.name) && (r.action != IrrevAction.send || (e.bounds.size == 4 && e.bounds[1] <= TITLE_BAND))
        }
    }

    /**
     * What gets sent is exactly the consented text: on a send tap, some field's
     * text equals it; on type_text Enter, the typed text equals it.
     * When the declaration was truncated (ending in ...), compare by prefix.
     */
    private fun contentMatches(content: String, s: ScreenSnapshot, typing: String?): Boolean {
        val capped = content.endsWith("…")
        val c = norm(content.removeSuffix("…"))
        fun same(x: String) = norm(x).let { if (capped) it.startsWith(c) else it == c }
        if (typing != null) return same(typing)
        return s.elements.any { it.editable && !it.hint && same(it.name) }
    }

    /**
     * Whether the amount joins this check uses the same payable context as risk
     * classification. Explicit orders and tool-declared amount actions always
     * need the amount; ordinary submits and deletes need it only with a total
     * or a payment sheet on screen, so page ranges and salaries are not mistaken
     * for payments and consent is not nagged for.
     */
    private fun amountBinds(hit: Irreversible, s: ScreenSnapshot): Boolean = when (hit.action) {
        IrrevAction.order, IrrevAction.pay, IrrevAction.other -> true
        IrrevAction.send -> false
        IrrevAction.submit, IrrevAction.delete -> IrreversibleDetector.hasPayableAmount(s)
    }

    /**
     * The declared amount is compared only with on-screen numbers carrying a
     * currency (yen/yuan, $, euro, pound, won, rupee, and trailing
     * yuan/EUR/GBP/KRW/INR/USD codes, IMP-160): "sold 25" and "spend 25 get 3 off" do not count;
     * numbers in fields and hints do not count;
     * amounts right next to discount, reduction, deduction, shipping, coupon,
     * red-packet or saved wording (or a minus sign) do not count.
     * With total/paid/payable labels: every total outside scrollable regions
     * must equal the declared amount; when all are inside scroll regions, the
     * one nearest the button decides;
     * a total label with no readable amount (even joined from later row
     * segments) does not release.
     * Without a total, it must equal the largest amount outside scrollable
     * regions. A declaration with no number never releases.
     */
    private fun amountShown(amount: String?, s: ScreenSnapshot, button: String): Boolean {
        val declared = amount?.let { currencyFree(it) }?.let { NUMBER.find(it)?.value }?.toBigDecimalOrNull() ?: return false
        fun same(x: BigDecimal) = x.compareTo(declared) == 0
        val shown = s.elements.filter { !it.editable && !it.hint }
        val scrollables = s.elements.filter { it.scrollable }
        fun outside(e: UiElement) = scrollables.none { inside(e, it) }
        val labels = shown.filter { e -> TOTAL_LABELS.any { it in Hant.fold(e.name).lowercase() } }
        if (labels.isNotEmpty()) {
            val totals = labels.map { it to totalOf(it, shown) }
            if (totals.any { it.second == null }) return false
            val out = totals.filter { outside(it.first) }
            if (out.isNotEmpty()) return out.all { same(it.second!!) }
            val b = shown.firstOrNull { it.name.trim() == button }
            val near = totals.minByOrNull { (e, _) -> if (b == null) -top(e) else abs(centerY(e) - centerY(b)) }!!
            return same(near.second!!)
        }
        val largest = shown.filter(::outside).flatMap { amounts(it.name) }.maxOrNull() ?: return false
        return same(largest)
    }

    /** The amount after a total label: itself first, then the same row's right-hand segments joined in horizontal order. */
    private fun totalOf(label: UiElement, shown: List<UiElement>): BigDecimal? {
        fun after(text: String) = TOTAL_LABELS.mapNotNull { w -> text.indexOf(w).takeIf { it >= 0 }?.let { text.substring(it + w.length) } }
            .firstNotNullOfOrNull { amounts(it).firstOrNull() }
        return after(Hant.fold(label.name).lowercase()) ?: after(Hant.fold(IrreversibleDetector.rowText(label, shown)).lowercase())
    }

    private fun currencyFree(t: String) = t.replace(THOUSANDS, "")

    /** Currency amounts, minus those right next to discount-like wording or a minus sign. */
    private fun amounts(name: String): List<BigDecimal> {
        val t = currencyFree(Hant.fold(name))
        return CURRENCY.findAll(t).filter { m ->
            val before = t.substring(maxOf(0, m.range.first - DISCOUNT_WINDOW), m.range.first)
            DISCOUNTS.none { it in before.lowercase() } && !before.trimEnd().endsWith("-")
        }.mapNotNull { m -> m.groupValues[1].ifEmpty { m.groupValues[2] }.toBigDecimalOrNull() }.toList()
    }

    private fun top(e: UiElement) = if (e.bounds.size == 4) e.bounds[1] else 0
    private fun centerY(e: UiElement) = if (e.bounds.size == 4) (e.bounds[1] + e.bounds[3]) / 2 else 0

    private fun inside(c: UiElement, p: UiElement): Boolean {
        val a = c.bounds; val b = p.bounds
        return a.size == 4 && b.size == 4 && a[0] >= b[0] && a[1] >= b[1] && a[2] <= b[2] && a[3] <= b[3]
    }


    private fun norm(s: String) = s.filterNot { it.isWhitespace() }.lowercase()

    /** "Same kind": same action, same app (or capability), same target; content does not count (file names saved and words sent may differ each time). */
    data class SameKind(val action: IrrevAction, val app: String, val target: String)

    companion object {
        fun sameKind(r: ConfirmationRequest) = SameKind(r.action, r.app, r.target.trim())

        const val MATCH_CHARS = 20
        /** Send targets must be above this line (0-999): the title bar at roughly the top 15% of the screen. */
        const val TITLE_BAND = 150
        private val NUMBER = Regex("\\d+(\\.\\d+)?")
        /**
         * IMP-160 currencies: prefix symbols (yen/yuan, dollar, euro, pound,
         * won, rupee; fullwidth included) capture group 1; trailing
         * yuan/EUR/GBP/KRW/INR/USD capture group 2. [amounts] reads either.
         */
        private val CURRENCY = Regex(
            "(?i)[¥￥$＄€£₩₹]\\s*(\\d+(?:\\.\\d+)?)|(\\d+(?:\\.\\d+)?)\\s*(?:yuan|eur|gbp|krw|inr|usd|元)[¥￥$＄€£₩₹]?",
        )
        private val THOUSANDS = Regex("(?<=\\d),(?=\\d{3}(?!\\d))")
        private val TOTAL_LABELS = IrreversibleDetector.TOTAL_LABELS
        private val DISCOUNTS = listOf("discount", "minus", "reduction", "deduction", "shipping", "coupon", "red packet", "saved", "save")
        private const val DISCOUNT_WINDOW = 12
    }
}
