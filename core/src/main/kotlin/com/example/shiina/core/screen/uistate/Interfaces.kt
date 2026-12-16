package com.example.shiina.core.screen.uistate

import com.example.shiina.core.net.UrlHost
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.learn.replay.Anchors
import com.example.shiina.core.learn.replay.Selector
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.LOCATED_REF
import com.example.shiina.core.tool.SurfaceLayer
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.tool.ToolConfig
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.Until
import com.example.shiina.core.tool.UntilOutcome
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.argStr
import com.example.shiina.core.tool.fail
import com.example.shiina.core.tool.failCode
import com.example.shiina.core.tool.writesScreen
import com.example.shiina.core.screen.visual.Shots
import com.example.shiina.core.screen.vision.LocateResult
import com.example.shiina.core.screen.vision.Locator
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Where an action lands, given by the UI side; the execution entry's irreversibility judgment and approval only read it:
 * [args] is the parameters used for judging (when tapping a @vN found by sight, replaced with its registered coordinates and what was seen), [aimed] is the model's look (the screen read found by snapshotId,
 * or, when no id was given, the screen that coordinate conversion would use), [bySight] marks tapping a position obtained by sight, [seen] is text the vision model confirmed on re-check,
 * [readAgeMs] is how long ago that read was (null when unknown). [now] looks again right now (read only when irreversibility must be judged; registers no ref).
 */
class ActionTarget internal constructor(
    val args: JsonObject,
    val aimed: ScreenSnapshot?,
    val bySight: Boolean,
    val seen: String?,
    val readAgeMs: Long?,
    private val look: suspend () -> ScreenSnapshot?,
) {
    suspend fun now(): ScreenSnapshot? = look()
}

/** Parameter pointing at a target by description: the text an element displays, its name, or an input box's hint; a role may be added. */
const val DESCRIBED_ELEMENT = "element"
const val DESCRIBED_ROLE = "role"
/** Given together with a description, it would be unclear which to use. */
private val DESCRIBED_CONFLICTS = listOf("ref", "snapshotId", "x", "y")
/** Error code when a page dialog is pending (see DIALOG_OPEN in cap/web). */
private const val DIALOG_OPEN_CODE = "dialog_open"
/** How many to list at most when more than one matches. */
private const val DESCRIBED_LISTED = 6
/** Why a by-sight search ran but found or confirmed nothing (other cases: no frame available, cannot look). */
private val SIGHT_MISSED = setOf("not_found", "name_mismatch", "not_confirmed", "unverified_grounding", "vision_unavailable")

/** Result of finding a target by description: [Resolved] is the parameters converted to a ref together with the element found, [Failed] is the failure result given to the model. */
sealed interface Described {
    /**
     * [note]: a note attached to the action result when matched by prefix or containment (what was described, what actually matched); null for an exact match.
     * [element] null: not in the tree, a point found by sight (parameters converted to @vN).
     */
    class Resolved(val args: JsonObject, val element: UiElement?, val note: JsonObject? = null) : Described
    class Failed(val result: ToolExecution) : Described
}

/**
 * UI state shared by the surfaced capabilities in one task (phone, web): one screen-read state per screen, which screen is being operated on, the action target for the execution entry, and the target and anchor routes need.
 * Around every call, the dispatcher does the UI-side finishing through it (look before the action, compute the actual effect, attach the post-action UI, clear by-sight points);
 * Neither the dispatcher nor the core loop knows it; they reach it only through [SurfaceLayer]. At startup [attach] puts it in the tool context, and surfaced tools take it from there.
 */
