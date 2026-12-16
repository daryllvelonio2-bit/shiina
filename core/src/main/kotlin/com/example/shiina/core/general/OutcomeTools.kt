package com.example.shiina.core.general

import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.FAILURE_SUBTYPES
import com.example.shiina.core.tool.Outcome
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.TAKEOVER_REASONS
import com.example.shiina.core.tool.TAKEOVER_REASON_ALIASES
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.bool
import com.example.shiina.core.tool.capField
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.okObj
import com.example.shiina.core.tool.str
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Tools for failing, asking the user, or handing over to the user: the result carries an [Outcome] for the loop. */
internal object EndNotDone : AgentTool {
    override val verb = Verb.EndNotDone
    override val label = "Explain why it could not be done"
    override val risk = Risk.Read
    override val def = ToolDef("end_not_done",
        Prompts.tool("end_not_done"),
        mapOf("message" to str("The concrete blocker, what was and was not completed, and the screen's current state."),
            "subtype" to str("Failure kind (default interaction_failed).", FAILURE_SUBTYPES),
            "recoverable" to bool("Whether a retry could still succeed (default false).")),
        listOf("message"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val m = a.str("message", max = 8000)!!
        val st = a.str("subtype") ?: "interaction_failed"
        if (st !in FAILURE_SUBTYPES) throw ArgError("subtype", "must be one of ${FAILURE_SUBTYPES.joinToString("|")}")
        val rec = a.bool("recoverable", false)
        return ToolExecution(buildJsonObject {
            put("ok", false); put("reported", true); put("subtype", st); put("recoverable", rec); put("counts_as_failure", false)
        }, outcome = Outcome.Failure(m, st, rec))
    }
}

internal object AskUser : AgentTool {
    override val verb = Verb.AskUser
    override val label = "Ask you a question"
    override val risk = Risk.Read
    override val def = ToolDef("ask_user",
        Prompts.tool("ask_user"),
        mapOf("prompt" to str("The question to show the user."),
            "options" to buildJsonObject {
                put("type", "array"); put("description", "Optional 2-8 answer choices."); put("minItems", 2); put("maxItems", 8)
                put("items", buildJsonObject { put("type", "string") })
            }),
        listOf("prompt"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val q = a.str("prompt", max = 1000)!!.trim()
        val opts = a.strList("options", 2, 8)?.map(String::trim)?.distinct()
        if (opts != null && opts.size < 2) throw ArgError("options", "must have at least 2 different choices")
        return ToolExecution(okObj { put("asked", true) }, outcome = Outcome.Input(q, opts))
    }
}

/** Hand the screen over to the user to operate themselves; must pass the lock-screen gate (the user must act on screen). */
internal object HandToUser : SurfaceAware {
    override val verb = Verb.HandToUser
    override val label = "Please take over"
    override val risk = Risk.Write
    override val withScreens = true
    override val def = ToolDef("hand_to_user",
        Prompts.tool("hand_to_user"),
        mapOf("reason" to str("Why the user is needed.", TAKEOVER_REASONS),
            "message" to str("Tell the user what to do and where the task stopped. For payment: the item, spec, quantity, the amount shown on screen and the address."),
            "item" to str("For payment: the item, spec and quantity, as shown on screen."),
            "amount" to str("For payment: the amount the user will pay, with currency, as shown on screen."),
            "address" to str("For payment: the delivery address shown on screen, if any.")),
        listOf("reason", "message"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        checkSurface(a, ctx)
        val raw = a.str("reason")!!
        val r = TAKEOVER_REASON_ALIASES[raw] ?: raw
        if (r !in TAKEOVER_REASONS) throw ArgError("reason", "must be one of ${TAKEOVER_REASONS.joinToString("|")}")
        val m = a.str("message", max = 1000)!!
        // Payment: fields the model did not write take those from the previously rejected payment declaration
        val declared = ctx.refusedPay.takeIf { r == "payment" }
        // Only for the immediately following payment takeover; unrelated payments after that do not reuse it
        if (declared != null) ctx.refusedPay = null
        val item = a.str("item", max = 10000)?.let(::capField) ?: declared?.content
        val amount = a.str("amount", max = 10000)?.let(::capField) ?: declared?.amount
        val address = a.str("address", max = 10000)?.let(::capField)
        return ToolExecution(okObj { put("handedOver", true) }, outcome = Outcome.Takeover(r, m, item, amount, address))
    }
}
