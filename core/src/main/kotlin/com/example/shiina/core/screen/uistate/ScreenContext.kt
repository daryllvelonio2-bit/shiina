package com.example.shiina.core.screen.uistate

import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.tool.FAILURE_MESSAGES
import com.example.shiina.core.tool.HINT_NOT_SETTLED
import com.example.shiina.core.tool.HINT_TAP_UNCHANGED
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.refExpired
import com.example.shiina.core.tool.okObj
import com.example.shiina.core.tool.switchHint
import com.example.shiina.core.screen.vision.LocateRegistry
import com.example.shiina.core.screen.vision.Locator
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * UI state in the tool context: put there at startup by [Interfaces.attach]; surfaced tools (phone, web, and general tools that name a screen) take it from here.
 * The tool engine (core/tool) does not know these; it reaches the UI side only through [com.example.shiina.core.tool.SurfaceLayer].
 */

/** Key of the UI state in the tool context. */
internal val INTERFACES = CapabilityKey<Interfaces>("interfaces")

/** This task's UI state (the copy put in at startup). */
internal val ToolContext.interfaces: Interfaces get() = this[INTERFACES] ?: error("interfaces not attached")

/** The dispatcher's task UI state (used by the execution entry and by replay when judging from screen reads). */
internal val ToolDispatcher.interfaces: Interfaces get() = ctx.interfaces

/** Null when there is no surfaced capability (such as a text-only conversation). */
internal val ToolDispatcher.interfacesOrNull: Interfaces? get() = ctx[INTERFACES]

/** Each screen's read state, by capability id. */
internal val ToolContext.sessions: Map<String, ScreenSession> get() = interfaces.sessions

/** Which screen was operated on most recently. */
internal val ToolContext.focus: SurfaceFocus get() = interfaces.focus

/** The read state of the screen being operated on now (recorded by the dispatcher before each call from the tool's screen, see [focus]). */
internal val ToolContext.session: ScreenSession get() = sessions.getValue(focus.current.id)
internal val ToolContext.screen: ScreenPort get() = session.screen

/** The screen being operated on right now. */
internal val ToolContext.surface: Surface get() = focus.current
internal val ToolContext.lastSnapshot: ScreenSnapshot? get() = session.lastSnapshot

/** The by-sight point (@vN) found on that screen right now; cleared after any write on that screen. */
internal val ToolContext.located: LocateRegistry get() = session.located
internal val ToolContext.locatedInfo: MutableMap<String, Located> get() = session.locatedInfo

/** describe was viewed after the last write: coordinate taps during this period count as by-sight points. */
internal var ToolContext.described: Boolean
    get() = session.described
    set(v) { session.described = v }
internal val ToolContext.locator: Locator? get() = session.locator

internal fun ToolContext.clearLocated() = session.clearLocated()

