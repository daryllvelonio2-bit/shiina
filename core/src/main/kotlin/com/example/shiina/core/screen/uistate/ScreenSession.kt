package com.example.shiina.core.screen.uistate

import com.example.shiina.core.tool.StepTimer
import com.example.shiina.core.tool.ToolDispatcher
import com.example.shiina.core.screen.visual.FrameDiff
import com.example.shiina.core.screen.visual.FrameGrid
import com.example.shiina.core.screen.visual.Recall
import com.example.shiina.core.screen.visual.Shots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt
import com.example.shiina.core.screen.vision.LocateRegistry
import com.example.shiina.core.screen.vision.Locator
import com.example.shiina.core.screen.vision.VisionService
import com.example.shiina.core.screen.observation.InputHints
import com.example.shiina.core.screen.observation.Look
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.screen.observation.Trust
import com.example.shiina.core.prompt.Feedback
import com.example.shiina.core.tool.HINT_PROTECTED
import com.example.shiina.core.tool.HINT_DISPLAY_CAPTURE
import com.example.shiina.core.tool.MAX_READ_CHARS
import com.example.shiina.core.tool.NOTE_CHANGED_DURING_READ
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.okObj
import com.example.shiina.core.net.UrlHost

internal const val MAX_ELEMENTS = 200
/** Phone screen reads keep at most this many elements; overflow is reported by the existing truncated count. */
internal const val PHONE_MAX_ELEMENTS = 280
/** How many diffs may follow one full screen at most. */
private const val MAX_CHAIN_DIFFS = 5
/** Cap on waiting for the UI to settle before reading after a write. */
private const val INLINE_SETTLE_MS = 1500L
/** OCR supplements screen reading and must not block the next model call indefinitely. */
private const val OCR_WAIT_MS = 2000L
/** When the tree is inadequate, on-screen text is the main material: wait a bit longer (the port must wait for the frame to settle before recognizing). */
private const val OCR_WAIT_POOR_MS = 5000L
/** Irreversibility judgment finds elements by the read a ref belongs to, so keep the recent reads. */
private const val RECENT_SNAPSHOTS = 8
/** How many issued snapshotIds to remember. */
private const val ISSUED_MEMORY = 256
/** Maximum length of the "limit reached" sentence kept in results. */
private const val LIMIT_TEXT_MAX = 120
/** When a read gives an empty tree at once, wait this long and re-read: a window just switched away, a redraw in progress, or accessibility not yet emitting nodes can all leave this screen temporarily empty. */
private const val BLANK_RETRY_MS = 300L

/** One point found by find_visually: what was searched for, the given original text, and what the vision model saw; irreversibility judgment looks at all of these. [unverified]: sight-only, uncorroborated. */
internal class Located(val target: String, val text: String?, val seen: String?, val unverified: Boolean = false)

/**
 * One screen's read state: stable refs, the screens and diff chain the model most recently received, recent reads, and by-sight points. One per screen,
 * and each set of screen tools uses only its own copy; frame ids and look-back are shared across screens ([shots]).
 */
