package com.example.shiina.core.action

/** How sub-step screens are stored: handed to the caller (model single steps store in their own order), stored on the spot only if the UI changed, or not stored. */
enum class Frames { Caller, WhenChanged, None }

/** Who the blocked explanation is written for: the model (explanations and confirmation flow), page scripts (the error the script receives), or the caller itself by code. */
enum class RefusalStyle { Model, Script, Code }

/**
 * Where one origin intentionally differs from the others is written only here; the execution order itself is the same for every origin.
 * [source] is the source in the run record.
 */
data class OriginPolicy(
    val source: String,
    /** Can allow payment using the user's consent; other origins stop at payment and hand back to the model, never assuming the user consented. */
    val usesGrant: Boolean,
    /** Judge irreversibility even without a configured confirmation gate: stop on a sub-step match rather than relying on a gate. */
    val judgeWithoutGate: Boolean,
    /** No element found to tap: true means do not execute; false means allow but leave a trace. */
    val refuseUnresolved: Boolean,
    /** Just waited at the lock-screen gate before the caller read the screen (a replay must check against the screen after the wait), so do not wait again before execution. */
    val gatedByCaller: Boolean,
    /** Reads are counted only within their own call, at most warning and never stopping the task (polling reads in page scripts). */
    val isolatedReads: Boolean,
    /** An action waits at most this long, then is handed back as action_timeout (the action did not finish; the caller reads the screen first, then continues). */
    val actionCapMs: Long,
    /** Once started, an action is finished and recorded (not cancellable): a page-script timeout or task cancellation must not cut it off halfway. */
    val finishOnceStarted: Boolean = false,
    val frames: Frames,
    /** The target element and before/after anchors needed to record the route (when replay recording is on). */
    val routeTargets: Boolean,
    /** A call blocked by a confirmation gate is itself the result handed to the model; record it in the run record as usual. */
    val recordsRefusal: Boolean,
    val refusals: RefusalStyle,
)

/** Where an action comes from; [step] is the loop round it belongs to. */
sealed interface Origin {
    val step: Int
    val policy: OriginPolicy

    /** One tool call by the model. */
    data class Model(override val step: Int) : Origin {
        override val policy get() = MODEL
    }

    /** One step in do_steps. */
    data class Batch(override val step: Int) : Origin {
        override val policy get() = BATCH
    }

    /** One `shiina.*` action in a web_script. */
    data class Script(override val step: Int) : Origin {
        override val policy get() = SCRIPT
    }

    /** One step of an experience replay (the model is not called). */
    data object Replay : Origin {
        override val step = 0
        override val policy get() = REPLAY
    }

    /** A low-level tool call from the MCP server; there is no model, but it must still go through the same execution entry point. */
    data class McpTool(override val step: Int) : Origin {
        override val policy get() = MCP_TOOL
    }

    companion object {
        /** The limit for one page-script action: opening a URL waits at most 20 seconds for loading, leaving headroom to wait for the page to settle. */
        const val SCRIPT_ACTION_CAP_MS = 40_000L
        /**
         * The total time limit for one action from other origins: it only catches actions that hang and have no limit of their own. It must exceed the tool with the longest built-in limit (a sandbox command's timeoutSec is at most 600 seconds,
         * waiting for another task to release an app at most 180 seconds), so it does not cut them off early; time spent waiting for the user (follow-ups, takeover, confirmation) is not inside the action and is not limited by it.
         */
        const val ACTION_CAP_MS = 11 * 60_000L

        // Only model single steps may allow payment with the user's consent; other origins stop at payment and hand back
        private val MODEL = OriginPolicy(
            "model", usesGrant = true, judgeWithoutGate = false, refuseUnresolved = false,
            gatedByCaller = false, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.Caller, routeTargets = true,
            recordsRefusal = true, refusals = RefusalStyle.Model,
        )
        private val BATCH = OriginPolicy(
            "batch", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true,
            gatedByCaller = false, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.WhenChanged, routeTargets = true,
            recordsRefusal = false, refusals = RefusalStyle.Code,
        )
        // A script is a program on the web page and cannot be replayed as one route step
        private val SCRIPT = OriginPolicy(
            "script", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true,
            gatedByCaller = false, isolatedReads = true, actionCapMs = SCRIPT_ACTION_CAP_MS, finishOnceStarted = true, frames = Frames.WhenChanged, routeTargets = false,
            recordsRefusal = false, refusals = RefusalStyle.Script,
        )
        // Replays match model single steps: no judgment when no confirmation gate is configured
        private val REPLAY = OriginPolicy(
            "replay", usesGrant = false, judgeWithoutGate = false, refuseUnresolved = true,
            gatedByCaller = true, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.None, routeTargets = true,
            recordsRefusal = false, refusals = RefusalStyle.Code,
        )
        private val MCP_TOOL = OriginPolicy(
            "mcp_tool", usesGrant = false, judgeWithoutGate = true, refuseUnresolved = true,
            gatedByCaller = false, isolatedReads = false, actionCapMs = ACTION_CAP_MS, frames = Frames.None, routeTargets = false,
            recordsRefusal = true, refusals = RefusalStyle.Code,
        )
    }
}

/** The initiator of an action. Origin is kept as the name used by existing callers; RunOrigin only says where this run comes from. */
typealias Invoker = Origin