internal class Interfaces(
    surfaces: List<Surface>,
    stableRefs: Boolean,
    private val config: ToolConfig,
    val shots: Shots,
    /** Most recently read UI text (shared across screens); text read after an action that is identical to it is not recorded again. */
    lastRead: () -> String?,
) : SurfaceLayer {
    companion object {
        /**
         * This task's UI state: [surfaces] are the screens with attached ports, [stableRefs] when on uses stable refs across screen reads (always on when actions carry their own screen and elements first).
         * Put into [ctx]; surfaced tools take it from there.
         */
        fun attach(ctx: ToolContext, surfaces: List<Surface>, stableRefs: Boolean): Interfaces =
            Interfaces(surfaces, stableRefs || ctx.config.inlineScreen || ctx.config.adaptiveVision, ctx.config, ctx.shots) {
                ctx.evidence.recentReads.lastOrNull()
            }.also { ctx[INTERFACES] = it }
    }

    val focus = SurfaceFocus(surfaces)
    val sessions: Map<String, ScreenSession> = focus.surfaces.associate { s ->
        s.id to ScreenSession(s, stableRefs, config.visionEnabled, config.recordFrames, lastRead, shots, config.vision, config.adaptiveVision)
    }
    private val gateView = GateView()

    suspend fun checkAppAccess(tool: AgentTool?, after: Boolean = false) {
        if (tool == null || tool.offScreen || tool.capability !in sessions || tool.verb == Verb.ListApps) return
        sessionFor(tool).checkAppAccess(current = after || tool.verb !in APP_TARGET_VERBS)
    }

    /** The screen-read state of the screen being operated on right now. */
    val session: ScreenSession get() = sessions.getValue(focus.current.id)

    override val current: String get() = focus.current.id

    override fun enter(id: String?) = focus.enter(id)

    override fun leave(succeeded: Boolean) = focus.leave(succeeded)

    /** When on, take the target element and anchor before a write executes (set by the loop when replay is enabled). */
    override var captureTargets: Boolean = false

    /** The screen-read state of tool [tool]'s screen; when not a screen tool, the most recently operated one. */
    private fun sessionFor(tool: AgentTool?): ScreenSession = tool?.capability?.let(sessions::get) ?: session

    /** Which screen this tool acts on; null when not a screen tool. */
    override fun surfaceOf(tool: AgentTool?): String? = tool?.capability?.takeIf { it in sessions }

    /**
     * A tool operating this screen with another screen's ref: the result is wrong_surface, stating which screen the ref belongs to and which tool to use.
     * Null when the ref's screen cannot be recognized (expired long ago, mistyped); hand it to the tool as usual (treated as expired).
     */
    override fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution? {
        val own = tool.capability?.let(sessions::get) ?: return null
        val sid = args.argStr("snapshotId") ?: return null
        if (own.owns(sid)) return null
        val owner = sessions.values.firstOrNull { it.owns(sid) }
            ?: sessions.values.firstOrNull { s -> sid.startsWith(s.surface.family.snapshotPrefix) && sid.drop(s.surface.family.snapshotPrefix.length).firstOrNull()?.isDigit() == true }
            ?: return null
        if (owner === own) return null
        val ownerId = owner.surface.id
        return fail("wrong_surface", Feedback.format("wrong_surface",
            "id" to sid, "owner" to ownerId, "tool" to tool.name, "surface" to own.surface.id,
            "instead" to (tools.counterpart(tool.name, ownerId) ?: tools.nameOf(Verb.Observe, ownerId) ?: ownerId),
            "observe" to (tools.nameOf(Verb.Observe, own.surface.id) ?: tool.name)))
    }

    /** What is done on the UI side before a call: the route's target, and a look before any UI-changing action. Finished by [finish]. */
    private class Prep(
        val session: ScreenSession,
        val probe: ScreenSession.EffectProbe?,
        val aimed: Pair<UiElement?, List<Int>?>?,
        val playback: com.example.shiina.core.run.record.PlaybackCapture? = null,
    ) {
        /** This call's actual effect (effect) is reported by the UI side. */
        val reportsEffect: Boolean get() = probe != null
    }

    override suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution): ToolExecution {
        if (tool.offScreen || tool.verb == Verb.ListApps) return body(false)
        // Launching by target may leave a restricted app; the old page is not captured then, and only the allowed page is attached after launch.
        if (tool.verb in APP_TARGET_VERBS) {
            val raw = body(false)
            return finish(tool, args, Prep(session, null, null), raw, inlineScreen)
        }
        val prep = prepare(tool, args)
        return finish(tool, args, prep, body(prep.reportsEffect), inlineScreen)
    }

    private suspend fun prepare(tool: AgentTool, o: JsonObject): Prep {
        val session = this.session
        gateView.capture = if (captureTargets && tool.routable) gateView.captureTarget(session, tool.verb, o) else null
        // UI-changing actions: look first (element table + frame), then compute the actual effect after
        val probe = if (tool.reportsEffect) session.probe(o.argStr("snapshotId")) else null
        val aimed = probe?.let { effectTarget(session, tool.verb, o, it.before) }
        val playback = if (config.recordFrames && tool.writesScreen) {
            val frame = session.playbackFrame()
            val checked = gateView.gateArgs(session, tool.verb, o)
            val snap = gateView.snapshotFor(session, o) ?: probe?.before
            val element = aimed?.first ?: snap?.elements?.firstOrNull { it.ref == o.argStr("ref") }
            com.example.shiina.core.run.record.PlaybackCapture(frame, null,
                com.example.shiina.core.run.record.PlaybackMark.of(tool.verb, checked, element, snap))
        } else null
        return Prep(session, probe, aimed, playback)
    }

    /** When the call is not on the UI (or never reached [prepare]): no route target is kept. */
    override fun skip() { gateView.capture = null }

    /**
     * After a call: successful actions attach the UI diff per [inlineScreen]; frames are attached per the observation policy, and the actual effect is reported back;
     * after this screen was touched (failed actions count, ones rejected for bad parameters without executing do not), by-sight points from before on this screen are no longer trustworthy.
     */
    private suspend fun finish(tool: AgentTool, o: JsonObject, prep: Prep, raw: ToolExecution, inlineScreen: Boolean): ToolExecution {
        val session = prep.session
        session.probeDone()
        val readsAtAction = session.reads
        var result = raw
        val ok = result.content["ok"] == JsonPrimitive(true)
        if (inlineScreen && tool.showsScreenAfter && ok) result = session.withScreen(result)
        // In the old mode the vision main model looks at the post-action frame directly; in tiered mode a frame is only added when the UI diff or the next observe needs it.
        if (tool.showsScreenAfter && ok && !config.adaptiveVision && result.images.isEmpty() && "screen" !in result.content) result = session.withFrame(result)
        val probe = prep.probe
        val aimed = prep.aimed
        if (ok && probe != null && aimed != null) {
            val typed = if (tool.verb == Verb.TypeText) o.argStr("text") else null
            result = session.withEffect(result, probe, tool.verb, readsAtAction, aimed.first, aimed.second, typed)
        }
        // The pre-action place is used for attribution; opening apps and web pages reads the destination each of them returns.
        if (ok && tool.verb != Verb.LaunchApp && tool.verb != Verb.Navigate) {
            probe?.before?.let { before ->
                val location = if (before.web != null) UrlHost.of(before.web.url)?.let { "actionSite" to JsonPrimitive(it) }
                else (before.packageName ?: before.unreadableApp)?.let { "actionApp" to JsonPrimitive(it) }
                if (location != null) result = result.with(record = JsonObject(result.record + location))
            }
        }
        if (tool.writesScreen && result.content["error"] != JsonPrimitive("invalid_arguments")) session.clearLocated()
        if (config.recordFrames && tool.writesScreen && result.content["error"] != JsonPrimitive("invalid_arguments")) {
            // Re-check the current page's permission and screenshot-protection state; capture only the screen this action was on.
            result = result.with(playback = com.example.shiina.core.run.record.PlaybackCapture(
                prep.playback?.before, result.frame ?: result.image ?: session.playbackFrame(), if (ok) prep.playback?.mark else null))
        }
        return result
    }

    /**
     * Target used to judge the effect: for ref actions, that element in the model's screen; for typing/clearing without a ref, the input box focused before the action;
     * the frame region is the target's bounds, and for coordinate actions (including by-sight points) a small area around the landing point. Neither gives (null, null).
     */
    private fun effectTarget(session: ScreenSession, verb: Verb, o: JsonObject, before: ScreenSnapshot?): Pair<UiElement?, List<Int>?> {
        val ref = o.argStr("ref")?.takeIf { !LOCATED_REF.matches(it) }
        val el = when {
            ref != null -> gateView.snapshotFor(session, o)?.elements?.firstOrNull { it.ref == ref }
            verb == Verb.TypeText || verb == Verb.ClearText -> before?.elements?.firstOrNull { it.focused && it.editable }
            else -> null
        }
        fun num(a: JsonObject, k: String) = (a[k] as? JsonPrimitive)?.takeIf { !it.isString }?.content?.toDoubleOrNull()?.toInt()
        val point = gateView.gateArgs(session, verb, o).let { a -> num(a, "x")?.let { x -> num(a, "y")?.let { y -> x to y } } }
        val region = el?.bounds?.takeIf { it.size == 4 } ?: point?.let { (x, y) ->
            val d = EffectTuning.POINT_REGION
            listOf((x - d).coerceAtLeast(0), (y - d).coerceAtLeast(0), (x + d).coerceAtMost(999), (y + d).coerceAtMost(999))
        }
        return el to region
    }

    /**
     * Tapping or typing by description ([DESCRIBED_ELEMENT] parameter, with no ref or coordinates): re-read one screen now (registering refs), find the unique matching element,
     * convert the parameters to its ref + snapshotId, after which judgment, approval, execution, and verification proceed exactly as for a ref action.
     * When typing and the tree is missing a piece or unusable with no matching input box in it, search by sight instead (see [bySight]).
     * Null for calls that are not of this kind; when nothing matches, several match, or parameters conflict, return a failure result to the model without executing.
     */
    suspend fun described(tool: AgentTool?, args: JsonObject): Described? {
        val verb = tool?.verb
        if (verb != Verb.Tap && verb != Verb.TypeText) return null
        val session = tool.capability?.let(sessions::get) ?: return null
        val text = args.argStr(DESCRIBED_ELEMENT)
        if (text == null) {
            if (DESCRIBED_ROLE in args) return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ROLE: only used together with $DESCRIBED_ELEMENT"))
            return null
        }
        DESCRIBED_CONFLICTS.firstOrNull { it in args }?.let {
            return Described.Failed(fail("invalid_arguments", "$DESCRIBED_ELEMENT: give either $DESCRIBED_ELEMENT or $it, not both"))
        }
        val role = args.argStr(DESCRIBED_ROLE)?.trim()?.ifEmpty { null }
        // A screen read internally: the model never saw it, so it does not count as read by the model (it does not clear "the screen in hand is stale"); this screen is kept as the "before" state for the following action
        val snap = screenAttempt { session.snapshot(internal = true) }
            ?: return Described.Failed(fail("screen_unavailable", Feedback["screen_unavailable"]))
        // A page dialog is pending: the page is stalled and nothing can be tapped
        if (snap.web?.dialog != null) {
            session.clearPrimed()
            return Described.Failed(failCode(DIALOG_OPEN_CODE))
        }
        val observe = session.surface.family.tool("observe")
        val shown = text.trim().take(80)
        val m = DescribedTarget.match(snap.elements, ElementQuery(text, role, field = verb == Verb.TypeText))
        if (m !is DescribedMatch.Found) session.clearPrimed()
        return when (m) {
            is DescribedMatch.Found -> Described.Resolved(
                JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                    mapOf("ref" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
                m.element,
                // Not an exact name match: state honestly which element the description matched
                if (m.exact) null else JsonObject(mapOf("resolvedFrom" to JsonPrimitive(shown), "matched" to JsonPrimitive(m.element.name.take(80)),
                    "matchedRef" to JsonPrimitive(m.element.ref), "snapshotId" to JsonPrimitive(snap.snapshotId))),
            )
            is DescribedMatch.Ambiguous -> Described.Failed(fail("element_ambiguous", Feedback.format("described.ambiguous",
                "text" to shown, "count" to m.candidates.size, "snapshot" to snap.snapshotId,
                "candidates" to m.candidates.take(DESCRIBED_LISTED).joinToString("; ") { e ->
                    val near = DescribedTarget.neighbour(e, snap.elements)?.let { " near \"${it.take(30)}\"" }.orEmpty()
                    val off = if (DescribedTarget.usable(e, verb == Verb.TypeText)) "" else " (not actionable)"
                    "${e.ref} ${e.role} \"${e.name.take(40)}\" at ${e.bounds}$near$off"
                })))
            DescribedMatch.None -> {
                // Typing while this screen's tree is missing a piece or unusable: no match in the tree does not mean there is none on screen, so search by sight for this box instead
                val locator = session.locator
                val named = DescribedTarget.match(snap.elements, ElementQuery(text, role)) as? DescribedMatch.Found
                val unexposedField = named?.exact == true && !named.element.role.endsWith("Button", ignoreCase = true)
                if (verb == Verb.TypeText && locator != null && (session.treeBlind(snap) || unexposedField)) bySight(session, locator, args, shown)
                else Described.Failed(fail("element_not_found", Feedback.format("described.none",
                    "text" to shown, "role" to (role?.let { " with role $it" } ?: ""), "observe" to observe)))
            }
        }
    }

    /**
     * Find the input box pointed to by description by sight (the same checks as find_visually: red-box re-check, marking uncorroborated ones), converting the parameters to the found @vN:
     * Afterwards, exactly as when the model passes @vN itself: first verify the frame has not changed and put that tap through the irreversibility judgment, then after pasting verify by on-screen text whether it landed.
     */
    private suspend fun bySight(session: ScreenSession, locator: Locator, args: JsonObject, shown: String): Described =
        when (val r = locator.locate(shown, null)) {
            // Looked but found nothing (or the by-sight look itself failed): use different wording or give a point; when no frame is available or looking is impossible (protected, app not opened yet), follow find_visually's explanation
            is LocateResult.NotFound -> Described.Failed(fail("element_not_found", Feedback.format("described.not_seen",
                "text" to shown, "reason" to r.reason,
                "next" to if (r.reason in SIGHT_MISSED) Feedback["described.not_seen.retry"] else r.message)))
            is LocateResult.Found -> {
                session.locatedInfo[r.ref] = Located(shown, null, r.seen, r.unverified)
                Described.Resolved(
                    JsonObject(args.filterKeys { it != DESCRIBED_ELEMENT && it != DESCRIBED_ROLE } +
                        mapOf("ref" to JsonPrimitive(r.ref), "snapshotId" to JsonPrimitive(r.snapshotId))),
                    null,
                    JsonObject(listOfNotNull("resolvedFrom" to JsonPrimitive(shown), "foundBySight" to JsonPrimitive(true),
                        r.seen?.let { "seen" to JsonPrimitive(it) }).toMap()),
                )
            }
        }

    /** This step's target as seen by the execution entry (see [ActionTarget]); read-only, executing no action. */
    fun actionTarget(tool: AgentTool?, args: JsonObject): ActionTarget {
        val session = sessionFor(tool)
        val verb = tool?.verb
        val checked = gateView.gateArgs(session, verb, args)
        return ActionTarget(checked, gateView.snapshotFor(session, checked), gateView.visionSourced(session, verb, args),
            gateView.confirmedSeen(session, verb, args), snapshotAgeMs(args.argStr("snapshotId")), ::peek)
    }

    /** How many milliseconds ago that read was; null when not among any screen's recent reads. */
    private fun snapshotAgeMs(snapshotId: String?): Long? = sessions.values.firstNotNullOfOrNull { s ->
        s.recentSnapshots.firstOrNull { it.snapshotId == snapshotId }?.let { snap -> s.readAt[snap.snapshotId]?.let { System.currentTimeMillis() - it } }
    }

    /** That screen read (found by tool [tool]'s screen and the snapshotId in the parameters); null when not among the recent reads. */
    fun snapshotFor(tool: AgentTool?, args: JsonObject): ScreenSnapshot? = gateView.snapshotFor(sessionFor(tool), args)

    /** For the run record: the model ref's current port ref; empty when stable refs are off, there is no @eN, or the ref has expired. */
    override fun portRecord(tool: AgentTool?, args: JsonObject): JsonObject = gateView.portRecord(sessionFor(tool), args)

    /** When the last call was a write, its target element (null when absent or unrecognized) and pre-action anchor; otherwise null. */
    fun lastActionTarget(): Pair<Selector?, Anchors>? = gateView.capture?.let { it.target to it.before }

    /** The screen before the last write was protected by the system against screenshots. */
    fun lastActionProtected(): Boolean = gateView.capture?.snapshot?.protected == true

    /** Read one screen now, after the last write (registering no refs), and take text that newly appeared after the action; null when the last call was not a write or nothing could be read. */
    suspend fun actionAfter(): Anchors? {
        if (gateView.capture == null) return null
        return peek()?.let(::anchorsAfter)
    }

    /** As above, using the post-action screen the caller already read. */
    fun anchorsAfter(after: ScreenSnapshot): Anchors? = gateView.anchorsAfter(after)

    /** Re-read the most recently operated screen now, registering no refs and not changing the model's screen; null when unreadable. */
    suspend fun peek(): ScreenSnapshot? = session.peek()

    /** Wait for the most recently operated screen to settle, at most [timeoutMs]; return as usual even when its state cannot be read. */
    override suspend fun settle(timeoutMs: Long) {
        screenAttempt { session.screen.waitStable(timeoutMs) }
    }

    /** One frame (the original image) of the most recently operated screen now, with its frame id, registered for look-back; protected pages and payment pages are not captured, and null when capture fails. */
    override suspend fun visibleText(): List<String> = peek()?.elements?.map { it.name }.orEmpty()

    override suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome =
        UntilWait(session.screen, ::peek, clock, interrupted).run(until)

    override suspend fun imageNow(): Pair<ByteArray, Int>? = session.currentFrame()

    /** A screen sent after an action when the main model can see images: frame and element table are from the same moment; null when no app is on screen yet. */
    override suspend fun viewNow(): ToolDispatcher.Glance? = session.currentView()

    /** Which screen reads the model can still see right now (after trimming and compression); when a diff's base is not among them, send the full text. */
    override fun setVisible(ids: Set<String>) { sessions.values.forEach { it.visible = ids } }

    /** This screen's current variant as written in the run state (a web page's mobile or desktop variant); null when absent or unreadable. */
    override suspend fun mode(): String? = focus.surfaces.firstNotNullOfOrNull { it.mode }?.invoke()
}

private val APP_TARGET_VERBS = setOf(Verb.LaunchApp, Verb.OpenLink, Verb.ShareText, Verb.SetAlarm, Verb.SetTimer, Verb.ShowAlarms, Verb.AddCalendarEvent)