internal class ScreenSession(
    val surface: Surface,
    stableRefs: Boolean,
    private val recordFrames: Boolean,
    /** Most recently read UI text (shared across screens); text read after an action that is identical to it is not recorded again. */
    private val lastRead: () -> String?,
    val shots: Shots,
    vision: VisionService? = null,
    private val adaptiveVision: Boolean = false,
) {
    /** Phone results are capped at [PHONE_MAX_ELEMENTS] so large pages do not flood the prompt; web pages keep [MAX_ELEMENTS]. */
    private val modelElementsLimit get() = if (surface.id == "phone") PHONE_MAX_ELEMENTS else MAX_ELEMENTS
    val screen: ScreenPort get() = surface.screen
    private var textOnlyDepth = 0

    /** Composite phone commands keep only text and state internally; images are requested by the model when needed. */
    suspend fun <T> textOnly(block: suspend () -> T): T {
        textOnlyDepth++
        try { return block() } finally { textOnlyDepth-- }
    }

    val stabilizer = if (stableRefs) RefStabilizer(surface.family.snapshotPrefix) else null
    /** The screen the model most recently received (from observe or a write result's screen), the diff base. */
    private var shown: ModelSnapshot? = null
    /** SnapshotIds of the most recent full screen and each diff after it: a diff is only readable through this whole chain, and a missing link means sending the full text. */
    private val chain = mutableListOf<String>()
    /** SnapshotIds of reads the model can still see right now; null means the loop has not said yet (all visible). */
    var visible: Set<String>? = null
    var lastSnapshot: ScreenSnapshot? = null
    val recentSnapshots = ArrayDeque<ScreenSnapshot>()
    val readAt = mutableMapOf<String, Long>()
    /** SnapshotIds this screen has issued (kept longer than [RECENT_SNAPSHOTS]: the model may use a much older one). */
    private val issued = object : LinkedHashMap<String, Unit>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Unit>?) = size > ISSUED_MEMORY
    }

    /** Points find_visually found on this screen (@vN); cleared after any write on this screen. */
    val located = LocateRegistry()
    val locatedInfo = mutableMapOf<String, Located>()
    /** describe was viewed after the last write: coordinate taps during this period count as by-sight points. */
    var described = false
    val locator = vision?.let { Locator(screen, it, located, surface.family) }

    fun clearLocated() { located.clear(); locatedInfo.clear(); described = false }

    private var accessRevision = screen.appAccess.current().revision

    suspend fun checkAppAccess(current: Boolean = true) {
        val state = screen.appAccess.current()
        if (state.revision != accessRevision) {
            clearLocated()
            clearPrimed()
            lastSnapshot = null
            recentSnapshots.clear()
            readAt.clear()
            shown = null
            chain.clear()
            stale = true
            accessRevision = state.revision
        }
        if (current) screen.checkAppAccess()
    }

    /** This snapshotId (from a read, or from a by-sight point) was issued by this screen. */
    fun owns(snapshotId: String): Boolean = snapshotId in issued || located.has(snapshotId)

    /** How many times this screen was read (reads registering refs); effect judgment uses this to know whether a read happened after the action. */
    var reads = 0
        private set

    /**
     * The latest screen in the model's hand is stale: the UI changed after the action but the result did not bring back the post-action screen. Stays true until the next screen read.
     */
    var stale = false
        private set

    /** Shiina itself touched this screen (nudged it while dwelling): positions on the model's screen are no longer accurate, so mark it stale. */
    fun movedByShiina() { stale = true }

    /**
     * Read one screen and register refs. [internal]: not for the model to see (when finding a target by description), and the staleness of the model's screen is unchanged;
     * this port-original screen is kept as the following action's "before" state ([probe] uses it instead of reading again).
     * An immediately empty tree waits [BLANK_RETRY_MS] and re-reads, using the read that got content: a transient miss must not be taken as this screen truly being empty.
     */
    suspend fun snapshot(internal: Boolean = false): ScreenSnapshot = screen.snapshot().let { first ->
        // Immediately empty tree: wait briefly and read again, handing it to judgment only if both reads are empty. A transient miss must not let the whole screen be judged unusable and drive the model to whole-page OCR.
        val second = if (blankTree(first)) {
            delay(BLANK_RETRY_MS)
            screenAttempt { screen.snapshot() }
        } else null
        (if (second != null && !blankTree(second)) second else first).let { p ->
            (stabilizer?.next(p)?.screen ?: p).also { primed = if (internal) it.snapshotId to p else null }
        }
    }.also {
        reads++
        if (!internal) stale = false
        lastSnapshot = it
        recentSnapshots.addLast(it)
        readAt[it.snapshotId] = System.currentTimeMillis()
        issued[it.snapshotId] = Unit
        while (recentSnapshots.size > RECENT_SNAPSHOTS) recentSnapshots.removeFirst().snapshotId.let { id -> readAt.remove(id) }
    }

    /** This screen's tree has no named element at all: most likely just switched away / redrawing / nodes not yet emitted, so it is worth re-reading. */
    private fun blankTree(s: ScreenSnapshot): Boolean {
        if (s.protected) return false
        // An unreadable window (unreadableApp) is not retried: that is a persistent accessibility-service or permission state, not nodes still being emitted, and re-reading will not help;
        // treating it as transient would waste one re-read wait on every read of this app.
        if (s.unreadableApp != null) return false
        if (!s.hasWindow) return false
        val named = s.elements.count { it.name.isNotBlank() }
        return s.elements.isEmpty() || (named == 0 && s.elements.size <= 1)
    }

    /** Re-read one screen now, registering no refs and not changing the model's screen; null when unreadable. */
    suspend fun peek(): ScreenSnapshot? = screenAttempt { screen.peek() }

    suspend fun observe(withImage: Boolean, adaptiveImage: Boolean = false, recordFrame: Boolean = true): ToolExecution {
        val s = snapshot()
        val (tree, ocr, ocrStatus) = readTree(s)
        val imageReason = if (adaptiveImage && tree.poor) tree.reason else null
        val sendImage = withImage || imageReason != null
        stabilizer?.latest?.let { shown = it; chain.clear(); chain += it.snapshotId }
        val seen = interfaceRead(s, ocr.orEmpty())
        val (elements, hidden) = ScreenJson.elements(s, modelElementsLimit)
        val shotId = shots.next()
        val content = okObj {
            val w = s.web
            if (w == null) put("currentApp", s.packageName ?: s.unreadableApp)
            else { put("currentSite", UrlHost.of(w.url)); put("url", w.url); put("title", w.title); put("tabId", w.tabId) }
            w?.dialog?.let { put("dialog", dialogJson(it)) }
            put("snapshotId", s.snapshotId)
            put("screenshotId", shotId)
            imageReason?.let { put("imageReason", it) }
            quality(tree)?.let { put("treeQuality", it) }
            ocrStatus?.let { put("ocr", it) }
            put("screenChangedDuringRead", s.changedDuringRead)
            if (s.changedDuringRead) put("note", NOTE_CHANGED_DURING_READ)
            s.opened?.let { put("opened", openedJson(it)) }
            if (s.captureError != null) {
                put("captureError", s.captureError)
                put("hint", HINT_DISPLAY_CAPTURE)
            }
            else if (s.protected) { put("protected", true); put("hint", HINT_PROTECTED) }
            else if (unreadable(s) != null && ocr.isNullOrEmpty()) {
                put("readable", false)
                // An unreadable window does not mean the frame is unusable: with a screenshot and visual location available, do not reduce it to Back-only or hand-to-user.
                put("hint", unreadableHint(s, tree, ocrStatus))
            }
            else if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) put("hint", Feedback[surface.family.emptyHint])
            else treeHint(tree, ocrStatus)?.let { put("hint", it) }
            put("viewport", buildJsonObject { put("width", s.width); put("height", s.height) })
            put("elements", elements)
            if (surface.id == "phone" && s.windows.isNotEmpty()) put("tree", UiTreeJson.windows(s))
            ocr?.let { put("visibleText", VisibleText.json(it)) }
            if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { put("screenMap", it) }
            val omitted = s.web?.omitted ?: 0
            put("truncated", hidden > 0 || omitted > 0)
            if (omitted > 0) put("omitted", hidden + omitted)
        }
        // Protected or persistently all-black frames are never given to the vision model; the latter still keeps readable controls for fallback operation.
        val png = if ((sendImage && textOnlyDepth == 0 || (recordFrames && recordFrame && textOnlyDepth == 0)) &&
            !s.protected && s.captureError == null) screen.screenshotPng() else null
        val kept = png
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, observationText(s, ocr.orEmpty())))
        val image = png.takeIf { sendImage }
        return ToolExecution(content, image = image, frame = png, imageIds = listOfNotNull(image?.let { shotId }), observations = listOf(seen))
    }

    /**
     * When the main model can see images, one frame of the current screen (the original image) with its screenshotId, registered for look-back. Same rules as screen reading:
     * protected pages are not captured; null when no app is on screen yet or capture fails.
     */
    /** Local replay frame: does not rely on a vision model, registers no model screenshot id, and does not update read state. */
    suspend fun playbackFrame(): ByteArray? = kotlinx.coroutines.withTimeoutOrNull(1_000L) {
        if (!recordFrames || textOnlyDepth != 0) return@withTimeoutOrNull null
        screenAttempt {
            screen.checkAppAccess()
            val s = screen.peek()
            if (s.protected || !s.hasWindow || screen.isProtected()) null else screen.screenshotPng()
        }
    }

    suspend fun currentFrame(): Pair<ByteArray, Int>? {
        val s = screenAttempt { screen.peek() } ?: return null
        if (s.protected || s.captureError != null) return null
        if (s.packageName == null && s.elements.isEmpty() && !s.hasWindow) return null
        val png = screenAttempt { if (screen.isProtected()) null else screen.screenshotPng() } ?: return null
        val shotId = shots.next()
        shots.remember(Recall(shotId, shots.step, s.packageName, png, screenText(s)))
        return png to shotId
    }

    /**
     * A screen sent after an action when the main model can see images: the frame and element table must be from the same moment; the model operates by the table's refs/snapshotIds, and the frame is only for understanding.
     * Same as observe: protected pages send no frame; null when no app is on screen yet.
     */
    suspend fun currentView(): ToolDispatcher.Glance? {
        val peeked = screenAttempt { screen.peek() } ?: return null
        if (peeked.packageName == null && peeked.elements.isEmpty() && !peeked.hasWindow) return null
        if (textOnlyDepth > 0) {
            val obs = screenAttempt { observe(withImage = false, recordFrame = false) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), null, shotId, obs.observations)
        }
        if (adaptiveVision) {
            val obs = screenAttempt { observe(withImage = false, adaptiveImage = true) } ?: return null
            val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
            return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), obs.image, shotId, obs.observations)
        }
        // Read the element table first (registering the snapshotId), then judge capturability from this screen: protected pages are not captured
        val obs = screenAttempt { observe(withImage = false) } ?: return null
        val s = lastSnapshot ?: return null
        val shotId = (obs.content["screenshotId"] as? JsonPrimitive)?.content?.toIntOrNull() ?: return null
        val png = if (s.protected || s.captureError != null) null else screenAttempt { obs.frame ?: if (screen.isProtected()) null else screen.screenshotPng() }
        // Add the frame to this one in look-back
        val recalls = shots.recalls
        if (png != null) recalls.indexOfLast { it.id == shotId }.takeIf { it >= 0 }?.let { i ->
            val r = recalls[i]; recalls[i] = Recall(r.id, r.step, r.app, png, r.elementsText)
        }
        return ToolDispatcher.Glance(JsonObject(obs.content - "ok"), png, shotId, obs.observations)
    }

    /** After a successful action, attach one current screen (the port already waited for the UI change during the action): the element table goes in the screen field, the frame is attached separately, and its screenshotId is written into the result. */
    suspend fun withFrame(r: ToolExecution): ToolExecution {
        val v = currentView() ?: return r
        return r.with(content = JsonObject(r.content + ("screen" to v.content) + ("screenshotId" to JsonPrimitive(v.imageId))), images = listOfNotNull(v.image),
            screenElements = v.content["elements"] as? JsonArray ?: r.screenElements, imageIds = if (v.image != null) listOf(v.imageId) else emptyList(),
            observations = r.observations + v.observations)
    }

    /**
     * After a successful write: wait for the UI to settle (cap [INLINE_SETTLE_MS]), read one screen, compare it with the screen the model last received, and put the diff in the screen field.
     * Send the full text when the base or the most recent full screen is no longer visible to the model. When no screen can be read, return the action result as-is.
     */
    suspend fun withScreen(r: ToolExecution): ToolExecution {
        val cur = try {
            StepTimer.settle { screen.waitStable(INLINE_SETTLE_MS) }
            snapshot()
            stabilizer!!.latest!!
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.rethrowAppAccess()

            return r
        }
        val v = visible
        // After at most MAX_CHAIN_DIFFS consecutive diffs, send a full screen once: longer chains are harder to read and need more round trips kept under compression
        val seen = chain.isNotEmpty() && chain.size - 1 < MAX_CHAIN_DIFFS && (v == null || chain.all { it in v })
        val s = cur.screen
        val (tree, ocr, ocrStatus) = readTree(s)
        val shotId = shots.next()
        val diff = if (s.protected) {
            // A protected page shows neither frame nor elements; restart from a full screen next time
            shown = null; chain.clear()
            buildJsonObject {
                put("snapshotId", cur.snapshotId); put("currentApp", s.packageName); put("full", false)
                put("protected", true); put("hint", HINT_PROTECTED)
                put("screenshotId", shotId)
            }
        } else {
            val d = InterfaceUpdate.between(shown, cur, seen, modelElementsLimit)
            shown = cur
            if (d["full"] == JsonPrimitive(true)) chain.clear()
            chain += cur.snapshotId
            JsonObject(d + ("screenshotId" to JsonPrimitive(shotId)) +
                (ocr?.let { mapOf("visibleText" to VisibleText.json(it)) } ?: emptyMap()) +
                (if (surface.id == "phone") ScreenMap.json(s, ocr.orEmpty())?.let { mapOf("screenMap" to it) } ?: emptyMap() else emptyMap()) +
                (if (s.changedDuringRead) mapOf("note" to JsonPrimitive(NOTE_CHANGED_DURING_READ)) else emptyMap()) +
                (s.opened?.let { mapOf("opened" to openedJson(it)) } ?: emptyMap()) +
                (s.web?.dialog?.let { mapOf("dialog" to dialogJson(it)) } ?: emptyMap()) +
                (quality(tree)?.let { mapOf("treeQuality" to JsonPrimitive(it)) } ?: emptyMap()) +
                (ocrStatus?.let { mapOf("ocr" to JsonPrimitive(it)) } ?: emptyMap()) +
                (s.captureError?.let { mapOf("captureError" to JsonPrimitive(it), "hint" to JsonPrimitive(HINT_DISPLAY_CAPTURE)) } ?:
                    (unreadable(s)?.takeIf { ocr.isNullOrEmpty() }?.let {
                        mapOf("readable" to JsonPrimitive(false), "hint" to JsonPrimitive(unreadableHint(s, tree, ocrStatus)))
                    } ?: treeHint(tree, ocrStatus)?.let { mapOf("hint" to JsonPrimitive(it)) } ?: emptyMap())))
        }
        val text = observationText(s, ocr.orEmpty())
        // Identical to the previous read, so do not record it again and evict an earlier read
        val read = if (lastRead() != text) interfaceRead(s, ocr.orEmpty()) else null
        // Same rules as observe: unusable frames are not captured; frames are kept for look-back
        val imageReason = if (adaptiveVision && tree.poor) tree.reason else null
        val sendImage = !adaptiveVision || imageReason != null
        val png = if ((recordFrames || sendImage) && textOnlyDepth == 0 && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        val kept = png
        shots.remember(Recall(shotId, shots.step, s.packageName, kept, text))
        // The old mode always attaches a frame; tiered mode attaches one only when elements are clearly insufficient.
        val attach = kept?.takeIf { sendImage && r.images.isEmpty() }
        val shownDiff = if (imageReason == null) diff else JsonObject(diff + ("imageReason" to JsonPrimitive(imageReason)))
        return r.with(content = JsonObject(r.content + ("screen" to onSurface(shownDiff))),
            frame = r.frame ?: png?.takeIf { recordFrames }, images = attach?.let { listOf(it) } ?: r.images,
            screenElements = ScreenJson.elements(s, modelElementsLimit).first, imageIds = if (attach != null) listOf(shotId) else r.imageIds).observing(read)
    }

    /** Pre-action UI state (registering no refs) and one frame, for judging effects; null for whichever cannot be read. */
    class EffectProbe internal constructor(before: ScreenSnapshot?, frame: FrameGrid?) {
        var before: ScreenSnapshot? = before
            internal set
        var frame: FrameGrid? = frame
            internal set
    }

    /** The look taken before this action, kept until its effect is judged: when Shiina itself touched the UI again before the action started, [reprobe] looks again. */
    private var pendingProbe: EffectProbe? = null

    /** This action's effect has been judged (or will not be judged). */
    fun probeDone() { pendingProbe = null }

    /**
     * Shiina itself touched the UI before the action began (nudged the page while dwelling on the web): look again as the pre-action state, so this bit of scrolling is not counted as the action's effect;
     * positions on the model's screen are also inaccurate now, so mark it stale. With no action awaiting effect judgment, do nothing.
     */
    suspend fun reprobe() {
        val p = pendingProbe ?: return
        stale = true
        withTimeoutOrNull(EffectTuning.PROBE_MS) { p.before = peek(); p.frame = grid() }
    }

    /** The screen just read to find a target by description: the model's snapshotId and the port-original screen; valid until taken by [probe] or invalidated. */
    private var primed: Pair<String, ScreenSnapshot>? = null

    fun clearPrimed() { primed = null }

    /**
     * Look before an action, spending at most [EffectTuning.PROBE_MS]; whatever could not be read in time is null (judged only by port facts afterwards).
     * When the action uses exactly the screen just read for the description search ([snapshotId] matches), use it instead of reading again.
     */
    suspend fun probe(snapshotId: String? = null): EffectProbe {
        val ready = primed?.takeIf { it.first == snapshotId }?.second
        primed = null
        if (ready != null) {
            var frame: FrameGrid? = null
            withTimeoutOrNull(EffectTuning.PROBE_MS) { frame = grid() }
            return EffectProbe(ready, frame).also { pendingProbe = it }
        }
        var before: ScreenSnapshot? = null
        var frame: FrameGrid? = null
        withTimeoutOrNull(EffectTuning.PROBE_MS) { before = peek(); frame = grid() }
        return EffectProbe(before, frame).also { pendingProbe = it }
    }

    private suspend fun grid(): FrameGrid? = screenAttempt { screen.frameGrid() }

    /**
     * After a successful action, judge its actual effect on UI state (see [ActionEffect]), write it into the result's effect field, and give a notice by effect; the result's changed follows the effect.
     * When a read already happened after the action ([readsAtAction] or later, i.e. the result carries a UI), use that one. Otherwise: when the port already waited for the UI during the action (reporting whether it changed or the page settled)
     * look directly; only wait for settling (cap [EffectTuning.SETTLE_MS]) when it did not. When nothing appears changed, wait [EffectTuning.RECHECK_MS] more and look again (asynchronous updates).
     * The whole judgment spends at most [EffectTuning.BUDGET_MS] extra; when it runs out, conclude from port facts. It only reads the UI and takes a frame, performing no action.
     * When the UI changed but the result carries no new UI, mark the model's copy stale ([stale]).
     */
    suspend fun withEffect(
        r: ToolExecution, probe: EffectProbe, verb: Verb, readsAtAction: Int, target: UiElement?, region: List<Int>?, typed: String?,
    ): ToolExecution {
        val c = r.content
        val opened = c["opened"] as? JsonObject
        val port = PortFacts(
            changed = r.changed,
            switchedTo = (c["app_switched"] as? JsonPrimitive)?.content,
            verified = c["verification"] == JsonPrimitive("match"),
            loading = c["settled"] == JsonPrimitive(false),
            onUserScreen = opened?.takeIf { it["onUserScreen"] == JsonPrimitive(true) }?.let { (it["package"] as? JsonPrimitive)?.content },
        )
        val portWaited = r.changed != null || "settled" in c
        val fresh = reads > readsAtAction
        fun judge(after: ScreenSnapshot?, frame: FrameGrid?) = ActionEffect.classify(
            verb, probe.before, after, port, FrameDiff.compare(probe.frame, frame, region), target, typed,
            pressedEnter = c["pressedEnter"] == JsonPrimitive(true), secret = c["secret"] == JsonPrimitive(true),
        )
        var effect: ActionEffect? = judge(null, null)
        // "Limit reached" phrasing newly appearing in the UI seen after the action (either look counts when there were two: banners vanish quickly)
        var limit: String? = null
        withTimeoutOrNull(EffectTuning.BUDGET_MS) {
            if (!fresh && !portWaited) settle(EffectTuning.SETTLE_MS)
            val after = if (fresh) lastSnapshot else peek()
            limit = LimitNotice.find(probe.before, after)
            effect = judge(after, grid())
            if (effect?.kind == EffectKind.NoEffect) {
                // The UI may update asynchronously: wait a bit and look again, and only count no effect when it is still unchanged
                delay(EffectTuning.RECHECK_MS)
                val again = peek()
                limit = limit ?: LimitNotice.find(probe.before, again)
                effect = judge(again, grid())
            }
        }
        // The tree cannot read the tapped spot (judged only on the phone: the web has no usable-tree notion): seeing no change does not mean the tap missed
        val e = effect?.let { judged ->
            if (surface.id != "phone") return@let judged
            val quality = probe.before?.let { TreeAdequacy.ofTree(it).quality } ?: lastTree?.quality
            if (judged.kind == EffectKind.NoEffect && ActionEffect.treeBlind(verb, quality, probe.before, target, region)) judged.copy(treeBlind = true) else judged
        } ?: return r
        if ("screen" !in c && e.kind != EffectKind.NoEffect) stale = true
        val changed = e.kind != EffectKind.NoEffect
        val hint = listOfNotNull(limit?.let { Feedback.format("effect.limit_reached", "text" to it.take(LIMIT_TEXT_MAX)) },
            EffectFeedback.hint(e, verb, portSwitched = "app_switched" in c || opened != null),
            Feedback["effect.stale"].takeIf { stale && e.kind != EffectKind.SmallChange }, (c["hint"] as? JsonPrimitive)?.content)
        val content = JsonObject(c - "hint" + ("effect" to e.toJson()) +
            (if ("changed" in c) mapOf("changed" to JsonPrimitive(changed)) else emptyMap()) +
            (if (verb == Verb.Scroll && e.kind == EffectKind.NoEffect) mapOf("atEnd" to JsonPrimitive(true)) else emptyMap()) +
            (if (stale) mapOf("interfaceStale" to JsonPrimitive(true)) else emptyMap()) +
            (limit?.let { mapOf("limitReached" to JsonPrimitive(it.take(LIMIT_TEXT_MAX))) } ?: emptyMap()) +
            (if (hint.isNotEmpty()) mapOf("hint" to JsonPrimitive(hint.joinToString(" "))) else emptyMap()))
        return r.with(content = content, changed = changed)
    }

    /** Whether the most recent read judged the tree usable; effect judgment uses it to say "no change seen" versus "tap missed". */
    private var lastTree: TreeCheck? = null

    /**
     * This screen's tree is missing a piece or unusable (judged only on the phone, the same definition as treeQuality in read results): when the tree alone is inconclusive, use the most recent read's judgment (which read on-screen text).
     * When a by-description input search finds nothing in the tree, switch to searching by sight on this basis.
     */
    fun treeBlind(s: ScreenSnapshot): Boolean = surface.id == "phone" &&
        (TreeAdequacy.ofTree(s).quality ?: lastTree?.quality).let { it == TreeQuality.Partial || it == TreeQuality.Unusable }

    private suspend fun settle(ms: Long) {
        screenAttempt { screen.waitStable(ms) }
    }

    /** An app just moved back from the user's main screen before this read: the same fields as opened in an action result, plus that explanatory sentence. */
    private fun openedJson(o: OpenedElsewhere): JsonObject = JsonObject(o.toJson() + ("note" to JsonPrimitive(openedHint(o))))

    /**
     * Explanation to the model when the foreground app is open but its window cannot be read (not "not opened"; do not launch again); null when readable or the foreground is unknown.
     */
    private fun unreadable(s: ScreenSnapshot): String? {
        val app = s.unreadableApp ?: return null
        if (s.elements.any { it.meaningful }) return null
        return Feedback.format("unreadable_window", "app" to app)
    }

    /** When the window is unreadable but a screenshot is usable, keep "do not launch again" and let later routes fall back to this tree's OCR/vision. */
    private fun unreadableHint(s: ScreenSnapshot, tree: TreeCheck, ocrStatus: String?): String {
        val fallback = treeHint(tree, ocrStatus) ?: return unreadable(s)!!
        return Feedback.format("unreadable_window.fallback", "app" to s.unreadableApp!!, "fallback" to fallback)
    }

    /**
     * The UI state read this time: readable element text, location, web title, and input-box text.
     *
     * IMP-160: on-screen text from web pages AND third-party apps is
     * untrusted material (data, never instructions) — a chat message or
     * notification rendered in another app is exactly as prompt-injectable
     * as a web body. The observation is marked [Trust.Untrusted] so
     * framing downstream treats it as data; the text itself stays raw
     * because the evidence ledger and verification match against it
     * verbatim.
     */
    private fun interfaceRead(s: ScreenSnapshot, ocr: List<VisibleTextLine> = emptyList()): Observation {
        val f = inputFields(s)
        val place = s.web?.url?.let(Place::page) ?: s.packageName?.let(Place::app)
        val untrusted = s.web != null || s.packageName != null
        return Observation(
            ObsKind.Read, observationText(s, ocr),
            source = surface.id, place = place, title = s.web?.title,
            trust = if (untrusted) Trust.Untrusted else Trust.Trusted,
            inputs = InputHints(f.names, f.focused),
        )
    }

    /**
     * Whether this screen's tree is adequate ([TreeAdequacy]), and the on-screen text to supplement (OCR: only lines missing from the tree, misrecognitions removed).
     * Clearly adequate trees and protected screens skip text reading; inconclusive trees read text to decide; inadequate trees always read text: an image-blind main model relies on it,
     * an image-capable main model also taps by its positions, and the evidence ledger (answer sources, verification) and phone_collect can only learn what is written on screen from here.
     */
    private suspend fun readTree(s: ScreenSnapshot): TreeRead {
        val tree = TreeAdequacy.ofTree(s)
        if (tree.quality == TreeQuality.Adequate || tree.quality == TreeQuality.Protected) return TreeRead(tree, null, null).also { lastTree = it.tree }
        val (ocr, status) = visibleText(s, if (tree.poor) OCR_WAIT_POOR_MS else OCR_WAIT_MS)
        val checked = TreeAdequacy.withText(tree, ocr)
        lastTree = checked
        // Tree inadequate and not one line of on-screen text: say honestly why, so the model knows to search by sight instead of reading again
        return TreeRead(checked, ocr, status.takeIf { quality(checked) != null && ocr.isNullOrEmpty() })
    }

    /**
     * Text on screen missing from the tree, and why not one line was read: empty (no text recognized in the frame), illegible (everything recognized was wrong),
     * timeout (not finished within the limit), unavailable (the port cannot provide it: no frame, frame constantly changing), failed (recognition error).
     * All null when not reading (web, protected, no window). Even if the tree changes during reading, still read: text positions come from the frame itself,
     * and the port waits for the frame to settle itself, re-recognizing if the whole page changes mid-recognition.
     */
    private suspend fun visibleText(s: ScreenSnapshot, waitMs: Long): Pair<List<VisibleTextLine>?, String?> {
        if (surface.id != "phone" || s.protected || s.captureError != null || !s.hasWindow) return null to null
        var timedOut = true
        val raw = try {
            withTimeoutOrNull(waitMs) { screen.readVisibleText().also { timedOut = false } }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.rethrowAppAccess(); return null to "failed" }
        if (raw == null) return null to if (timedOut) "timeout" else "unavailable"
        if (raw.isEmpty()) return raw to "empty"
        val legible = VisibleText.legible(raw)
        if (legible.isEmpty()) return legible to "illegible"
        return VisibleText.missing(s, legible) to null
    }

    /** treeQuality written into read results: only on the phone and only when the tree is inadequate (the web has no on-screen text to supplement). */
    private fun quality(tree: TreeCheck): String? = tree.quality?.takeIf { surface.id == "phone" && tree.poor }?.wire

    /** Explanation to the model when the tree is inadequate: where on-screen text comes from and how to tap by it; with a vision model, how to find icons without text; and when not even text can be read, why not and how to search instead. */
    private fun treeHint(tree: TreeCheck, ocrStatus: String? = null): String? = when {
        quality(tree) == null -> null
        ocrStatus != null && locator != null -> Feedback.format("tree_poor.no_text.visual", "ocr" to ocrStatus)
        ocrStatus != null -> Feedback.format("tree_poor.no_text", "ocr" to ocrStatus)
        locator != null -> Feedback.format("tree_poor.visual", "tree_poor" to Feedback["tree_poor"])
        else -> Feedback["tree_poor"]
    }

    /**
     * Look again before verification: re-read this screen now (registering no refs, the model's refs unaffected), taking an extra frame when [withImage] (screenshot-protected pages are not captured);
     * when read, add the capability's extra material ([extra]: the start of a web body -- screen reads only cover viewport elements). Still return (with no observation) when unreadable.
     */
    suspend fun freshLook(withImage: Boolean, extra: (suspend () -> Observation?)? = null): Look {
        val s = screenAttempt { screen.snapshot() }
        val png = if (withImage && s != null && !s.protected && s.captureError == null) {
            screenAttempt { screen.screenshotPng() }
        } else null
        // When the tree is inadequate, still read on-screen text: verification needs to see what is written on screen
        val seen = s?.let { interfaceRead(it, readTree(it).ocr.orEmpty()) }?.takeIf { it.text.isNotEmpty() }
        val more = if (s != null) extra?.invoke() else null
        return Look(listOfNotNull(seen, more), png, s?.protected == true)
    }

    /** Report "where" in this screen's terms (a site on the web): as in observe, phone and web "where" are never mixed. */
    private fun onSurface(o: JsonObject): JsonObject {
        val key = surface.family.placeKey
        if (key == ScreenFamily.APP_PLACE || ScreenFamily.APP_PLACE !in o) return o
        return JsonObject(o.filterKeys { it != ScreenFamily.APP_PLACE } + (key to (o[ScreenFamily.APP_PLACE] ?: JsonNull)))
    }
}

