package com.example.shiina.core.general

import com.example.shiina.core.safety.gate.ConfirmationRequest
import com.example.shiina.core.safety.gate.IrrevAction
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.CONFIRM_ACTIONS
import com.example.shiina.core.tool.CONFIRM_FIELD_MAX
import com.example.shiina.core.tool.HINT_PAYMENT_TAKEOVER
import com.example.shiina.core.tool.Outcome
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.capField
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.okObj
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.put
import com.example.shiina.core.screen.uistate.confirmTarget
import com.example.shiina.core.screen.uistate.focus
import com.example.shiina.core.screen.uistate.lastSnapshot
import com.example.shiina.core.screen.uistate.session

/**
 * Ask the user to agree before the step that really pays (placing an order, checking out, submitting when a payable amount is on screen, etc.); this is the only on-screen action that requires asking. Payment itself is not done here; the user pays by hand.
 * The foreground check of the declaration uses a screen re-read right now (no ref is registered, and the model's refs are untouched).
 */
internal object RequestConfirmation : SurfaceAware {
    override val verb = Verb.RequestConfirmation
    override val label = "Please confirm"
    override val risk = Risk.Read
    override val def = ToolDef("request_confirmation",
        Prompts.tool("request_confirmation"),
        mapOf(
            "action" to str("Kind of action that pays the money (order for placing an order or checking out).", CONFIRM_ACTIONS),
            "target" to str("Who or where the money goes (shop, seller, service), as shown on screen. At most $CONFIRM_FIELD_MAX characters."),
            "content" to str("What is bought: item, spec, quantity. At most $CONFIRM_FIELD_MAX characters."),
            "amount" to str("Amount and currency the user will pay, as shown on screen."),
            "app" to str(APP_NOTE),
        ), listOf("action", "target", "content", "amount", "app"))

    /** What to write for the app parameter follows this task's screens: with one screen, write that screen's wording; with several, write one sentence each. */
    override fun def(ctx: ToolContext): ToolDef {
        val base = super.def(ctx)
        val surfaces = ctx.focus.surfaces
        val how = if (surfaces.size == 1) surfaces.single().targetNote
        else surfaces.joinToString("; ") { "on the ${it.id} screen, ${it.targetNote}" }
        return ToolDef(base.name, base.description, base.props + ("app" to str("$APP_NOTE: $how.")), base.required)
    }

    private const val APP_NOTE = "Where the action happens, as on screen now"

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        checkSurface(a, ctx)
        val action = a.str("action")!!.trim()
        val kind = IrrevAction.entries.firstOrNull { it.name == action }
            ?: throw ArgError("action", "must be one of ${CONFIRM_ACTIONS.joinToString("|")}")
        if (kind == IrrevAction.pay) {
            ctx.refusedPay = ConfirmationRequest(kind, capField(a.str("target", max = 10000)!!), capField(a.str("content", max = 10000)!!),
                a.str("amount", max = 10000)?.let(::capField), a.str("app")!!.trim())
            return fail("payment_requires_takeover", HINT_PAYMENT_TAKEOVER)
        }
        // Only spending money requires asking: an operation with no ascertainable amount needs no request, just do it
        if (a.str("amount")?.any(Char::isDigit) != true) throw ArgError("amount",
            "required: the total the user will pay, as shown on screen. An action that pays no money (a free booking or sign-up, a cancellation, a refund) needs no approval: do it directly")
        val app = ctx.confirmTarget(a.str("app")!!.trim())
        val req = ConfirmationRequest(
            kind, capField(a.str("target", max = 10000)!!), capField(a.str("content", max = 10000)!!),
            a.str("amount", max = 10000)?.let(::capField), app,
        )
        val fg = ctx.session.peek()?.packageName ?: ctx.lastSnapshot?.packageName
        return ToolExecution(okObj { put("asked", true) }, outcome = Outcome.Confirm(req, fg))
    }
}
