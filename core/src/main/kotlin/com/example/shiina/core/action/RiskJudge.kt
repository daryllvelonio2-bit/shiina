package com.example.shiina.core.action

import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.safety.gate.Irreversible
import com.example.shiina.core.safety.gate.IrreversibleDetector
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import com.example.shiina.core.tool.Verb

/**
 * An action's risk. [hit] is the irreversible judgment's result (null when not judged or no match); [screen] is the screen the judgment is based on, read only when needed.
 * After a tool declares its own risk, only its implementation changes; judgment and approval stay unchanged.
 */
fun interface RiskJudge {
    fun assess(verb: Verb?, hit: Irreversible?, screen: () -> ScreenSnapshot?): Risk
}

/** Graded by the existing irreversible judgment and screen-read signals; whether it spends money is decided by the action category and the amount payable on screen, not by app. */
object ClassifiedRisk : RiskJudge {
    /** Actions that change something on screen; other write operations (back, swipe, open an app, open a URL) only move between screens. */
    private val CHANGE_VERBS = setOf(Verb.Tap, Verb.TypeText, Verb.ClearText, Verb.PressKey, Verb.Upload, Verb.Interact)

    /** This action changes something on screen (not merely moving between screens); irreversible and outward actions are also produced by these kinds of actions. */
    fun changesState(verb: Verb?): Boolean = verb in CHANGE_VERBS

    override fun assess(verb: Verb?, hit: Irreversible?, screen: () -> ScreenSnapshot?): Risk {
        val level = when (hit?.action) {
            null -> if (verb in CHANGE_VERBS) ActionRisk.Change else ActionRisk.Read
            IrrevAction.send, IrrevAction.submit -> ActionRisk.External
            IrrevAction.pay, IrrevAction.order, IrrevAction.delete -> ActionRisk.Irreversible
            IrrevAction.other -> ActionRisk.Unknown
        }
        if (hit == null) return Risk(level)
        // Only actions that actually pay money out count as payment: payment kinds (pay, transfer, top up, red packet) and order kinds (place order, submit order, checkout) always count;
        // an unclear confirmation counts only if this screen shows an amount payable (total, payment panel); sends and submits (including free reservations/sign-ups, cancel order, refund),
        // and deletes (including removing one item from the cart) never spend money and do not count.
        val payment = when (hit.action) {
            IrrevAction.pay, IrrevAction.order -> true
            IrrevAction.send, IrrevAction.submit, IrrevAction.delete -> false
            IrrevAction.other -> screen()?.let(IrreversibleDetector::hasPayableAmount) == true
        }
        return Risk(level, payment)
    }

    /** Which element the action lands on: by ref for ref actions, the focused input field for typing, and the smallest element containing the point for coordinate taps. */
    fun target(verb: Verb?, args: JsonObject, s: ScreenSnapshot): UiElement? {
        fun str(k: String) = (args[k] as? JsonPrimitive)?.contentOrNull
        str("ref")?.let { ref -> return s.elements.firstOrNull { it.ref == ref } }
        if (verb == Verb.TypeText || verb == Verb.ClearText) return s.elements.firstOrNull { it.focused && it.editable }
        val x = str("x")?.toDoubleOrNull() ?: return null
        val y = str("y")?.toDoubleOrNull() ?: return null
        return s.elements.filter { e -> e.bounds.size == 4 && x >= e.bounds[0] && x <= e.bounds[2] && y >= e.bounds[1] && y <= e.bounds[3] }
            .minByOrNull { (it.bounds[2] - it.bounds[0]).toLong() * (it.bounds[3] - it.bounds[1]) }
    }
}