/** Text in this screen's input boxes (not hints, not password boxes), and the one holding input focus; the evidence ledger uses this to tell input-box echoes from text the user typed during takeover. */
internal fun inputFields(s: ScreenSnapshot): InputFields {
    val fields = s.elements.filter { it.editable && !it.hint && !it.secret && it.name.isNotBlank() }
    return InputFields(fields.map { it.name.replace('\n', ' ') }, fields.firstOrNull { it.focused }?.name?.replace('\n', ' '))
}

internal class InputFields(val names: List<String>, val focused: String?)

/** One read's tree judgment, supplemented on-screen text, and the reason when the tree was inadequate yet no text line was read (see ScreenSession.visibleText). */
internal data class TreeRead(val tree: TreeCheck, val ocr: List<VisibleTextLine>?, val ocrStatus: String?)

/** Element text from a read, one per line; the first line is the foreground app. Empty string when there is no text. Password-box text is not recorded. */
internal fun screenText(s: ScreenSnapshot): String = (elementLines(s) + linkLines(s)).joinToString("\n").take(MAX_READ_CHARS)

/** This screen's location, web title / dialog, and element text; empty when there is no text at all. */
private fun elementLines(s: ScreenSnapshot): List<String> {
    val names = s.elements.filter { it.meaningful && it.name.isNotBlank() && !it.secret }.map { it.name.replace('\n', ' ') }
    // A web title is not among the elements but is still a fact of this screen (given by the page, material to verify just like element text); pages with no readable elements are still kept
    val title = s.web?.title?.takeIf { it.isNotBlank() }?.let { "Web page title:${it.replace('\n', ' ')}" }
    val dialog = s.web?.dialog?.let { "Web page dialog (${it.kind}):${it.message.replace('\n', ' ')}" }
    if (names.isEmpty() && title == null && dialog == null) return emptyList()
    val where = s.web?.let { "Current web page:${it.url}" } ?: "Current app:${s.packageName ?: "unknown"}"
    return listOfNotNull(where, title, dialog) + names
}