/** Convert a port action result into a tool result: no change, switched to another app, and page not settled are all written into the notice; failures get an explanation by error code. */
internal fun ToolContext.action(r: ActionResult): ToolExecution = when (r) {
    is ActionResult.Ok -> {
        // Switched to another app (not a payment page the target app itself launched, etc.): the payment declaration is void
        if (r.appSwitched != null && !r.switchedByTarget) refusedPay = null
        val hints = listOfNotNull(
            HINT_TAP_UNCHANGED.takeIf { r.changed == false && !reportsEffect && r.opened == null },
            // Opened onto the user's main screen then moved back: the sentence below explains it, so do not also say it was switched away
            r.appSwitched?.takeIf { r.opened == null }?.let { switchHint(it, r.switchedByTarget) },
            HINT_NOT_SETTLED.takeIf { r.settled == false },
            r.coveredBy?.let { Feedback.format("covered_by", "pkg" to it) },
            r.opened?.let { openedHint(it) },
            // Asked by the system on the user's screen, left for the user to choose: do not say how to choose
            r.chooser?.takeIf { r.opened?.picker != true }?.let { Feedback.format("launch.chooser", "pkg" to it.packageName) },
            // When the other copy was wanted, opening the other copy needs no reminder; when what opened is not the wanted copy, say so plainly
            (r.opened?.inProfile ?: r.inProfile)?.takeIf { it == OpenedElsewhere.OTHER_PROFILE && r.requestedUser == null }?.let { Feedback["profile.other"] },
            r.requestedUser?.takeIf { r.profileUser != null && r.profileUser != it }?.let { wanted ->
                if (r.inProfile == OpenedElsewhere.MAIN_PROFILE) Feedback["profile.main_not_requested"]
                else Feedback.format("profile.copy_not_requested", "user" to "${r.profileUser}", "wanted" to "$wanted")
            },
            r.hint,
        )
        ToolExecution(okObj {
            r.changed?.let { put("changed", it) }
            r.appSwitched?.let { put("app_switched", it) }
            if (r.appSwitched != null && r.switchedByTarget) put("opened_by_target", true)
            if (r.relocated) put("relocated", true)
            r.relocatedTo?.takeIf { r.relocated }?.let { put("relocatedTo", it) }
            if (r.settled == false) put("settled", false)
            r.coveredBy?.let { put("coveredBy", it) }
            r.chooser?.let { put("chooser", it.toJson()) }
            r.opened?.let { put("opened", it.toJson()) }
            r.inProfile?.let { put("inProfile", it) }
            r.profileUser?.let { put("profileUser", it) }
            r.requestedUser?.let { wanted -> r.profileUser?.let { put("requestedCopy", it == wanted) } }
            if (hints.isNotEmpty()) put("hint", hints.joinToString(" "))
        }, changed = r.changed)
    }
    is ActionResult.Failed ->
        if (r.reason == "ref_expired") refExpired(Feedback["ref_expired"], "element_lost")
        else {
            val code = r.reason.takeIf { Regex("^[a-z][a-z0-9_]*$").matches(it) } ?: "action_failed"
            val message = FAILURE_MESSAGES[code] ?: Feedback.format("action_failed", "reason" to r.reason)
            fail(code, r.hint?.let { "$message $it" } ?: message)
        }
}

/**
 * The sentence to the model when an action opened the app onto the user's main screen: if moved back, say to continue on Shiina's screen and not tap again; when the system asks on the user's screen which one to open,
 * say it is left for the user to choose, do not tap again and do not choose for the user, and the next action will wait until the user has chosen; when the user dismissed that question or handled it by hand, say so plainly;
 * a popup the user must handle by hand (such as sign-in verification) stays on the user's screen: say not to move it back and ask the user to tap there; one left untouched on the user's screen (the user is using it),
 * say not to come back to it and ask the user to handle it.
 */
internal fun openedHint(o: OpenedElsewhere): String {
    val app = o.app ?: o.packageName
    return when {
        o.closed -> Feedback["spill.picker_closed"]
        o.byUser -> Feedback.format("spill.user_done", "app" to app)
        o.picker && o.onUserScreen -> Feedback.format("spill.user_picking", "app" to app)
        o.needsUser && o.onUserScreen -> Feedback.format("spill.user_popup", "app" to app)
        o.onUserScreen -> Feedback.format("spill.in_use", "app" to app)
        else -> Feedback.format("spill.pulled_back", "app" to app)
    }
}

/**
 * With stable refs on, first translate model refs to port refs before handing over to [act]: a retired ref returns ref_expired without executing;
 * a ref from an older screen that is still on the latest screen executes as usual and is marked relocated. The port ref is recorded separately in the run record.
 */
internal suspend fun ToolContext.withPortRef(ref: Pair<String, String>?, act: suspend (Pair<String, String>?) -> ToolExecution): ToolExecution {
    val st = session.stabilizer
    if (st == null || ref == null) return act(ref)
    val r = when (val resolved = st.resolve(ref.first, ref.second)) {
        is Resolved.Current -> resolved
        is Resolved.Stale -> return refExpired(Feedback["ref_expired"], resolved.cause.wire)
    }
    val e = act(r.portRef to r.portSnapshotId)
    val content = if (r.relocated && e.content["ok"] == JsonPrimitive(true)) JsonObject(e.content + ("relocated" to JsonPrimitive(true))) else e.content
    return ToolExecution(content, changed = e.changed, outcome = e.outcome, frame = e.frame, images = e.images,
        record = JsonObject(e.record + buildJsonObject { put("portRef", r.portRef); put("portSnapshotId", r.portSnapshotId) }))
}

/** One screen for coordinate conversion: the most recent read, reading once if never read. */
internal suspend fun ToolContext.lastOrSnapshot(): ScreenSnapshot = session.lastSnapshot ?: session.snapshot()

/** The declaration's app is validated in the current screen's terms (package name on the phone, site host name on the web). */
internal fun ToolContext.confirmTarget(app: String): String = surface.declaredTarget(app)