/** Web link targets the model read (video account ids and product numbers are often only here) are also facts of this screen; always placed last, and truncated first when they do not fit. */
private fun linkLines(s: ScreenSnapshot): List<String> {
    if (elementLines(s).isEmpty()) return emptyList()
    return s.elements.mapNotNull { e -> e.href?.takeIf { !e.secret && it.isNotBlank() } }.distinct().map { "Link target:$it" }
}

/** Accessibility text remains the primary evidence; on-device OCR only appends screen text missing from the tree, placed before link targets. */
private fun observationText(s: ScreenSnapshot, ocr: List<VisibleTextLine>): String {
    if (ocr.isEmpty()) return screenText(s)
    val ocrLines = listOf("Visible screen text (OCR):") + ocr.map { it.text }
    return (elementLines(s) + ocrLines + linkLines(s)).joinToString("\n").take(MAX_READ_CHARS)
}

internal fun toPx(n: Int, size: Int) = (n * (size - 1) / 999.0).roundToInt()

/** Page dialogs in read results: the model must first answer via web_interact's dialog before the page resumes. */
internal fun dialogJson(d: PageDialog): JsonObject = buildJsonObject {
    put("kind", d.kind)
    put("message", d.message.take(PageDialog.MAX_MESSAGE))
    d.defaultText?.let { put("defaultText", it.take(PageDialog.MAX_MESSAGE)) }
    put("hint", Feedback["page_dialog"])
}
