package com.example.shiina.chat

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.example.shiina.a11y.AnyAppScreenPort
import com.example.shiina.browser.BrowserStore
import com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost
import com.example.shiina.cap.phone.vdisplay.virtualScreenPort
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.DEFAULT_SWIPE_MS
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.runrecords.RunEventsStore
import com.example.shiina.ui.ToolLabels
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * A12/A13/A14 run detail page. Renders buildTimeline(runEvents) — label,
 * elapsed, typed/tapped inputs (detailOf activities), outcome — plus the
 * real screenshot bitmap only when one was recorded (screenshotPng bytes
 * from the a11y port; never a placeholder image), shown as a small
 * thumbnail that taps through to a full-screen zoom. Live while running:
 * collects the task's events/state StateFlows.
 *
 * Full-details typing appends via ChatState.queueSteer (the steer path, so
 * the loop sees it as RunInput.Steer) — see [RunDetailSteerField].
 */
@Composable
fun RunDetailPage(
    state: ChatState,
    taskId: String,
    onBack: () -> Unit,
) {
    val events by state.runEventsFlow(taskId).collectAsState()
    val taskState by state.runStateFlow(taskId).collectAsState()
    // IMP-084: after a restart there is no live session for a restored card,
    // so replay its persisted events.jsonl (when one exists) instead of
    // opening an empty timeline. Live runs (eventsFlow non-empty) are
    // untouched; the disk read runs off-Main exactly once per task id.
    val detailContext = LocalContext.current
    val persistedEvents by produceState<List<RunEvent>>(initialValue = emptyList(), taskId) {
        value = if (events.isNotEmpty()) emptyList() else withContext(Dispatchers.IO) {
            val rid = state.runnerRunIdForTask(taskId)
            if (rid != null) RunEventsStore.loadEvents(detailContext.applicationContext, rid) else emptyList()
        }
    }

    val tools = remember { ToolLabels() }
    val (header, steps) = remember(events, taskState, persistedEvents) {
        buildTimeline(if (events.isNotEmpty()) events else persistedEvents, taskState, toolLabel = tools::label)
    }
    var zoomPng by remember { mutableStateOf<ByteArray?>(null) }
    // IMP-012 zoom targets a (runId, mediaId) for recorded frames so the
    // full-res decode reuses SourceThumbCache; live header frames keep the
    // byte channel (decoded off-Main below) since they have no media id.
    var zoomMediaId by remember(taskId) { mutableStateOf<Int?>(null) }
    // Expanded step details; failed steps start expanded so their output is visible.
    var expandedSteps by remember(taskId) {
        mutableStateOf(steps.filter { it.failed }.map { it.step }.toSet())
    }
    // IMP-083: auto-expand newly failed steps as the run streams in.
    LaunchedEffect(steps) {
        val failed = steps.filter { it.failed }.map { it.step }.toSet()
        if (failed.isNotEmpty()) expandedSteps = expandedSteps + failed
    }
    // P29/P61: this page's takeover caller (below), mounting the same
    // InteractiveOperationScreen ChatScreen mounts from DeskPill.
    var takeOverVisible by remember { mutableStateOf(false) }
    val effectiveEvents = if (events.isNotEmpty()) events else persistedEvents
    val mediaCount = effectiveEvents.count { it is RunEvent.Media }
    val screenshot by produceState<ByteArray?>(initialValue = null, taskId, mediaCount) {
        value = if (mediaCount > 0) state.liveScreenshotPng() else null
    }
    // IMP-012: header thumb decodes off-Main (IO); bytes are not decoded
    // during composition. Keyed by the resolved byte identity so a new
    // frame re-decodes once.
    val screenshotBmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null, screenshot,
    ) {
        value = decodeBitmapOffMain(screenshot)
    }
    val runIdForSources = remember(taskId) { state.runIdFor(taskId) }
    PlainPage(title = "Run detail", onBack = onBack) {
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                Text(header.statusLabel, style = ShiinaType.BodyStrong, color = LocalShiinaColors.current.ink)
                if (header.goal.isNotBlank()) {
                    Text(header.goal, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(top = 4.dp))
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    DetailStat("Elapsed", header.durationLabel ?: "—")
                    DetailStat("Steps", steps.size.toString())
                    DetailStat("Tokens", tokensLabel(header.tokensUsed))
                }
                if (header.criteria.isNotEmpty()) {
                    Text("What counts as done", style = ShiinaType.Label, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(top = 10.dp))
                    header.criteria.forEach { Text("· $it", style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(top = 2.dp)) }
                }
            }
        }
        // No live Shiina-screen panel on this page: the agent screen is the
        // chat's AgentPip (and its full-screen view), not a second live
        // preview buried in the process record.
        if (screenshot != null) {
            GroupLabel("Screenshot")
            val bmp = screenshotBmp
            if (bmp != null) {
                Row(verticalAlignment = Alignment.Top) {
                    Image(
                        bitmap = bmp, contentDescription = "Run screenshot thumbnail",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(72.dp, 96.dp).clip(RoundedCornerShape(12.dp))
                            .clickable { zoomPng = screenshot },
                    )
                    Text(
                        "Tap the thumbnail to view full screen.",
                        style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                        modifier = Modifier.padding(start = 12.dp, top = 4.dp),
                    )
                }
            } else {
                Text("Screenshot recorded but could not be decoded.", style = ShiinaType.Caption, color = LocalShiinaColors.current.bad)
            }
        } else if (events.any { it is RunEvent.Media }) {
            Text(
                "A screenshot was recorded for this run but is not available now (screen unavailable).",
                style = ShiinaType.Caption, color = LocalShiinaColors.current.ink3,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        val sources = effectiveEvents.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items.orEmpty()
        // P62: SourceScreen resolves screenshots by mediaId from
        // SourcePixelStore (pixels arrive via RunSink.media); the live
        // capture above stays only as its fallback zoom when no stored
        // frame matches a source. Excerpts key by observation id.
        val excerpts = effectiveEvents.filterIsInstance<RunEvent.Observed>()
            .filter { it.id != 0 }
            .associateBy({ it.id }, { it.text })
        // P62: persisted frames back the in-memory pixel store, so frames
        // still resolve after the process (or its pixel cache) is gone.
        // IMP-012: resolution is a database/disk-touching read — callers
        // (SourceScreen, StepExpandedDetail) invoke `resolveFrame` only
        // inside Dispatchers.IO producers, never during composition, and
        // the decoded thumbnails are cached under the stable
        // (runId, mediaId, targetPx) key. `runIdForSources` is read once
        // (memoised) so the lambda captures a stable run id.
        val frameContext = LocalContext.current
        val resolveFrame: (Int) -> ByteArray? = { id ->
            val rid = runIdForSources
            SourcePixelStore.get(rid, id)
                ?: rid?.let { RunEventsStore.screenFile(frameContext, it, id)?.readBytes() }
        }
        if (sources.isNotEmpty()) {
            SourceList(
                sources,
                onZoomSource = if (screenshot != null) { { zoomPng = screenshot } } else null,
                excerpts = excerpts,
                resolvePng = resolveFrame,
                runId = runIdForSources,
            )
        }
        if (steps.isNotEmpty()) {
            GroupLabel(if (steps.size == 1) "1 step" else "${steps.size} steps")
            GroupCard {
                Column(Modifier.padding(start = 16.dp)) {
                    steps.forEach { s ->
                        val c = LocalShiinaColors.current
                        val expanded = s.step in expandedSteps
                        Column(
                            Modifier.padding(top = 10.dp, bottom = 10.dp, end = 16.dp)
                                .clickable {
                                    expandedSteps = if (expanded) expandedSteps - s.step else expandedSteps + s.step
                                },
                        ) {
                            Row {
                                Text("Step ${s.step}", style = ShiinaType.Label, color = c.ink3)
                                Text(s.title, style = ShiinaType.Body, color = c.ink, modifier = Modifier.weight(1f).padding(start = 8.dp))
                                Text(
                                    if (expanded) "Hide" else "Details",
                                    style = ShiinaType.Caption, color = c.accent,
                                )
                            }
                            Text(s.timingLabel, style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 2.dp))
                            if (!s.resultLabel.isNullOrBlank()) {
                                Text(
                                    s.resultLabel!!, style = ShiinaType.Hint,
                                    color = if (s.failed) c.bad else c.ink2,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                            if (expanded) {
                                StepExpandedDetail(s, resolveFrame, runIdForSources) { zoomMediaId = it }
                            }
                        }
                    }
                }
            }
        }
        if (taskState is TaskState.Running || taskState is TaskState.Held ||
            taskState is TaskState.WaitingInput || taskState is TaskState.WaitingConfirmation ||
            taskState is TaskState.WaitingTakeover) {
            RunDetailSteerField(state)
            // P29/P61: takeover caller for this run, offered only while this
            // task is the live running one (the handle the screen drives).
            if (state.runningTaskCard()?.id == taskId) {
                Text(
                    "Take over", style = ShiinaType.BodyStrong, color = LocalShiinaColors.current.accent,
                    modifier = Modifier.clickable { takeOverVisible = true }.padding(top = 8.dp),
                )
            }
        }
        val mediaIds = events.filterIsInstance<RunEvent.Media>().map { it.mediaId }
        if (mediaIds.isNotEmpty()) {
            Text(
                "Screenshots recorded: ${mediaIds.size} (ids ${mediaIds.joinToString(", ")}). Pixels are shown above, and per source when captured this run.",
                style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
    if (takeOverVisible && state.runningTaskCard()?.id == taskId) {
        InteractiveOperationScreen(state = state, onClose = { takeOverVisible = false })
    }
    if (zoomPng != null) {
        // IMP-012: live header zoom payload decodes off-Main.
        val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
            initialValue = null, zoomPng,
        ) {
            value = decodeBitmapOffMain(zoomPng)
        }
        AgentFullscreenDialog(bitmap = bmp, awaitingUser = false, onClose = { zoomPng = null })
    }
    val zoomId = zoomMediaId
    if (zoomId != null) {
        // IMP-012: recorded-frame zoom resolves + full-decodes off-Main
        // under (runId, mediaId, 0); reopening reuses the cached bitmap.
        // `resolveFrame` is scoped inside PlainPage above, so re-resolve
        // here via the same store+disk chain (still IO-only via the
        // producer inside rememberSourceThumbImage).
        val frameContext = LocalContext.current
        val zoomResolve: (Int) -> ByteArray? = { id ->
            val rid = runIdForSources
            SourcePixelStore.get(rid, id)
                ?: rid?.let { RunEventsStore.screenFile(frameContext, it, id)?.readBytes() }
        }
        val resolveNow by rememberUpdatedState(zoomResolve)
        val pixelVersion by SourcePixelStore.version.collectAsState()
        val zoomBmp = rememberSourceThumbImage(
            runId = runIdForSources,
            mediaId = zoomId,
            targetPx = 0,
            pixelVersion = pixelVersion,
            resolve = { resolveNow(zoomId) },
        )
        AgentFullscreenDialog(bitmap = zoomBmp, awaitingUser = false, onClose = { zoomMediaId = null })
    }
}

/**
 * IMP-012: off-Main decode for live/byte frames. Decodes on
 * [Dispatchers.IO] and returns an [androidx.compose.ui.graphics.ImageBitmap];
 * never called during composition. The recorded-frame path uses the
 * stable `(runId, mediaId, targetPx)` cache in [SourceThumbCache] via
 * [rememberSourceThumbImage] instead (see [StepExpandedDetail] /
 * [SourceList] call sites).
 */
private suspend fun decodeBitmapOffMain(bytes: ByteArray?): androidx.compose.ui.graphics.ImageBitmap? =
    bytes?.let { data ->
        withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeByteArray(data, 0, data.size)?.asImageBitmap() }.getOrNull()
        }
    }

/** Retained for callers that need raw dimensions off-Main (decode on IO). */
private suspend fun decodeBitmap(bytes: ByteArray?): Bitmap? =
    bytes?.let { data ->
        withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeByteArray(data, 0, data.size) }.getOrNull()
        }
    }

@Composable
private fun DetailStat(label: String, value: String) {
    val c = LocalShiinaColors.current
    Column {
        Text(label, style = ShiinaType.Hint, color = c.ink3)
        Text(value, style = ShiinaType.BodyStrong, color = c.ink)
    }
}

@Composable
private fun DetailLabel(text: String) {
    Text(
        text, style = ShiinaType.Label, color = LocalShiinaColors.current.ink3,
        modifier = Modifier.padding(top = 10.dp),
    )
}

/**
 * Everything a step actually did, shown when the row is expanded: the real
 * command/arguments, the tool's output, what changed, what was on screen,
 * and its screenshots (tap for true full screen). Text is selectable so
 * commands and output can be copied.
 */
@Composable
private fun StepExpandedDetail(
    s: TimelineStep,
    resolveFrame: (Int) -> ByteArray?,
    runId: String? = null,
    onZoom: (Int) -> Unit,
) {
    val c = LocalShiinaColors.current
    // Re-resolve thumbnails when a frame lands (e.g. the persisted-screen
    // fallback arrives at terminal): remember(id) alone would cache the
    // initial null for the life of this composition.
    val pixelVersion by SourcePixelStore.version.collectAsState()
    // IMP-012: step-zoom targets an id; bytes resolve off-Main in the
    // dialog producer below instead of being held in composition state.
    var zoomStepId by remember(s.step) { mutableStateOf<Int?>(null) }
    SelectionContainer {
        Column {
            s.detail?.line()?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = ShiinaType.Caption, color = c.ink, modifier = Modifier.padding(top = 6.dp))
            }
            if (s.said.isNotBlank()) {
                Text(s.said, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 6.dp))
            }
            s.activities.forEach { a ->
                Text(a, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 3.dp))
            }
            if (s.argumentLines.isNotEmpty()) {
                DetailLabel("Command / arguments")
                s.argumentLines.forEach { line ->
                    Text(
                        line, style = ShiinaType.Caption, color = c.ink,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
            if (!s.output.isNullOrBlank()) {
                DetailLabel("Output")
                Text(
                    s.output!!, style = ShiinaType.Caption, color = c.ink,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
            if (s.changes.isNotEmpty()) {
                DetailLabel("Changed")
                s.changes.forEach {
                    Text("· $it", style = ShiinaType.Caption, color = c.ink, modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (s.observed.isNotEmpty()) {
                DetailLabel("On screen")
                s.observed.forEach {
                    Text(it, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (s.mediaIds.isNotEmpty()) {
                DetailLabel("Screenshots")
                Row(
                    Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    s.mediaIds.forEach { id ->
                        // IMP-012: resolve + sampled decode entirely off-Main,
                        // cached under (runId, mediaId, 240) so recomposition
                        // and scroll-away/back reuse the same ImageBitmap.
                        // The resolve itself runs on IO (disk read inside
                        // resolveFrame) — never during composition.
                        val thumb = rememberSourceThumbImage(
                            runId = runId,
                            mediaId = id,
                            targetPx = 240,
                            pixelVersion = pixelVersion,
                            resolve = { resolveFrame(id) },
                        )
                        if (thumb != null) {
                            Image(
                                bitmap = thumb,
                                contentDescription = "Step ${s.step} screenshot",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.size(56.dp, 76.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        // Zoom: fetch bytes off-Main lazily via
                                        // the dialog producer instead of holding
                                        // them in composition state.
                                        zoomStepId = id
                                    },
                            )
                        }
                    }
                }
            }
        }
    }
    // IMP-012 step zoom: hand the tapped media id to the parent dialog,
    // which resolves + full-decodes off-Main under the stable
    // (runId, mediaId, 0) cache key and reuses the decoded bitmap.
    val zoomId = zoomStepId
    if (zoomId != null) {
        LaunchedEffect(zoomId) {
            onZoom(zoomId)
            zoomStepId = null
        }
    }
}

/** Downsampled decode for step thumbnails (full decode only in the viewer).
 * Retained as an IO-only helper: callers must invoke it off-Main
 * ([Dispatchers.IO]); composition uses [rememberSourceThumbImage]. */
private fun decodeSampled(png: ByteArray, targetPx: Int): Bitmap? {
    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
    android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size, bounds)
    var sample = 1
    while (bounds.outWidth / (sample * 2) >= targetPx && bounds.outHeight / (sample * 2) >= targetPx) {
        sample *= 2
    }
    val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
    return android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size, opts)
}

// P62 SourceScreen/SourceList live in SourceScreen.kt (per-mediaId pixels).

/** A14 full-details steer field: appends via the existing steer path. */
@Composable
private fun RunDetailSteerField(state: ChatState) {
    val c = LocalShiinaColors.current
    var text by remember { mutableStateOf("") }
    Column(Modifier.padding(top = 12.dp)) {
        Text("Add details for the running task", style = ShiinaType.Label, color = c.ink3)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Type details…", style = ShiinaType.Body, color = c.ink3) },
                maxLines = 3,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                "Add", style = ShiinaType.BodyStrong, color = c.accent,
                modifier = Modifier.clickable(enabled = text.isNotBlank()) {
                    state.queueSteer(text); text = ""
                }.padding(8.dp),
            )
        }
        Text("Queued steers appear above the composer and go to the run as steer input.", style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 4.dp))
    }
}

/**
 * Agent screen overlay: the live frame fills the whole window (no header,
 * no close button, no captions). Drag the picture to move the window, use
 * the magnifying-glass buttons at the bottom-right to step the window
 * smaller/bigger (clamped to the phone screen), drag its corner to resize
 * it by hand, or tap maximize for a true full-screen view. Tap it to open
 * the run detail. Triple-tap collapses it to the small [ClosedPipChip]
 * circle (the caller positions that circle below the chat header's
 * three-dots button); tapping the circle reopens the window at its default
 * place. A single tap opens the run detail once the triple-tap window
 * (350ms) has passed.
 * Until the user resizes it by hand, the window follows the frame's aspect
 * ratio — wide for desktop/landscape frames, tall for phone frames — and
 * the picture is fitted whole (ContentScale.Fit), never cropped.
 * Orange border while the run needs the user.
 */
@Composable
fun AgentPip(
    state: ChatState,
    awaitingUser: Boolean,
    onOpenDetail: () -> Unit = {},
    modifier: Modifier = Modifier,
    collapsed: Boolean = false,
    onCollapsedChange: (Boolean) -> Unit = {},
) {
    val c = LocalShiinaColors.current
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    var widthDp by remember { mutableFloatStateOf(260f) }
    var heightDp by remember { mutableFloatStateOf(340f) }
    var resized by remember { mutableStateOf(false) }
    // Bottom-right magnifier steppers: stepped scale over the base size,
    // clamped so the window never grows past the phone screen.
    var pipScale by remember { mutableFloatStateOf(1f) }
    // True full-screen (immersive) view, shown in a dialog that covers the
    // whole window. The maximize button only enters this view, and only
    // its own restore control (or system Back) leaves it — a tap there
    // never falls through to the frame tap that opens the run detail.
    var fullscreen by remember { mutableStateOf(false) }
    val config = LocalConfiguration.current
    val maxWindowWidthDp = (config.screenWidthDp - 20).coerceAtLeast(140).toFloat()
    val maxWindowHeightDp = (config.screenHeightDp - 150).coerceAtLeast(120).toFloat()
    fun stepPipScale(factor: Float) {
        val maxScale = minOf(maxWindowWidthDp / widthDp, maxWindowHeightDp / heightDp, 2.5f)
            .coerceAtLeast(0.5f)
        pipScale = (pipScale * factor).coerceIn(0.5f, maxScale)
    }
    val pipScope = rememberCoroutineScope()
    val tapCount = remember { mutableIntStateOf(0) }
    val tapJob = remember { mutableStateOf<Job?>(null) }
    val onOpenDetailNow by rememberUpdatedState(onOpenDetail)
    val onCollapsedChangeNow by rememberUpdatedState(onCollapsedChange)
    val collapsedNow by rememberUpdatedState(collapsed)
    val png by produceState<ByteArray?>(initialValue = null, awaitingUser) {
        // Live view: re-capture on an interval while the PiP is composed, not
        // a single frame frozen at first composition.
        while (true) {
            if (!collapsedNow) value = state.liveScreenshotPng()
            delay(2_000L)
        }
    }
    // IMP-012: live PiP frame decodes off-Main; the previous frame stays
    // on screen while the next decodes on IO (produceState retains value).
    val bmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = null, png,
    ) {
        val decoded = decodeBitmapOffMain(png)
        if (decoded != null) value = decoded
    }
    val bmpValue = bmp
    LaunchedEffect(bmpValue?.width, bmpValue?.height, resized) {
        if (!resized && bmpValue != null && bmpValue.width > 0 && bmpValue.height > 0) {
            // Desktop view: landscape frames (desktop/web) start wide,
            // phone frames tall; height always follows the frame aspect.
            widthDp = if (bmpValue.width > bmpValue.height) 320f else 260f
            heightDp = (widthDp * bmpValue.height / bmpValue.width).coerceIn(130f, 480f)
        }
    }
    // Reopening from the collapsed chip always starts windowed.
    LaunchedEffect(collapsed) {
        if (collapsed) fullscreen = false
    }
    val shownWidthDp = (widthDp * pipScale).coerceIn(120f, maxWindowWidthDp)
    val shownHeightDp = (heightDp * pipScale).coerceIn(100f, maxWindowHeightDp)
    if (collapsed) {
        ClosedPipChip(
            awaitingUser = awaitingUser,
            onReopen = { onCollapsedChangeNow(false) },
            modifier = modifier,
        )
        return
    }
    Box(
        modifier
            .offset { IntOffset(dragX.roundToInt(), dragY.roundToInt()) }
            .size(shownWidthDp.dp, shownHeightDp.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.surface)
            .border(1.dp, if (awaitingUser) c.warnSolid else c.edge, RoundedCornerShape(14.dp))
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        // Triple-tap collapses; fewer taps open the detail
                        // once the window passes with no further tap.
                        val n = tapCount.intValue + 1
                        if (n >= 3) {
                            tapJob.value?.cancel()
                            tapJob.value = null
                            tapCount.intValue = 0
                            onCollapsedChangeNow(true)
                        } else {
                            tapCount.intValue = n
                            tapJob.value?.cancel()
                            tapJob.value = pipScope.launch {
                                delay(350L)
                                tapCount.intValue = 0
                                tapJob.value = null
                                onOpenDetailNow()
                            }
                        }
                    },
                )
            },
    ) {
        Box(
            Modifier.fillMaxSize()
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        dragX += drag.x
                        dragY += drag.y
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (bmpValue != null) {
                Image(bmpValue, contentDescription = "Live agent screen", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
            }
        }
        if (awaitingUser) {
            Box(
                Modifier.padding(8.dp).size(9.dp).clip(CircleShape).background(c.warnSolid)
                    .align(Alignment.TopStart),
            )
        }
        // Corner-drag resize (by hand), under the visible controls.
        Box(
            Modifier.align(Alignment.BottomEnd).size(40.dp)
                .pointerInput(Unit) {
                    detectDragGestures { change, drag ->
                        change.consume()
                        resized = true
                        widthDp = (widthDp + drag.x.toDp().value).coerceIn(140f, 400f)
                        heightDp = (heightDp + drag.y.toDp().value).coerceIn(120f, 560f)
                    }
                },
        )
        // Bottom-right controls: collapse to the chip, magnifier − shrinks,
        // magnifier + enlarges, corners open the true full-screen view. Taps
        // on these buttons are consumed here so they never fall through to
        // the frame tap above (which would open the run detail). Collapse is
        // an explicit button — triple-tap timing alone proved too fragile.
        Row(
            Modifier.align(Alignment.BottomEnd).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            PipControlButton(
                icon = ShiinaIcons.ChevronDown,
                description = "Collapse agent screen",
            ) { onCollapsedChangeNow(true) }
            PipControlButton(
                icon = ShiinaIcons.SearchMinus,
                description = "Make agent screen smaller",
            ) { stepPipScale(1f / 1.2f) }
            PipControlButton(
                icon = ShiinaIcons.SearchPlus,
                description = "Make agent screen bigger",
            ) { stepPipScale(1.2f) }
            PipControlButton(
                icon = ShiinaIcons.Maximize,
                description = "Full screen agent screen",
            ) { fullscreen = true }
        }
    }
    if (fullscreen) {
        AgentFullscreenDialog(
            bitmap = bmpValue,
            awaitingUser = awaitingUser,
            onClose = { fullscreen = false },
        )
    }
}

/** One bottom-right PiP control: glassy square, hairline border, icon only. */
@Composable
private fun PipControlButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.surface.copy(alpha = 0.92f), shape = RoundedCornerShape(10.dp),
        shadowElevation = 2.dp,
        border = BorderStroke(0.5.dp, c.edge),
        modifier = Modifier.size(48.dp).clickable(onClick = onClick, role = Role.Button),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = description, tint = c.ink, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * Measures the content with width/height swapped (parent constraints are
 * deliberately exceeded), centers it, and rotates the layer — the standard
 * way to turn a portrait window into a filled landscape view (and back).
 * A plain size-swap does not work: the parent clamps it to its own bounds.
 */
private fun Modifier.rotatedFill(rotationZ: Float): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(
        Constraints(maxWidth = constraints.maxHeight, maxHeight = constraints.maxWidth)
    )
    layout(constraints.maxWidth, constraints.maxHeight) {
        placeable.placeRelativeWithLayer(
            x = (constraints.maxWidth - placeable.width) / 2,
            y = (constraints.maxHeight - placeable.height) / 2,
        ) {
            this.rotationZ = rotationZ
        }
    }
}

/**
 * True full-screen agent screen: a transparent, edge-to-edge overlay over
 * the whole window with the live frame fitted whole (never cropped) and
 * only a restore button — system Back also leaves it. Status and
 * navigation bars are hidden while it is up (immersive sticky). The frame
 * is the latest one the caller captured; no navigation happens here.
 */
@Composable
private fun AgentFullscreenDialog(
    bmp: Bitmap?,
    awaitingUser: Boolean,
    onClose: () -> Unit,
) {
    // IMP-012: accept the already-decoded ImageBitmap path too (PiP live
    // frame). Bitmap callers keep the legacy signature; the ImageBitmap
    // overload below shares the same body via the bmp overload.
    AgentFullscreenDialog(bitmap = bmp?.asImageBitmap(), awaitingUser = awaitingUser, onClose = onClose)
}

@Composable
private fun AgentFullscreenDialog(
    bitmap: androidx.compose.ui.graphics.ImageBitmap?,
    awaitingUser: Boolean,
    onClose: () -> Unit,
) {
    val bmp = bitmap
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    DisposableEffect(Unit) {
        val activity = context as? android.app.Activity
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, it.decorView) }
        val wasStatus = controller?.isAppearanceLightStatusBars
        val wasNav = controller?.isAppearanceLightNavigationBars
        controller?.hide(WindowInsetsCompat.Type.statusBars() or
            WindowInsetsCompat.Type.navigationBars())
        controller?.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller?.show(WindowInsetsCompat.Type.statusBars() or
                WindowInsetsCompat.Type.navigationBars())
            if (wasStatus != null) controller.isAppearanceLightStatusBars = wasStatus
            if (wasNav != null) controller.isAppearanceLightNavigationBars = wasNav
        }
    }
    BackHandler { onClose() }
    // Same-window overlay (not a Dialog): a Dialog gets its own window, whose
    // sizing and system bars the activity-window handling above cannot reach
    // (that left bars visible and the page behind peeking out at the bottom).
    // Orientation-aware true full screen: the frame fills the window in
    // whichever way the phone is held. When the frame's shape and the
    // phone's orientation disagree the frame turns sideways by itself —
    // a portrait frame fills a landscape-held phone (and vice versa)
    // with no tap. The Rotate button stays as a manual toggle back to
    // the natural fit; physically rotating the phone re-syncs.
    val config = LocalConfiguration.current
    val contentLandscape = bmp != null && bmp.width > bmp.height
    val deviceLandscape =
        config.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val mismatch = bmp != null &&
        config.orientation != android.content.res.Configuration.ORIENTATION_UNDEFINED &&
        contentLandscape != deviceLandscape
    var rotated by remember { mutableStateOf(mismatch) }
    LaunchedEffect(config.orientation, mismatch) { rotated = mismatch }
    Box(
        Modifier.fillMaxSize().zIndex(10f).background(Color.Black)
            .border(2.dp, if (awaitingUser) c.warnSolid else Color.Transparent),
        contentAlignment = Alignment.Center,
    ) {
        if (bmp != null) {
            if (rotated) {
                Image(
                    bitmap = bmp, contentDescription = "Live agent screen, full screen",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier.fillMaxSize()
                        .rotatedFill(if (contentLandscape) 90f else -90f),
                )
            } else {
                Image(
                    bitmap = bmp, contentDescription = "Live agent screen, full screen",
                    contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            Text(
                "No agent screen frame yet.",
                style = ShiinaType.Body, color = Color.White,
            )
        }
        AnimatedVisibility(
            visible = mismatch && !rotated,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 76.dp),
        ) {
            RotateScreenButton("Rotate", animated = true) { rotated = true }
        }
        AnimatedVisibility(
            visible = rotated,
            enter = fadeIn() + scaleIn(),
            exit = fadeOut() + scaleOut(),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 76.dp),
        ) {
            RotateScreenButton("Rotate back", animated = false) { rotated = false }
        }
        // Restore: the only way back (besides system Back). Tapping the
        // frame itself does nothing — it must never open the run detail.
        Box(Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            PipControlButton(
                icon = ShiinaIcons.Minimize,
                description = "Exit full screen",
            ) { onClose() }
        }
    }
}

/** Animated rotate affordance for the full-screen agent view. */
@Composable
private fun RotateScreenButton(label: String, animated: Boolean, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    val transition = rememberInfiniteTransition(label = "rotate-hint")
    val degrees by transition.animateFloat(
        0f, 90f,
        infiniteRepeatable(tween(1_100), RepeatMode.Reverse),
        label = "degrees",
    )
    Surface(
        color = c.surface.copy(alpha = 0.92f), shape = RoundedCornerShape(50.dp),
        shadowElevation = 4.dp,
        border = BorderStroke(0.5.dp, c.edge),
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                ShiinaIcons.RotateScreen, contentDescription = label, tint = c.ink,
                modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = if (animated) degrees else 0f },
            )
            Spacer(Modifier.width(8.dp))
            Text(label, style = ShiinaType.Caption, color = c.ink)
        }
    }
}

/** ClosedPip dot shown after AgentPip is closed (P60); tap to reopen. */
@Composable
fun ClosedPipChip(awaitingUser: Boolean, onReopen: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.surface, shape = CircleShape, shadowElevation = 4.dp,
        border = BorderStroke(1.dp, if (awaitingUser) c.warnSolid else c.edge),
        modifier = modifier.size(28.dp).clickable { onReopen() },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(9.dp).clip(CircleShape)
                    .background(if (awaitingUser) c.warnSolid else c.accent),
            )
        }
    }
}

/**
 * P61 InteractiveOperationScreen: takeover shell over the live port, wired to
 * the real per-run [ManualControl] (ChatLoopRunner.manualControl, exposed via
 * [ChatState.runningManualControl]/[ChatState.manualControlFor]) using its
 * real API only:
 *  - `begin(session)` asks the agent to finish its current screen action and
 *    hand over (Automatic -> Requesting -> Manual); false = not handed over.
 *  - `userInput(session) { ... }` runs touch/type ONLY while this screen's
 *    session owns Manual control; it returns null when control was lost, and
 *    the attempt is then reported, never injected behind the agent's back.
 *  - `reconfigure { ... }` (Refresh agent screen) drains manual input, runs
 *    the fresh screenshot read, and bumps the control version on success so
 *    stale agent plans/observations are invalidated.
 *  - `end(session) { true }` hands control back (Manual -> Automatic):
 *    "Take over" is the pause (the loop's automatic actions wait in
 *    Requesting/Manual) and "Hand back" is the resume.
 *  - The live preview is the touch surface: taps/long-presses on it map
 *    linearly to device pixels and inject through `userInput` too — but
 *    only while this screen's session owns Manual; otherwise the tap is
 *    refused with a hint, never injected behind the agent's back.
 *  - Agent-requested takeover (TaskState.WaitingTakeover) parks the loop
 *    on RunInput.HandBack, which manual end() alone does not resolve: an
 *    explicit Hand back resolves it complete ("I'll handle it") and
 *    "Skip step" resolves it skipped; Back/Close/Stop deliberately do
 *    not claim the user finished a step they may not have done.
 * Leaving the screen by any path (system Back, task finished, conversation
 * switched) cancels and ends the session, so the run is never stranded in
 * Manual with nobody holding it; system Back hands back before closing.
 * When no live handle exists yet (runner not started) or the handover is
 * refused, tap/type stay disabled and the honest fallback is the steer path
 * ([ChatState.queueSteer], via "Send as steer") plus Stop — never a faked
 * handover. Omitted entirely when [state] has no running task.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InteractiveOperationScreen(
    state: ChatState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = state.runningTaskCard() ?: return
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // P61: live run state, to tell a user-initiated takeover (ManualControl
    // only) apart from an agent-requested one (WaitingTakeover parks the
    // loop on RunInput.HandBack, resolved via ChatState.resolveNeed).
    val runState by state.runStateFlow(running.id).collectAsState()
    val waitingTakeover = runState is TaskState.WaitingTakeover
    val scope = rememberCoroutineScope()
    var typeText by remember { mutableStateOf("") }
    var resultLine by remember { mutableStateOf<String?>(null) }
    var injecting by remember { mutableStateOf(false) }
    // P61: the live per-run handle. ChatLoopRunner assigns it inside its IO
    // start coroutine, so poll briefly until it appears instead of freezing
    // a null read at first composition.
    var manual by remember(running.id) { mutableStateOf(state.runningManualControl() ?: state.manualControlFor(running.id)) }
    LaunchedEffect(running.id) {
        while (manual == null) {
            delay(1_000L)
            manual = state.runningManualControl() ?: state.manualControlFor(running.id)
        }
    }
    val mcState by produceState(
        initialValue = ManualControl.State.Automatic, manual,
    ) {
        val m = manual
        value = m?.state?.value ?: ManualControl.State.Automatic
        if (m != null) m.state.collect { value = it }
    }
    var session by remember(running.id) { mutableStateOf<ManualControl.Session?>(null) }
    val isManual = mcState == ManualControl.State.Manual && session != null

    fun handBack(resolveTakeover: Boolean = false, then: () -> Unit = {}) {
        // Explicit Hand back during an agent-requested takeover must also
        // unpark the loop (HandBack complete); Back/Close/Stop pass false.
        if (resolveTakeover && waitingTakeover) state.resolveNeed("I'll handle it")
        val m = manual
        val s = session
        if (m == null || s == null) { then(); return }
        scope.launch {
            m.end(s) { true }
            session = null
            resultLine = "Handed back to the agent."
            then()
        }
    }

    // P29: leaving this screen by any path (task finished, conversation
    // switched, parent navigated away) must not strand the run in Manual:
    // cancel the session (aborts a pending begin) and hand control back.
    // end() no-ops once the session is no longer current, so handBack()
    // above setting session=null (firing this on the key change) is
    // harmless. The cleanup scope is deliberately not rememberCoroutineScope,
    // which dies with this composition.
    val manualForDispose = manual
    val sessionForDispose = session
    DisposableEffect(manualForDispose, sessionForDispose) {
        onDispose {
            val m = manualForDispose
            val s = sessionForDispose
            if (m != null && s != null) {
                s.cancel()
                CoroutineScope(Dispatchers.Default)
                    .launch { runCatching { m.end(s) { true } } }
            }
        }
    }
    BackHandler { handBack { onClose() } }

    Box(modifier.fillMaxSize().background(c.bg)) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
            Text("Interactive operation", style = ShiinaType.Title, color = c.ink)
            Text(running.title, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(16.dp))
            // P61 touch overlay: the live preview IS the touch surface.
            // The screenshot is shown with ContentScale.Fit inside a box
            // capped at the bitmap's own aspect (IMP-083), so a tap
            // fraction maps linearly to device pixels. Taps inject through userInput
            // only while this screen's session owns Manual; in Automatic
            // they are refused with a hint (the Tap centre button below
            // stays as the labelled fallback when no frame is readable).
            val touchPng by produceState<ByteArray?>(initialValue = null, running.id) {
                while (true) {
                    value = state.liveScreenshotPng()
                    delay(2_000L)
                }
            }
            // IMP-012: live touch preview decodes off-Main (IO); previous
            // frame retained while the next decodes.
            val touchBmp by produceState<androidx.compose.ui.graphics.ImageBitmap?>(
                initialValue = null, touchPng,
            ) {
                val decoded = decodeBitmapOffMain(touchPng)
                if (decoded != null) value = decoded
            }
            val manualNow by rememberUpdatedState(manual)
            val sessionNow by rememberUpdatedState(session)
            val isManualNow by rememberUpdatedState(isManual)
            val injectingNow by rememberUpdatedState(injecting)
            // The port + pixel size matching the preview's source (the same
            // priority as ChatState.liveScreenshotPng): Shiina's virtual
            // display, then the built-in browser page, then the main screen.
            // Fractions map into that source's pixels, so a touch lands where
            // the user tapped on the picture actually shown.
            fun previewPortAndSize(): Triple<ScreenPort, Int, Int> {
                val host = VirtualDisplayHost.of(context)
                if (host.displayId.value > 0) {
                    return Triple(
                        virtualScreenPort(context),
                        host.width, host.height,
                    )
                }
                val bmp = touchBmp
                val tab = runCatching { BrowserStore.of(context).currentTab }.getOrNull()
                if (tab != null && tab.url.value.isNotBlank()) {
                    val wv = tab.webView
                    val w = wv?.width?.takeIf { it > 0 } ?: bmp?.width ?: context.resources.displayMetrics.widthPixels
                    val h = wv?.height?.takeIf { it > 0 } ?: bmp?.height ?: context.resources.displayMetrics.heightPixels
                    return Triple(BrowserStore.of(context).webPort, w, h)
                }
                val metrics = context.resources.displayMetrics
                return Triple(
                    AnyAppScreenPort(context),
                    bmp?.width?.takeIf { it > 0 } ?: metrics.widthPixels,
                    bmp?.height?.takeIf { it > 0 } ?: metrics.heightPixels,
                )
            }
            // IMP-083: ContentScale.Fit letterboxes/caps the preview, so a
            // tap fraction of the Box is not always a fraction of the drawn
            // picture. Convert Box fractions to drawn-image fractions
            // using the bitmap aspect vs the Box aspect (size is read in
            // the pointerInput block below via these helpers' callers):
            // centred fit => offset = (box - drawn)/2 on the padded axis.
            // Fractions outside the drawn image clamp to its edge so a
            // letterbox tap lands on the nearest picture edge, not beyond.
            fun fitFractionX(fx: Float, boxW: Float, boxH: Float): Float {
                val bmp = touchBmp ?: return fx.coerceIn(0f, 1f)
                if (boxW <= 0f || boxH <= 0f || bmp.width <= 0 || bmp.height <= 0) return fx.coerceIn(0f, 1f)
                val boxAspect = boxW / boxH
                val bmpAspect = bmp.width.toFloat() / bmp.height.toFloat()
                if (bmpAspect >= boxAspect) return fx.coerceIn(0f, 1f) // full width, no side bars
                val drawnW = boxH * bmpAspect
                val start = (boxW - drawnW) / 2f
                return ((fx * boxW - start) / drawnW).coerceIn(0f, 1f)
            }
            fun fitFractionY(fy: Float, boxW: Float, boxH: Float): Float {
                val bmp = touchBmp ?: return fy.coerceIn(0f, 1f)
                if (boxW <= 0f || boxH <= 0f || bmp.width <= 0 || bmp.height <= 0) return fy.coerceIn(0f, 1f)
                val boxAspect = boxW / boxH
                val bmpAspect = bmp.width.toFloat() / bmp.height.toFloat()
                if (bmpAspect <= boxAspect) return fy.coerceIn(0f, 1f) // full height, no top/bottom bars
                val drawnH = boxW / bmpAspect
                val start = (boxH - drawnH) / 2f
                return ((fy * boxH - start) / drawnH).coerceIn(0f, 1f)
            }
            fun injectTouch(fractionX: Float, fractionY: Float, longPress: Boolean) {
                val m = manualNow
                val s = sessionNow
                if (!isManualNow || m == null || s == null) {
                    resultLine = "Take over first — the agent has the phone, so that touch was not sent."
                    return
                }
                if (injectingNow) return
                injecting = true
                val (port, wPx, hPx) = previewPortAndSize()
                val x = (fractionX.coerceIn(0f, 1f) * wPx).roundToInt()
                    .coerceIn(0, (wPx - 1).coerceAtLeast(0))
                val y = (fractionY.coerceIn(0f, 1f) * hPx).roundToInt()
                    .coerceIn(0, (hPx - 1).coerceAtLeast(0))
                scope.launch {
                    val r = m.userInput(s) {
                        if (longPress) port.longPressXY(x, y, 800L) else port.tapXY(x, y)
                    }
                    val past = if (longPress) "Long-press" else "Tap"
                    resultLine = manualResultLine(r,
                        nullLine = "Not sent: manual control was lost (the agent has the phone again). Nothing was touched.",
                        okLine = "$past sent.",
                        failedLine = { result -> "$past failed: ${result.reason}" })
                    injecting = false
                }
            }
            // IMP-181 takeover keyboard helper: sends one key (or a short
            // chord) through the same manual gate as touches. Only keys the
            // port can act on are offered; nothing is echoed or retried.
            fun injectKey(keyCode: Int, label: String) {
                val m = manualNow
                val s = sessionNow
                if (!isManualNow || m == null || s == null) {
                    resultLine = "Take over first \u2014 the agent has the phone, so $label was not sent."
                    return
                }
                if (injectingNow) return
                injecting = true
                val port = previewPortAndSize().first
                scope.launch {
                    val r = m.userInput(s) { port.pressKey(keyCode) }
                    resultLine = manualResultLine(r,
                        nullLine = "Not sent: manual control was lost (the agent has the phone again). Nothing was pressed.",
                        okLine = "$label sent.",
                        failedLine = { result -> "$label failed: ${result.reason}" })
                    injecting = false
                }
            }
            // IMP-181 takeover swipe: one drag becomes one port.swipe
            // through the same manual gate as taps. Velocity scales the
            // duration (quick flicks race, slow drags linger), clamped
            // to the ports' own bounds.
            fun injectSwipe(fx1: Float, fy1: Float, fx2: Float, fy2: Float, velocityPx: Float) {
                val m = manualNow
                val s = sessionNow
                if (!isManualNow || m == null || s == null) {
                    resultLine = "Take over first \u2014 the agent has the phone, so that swipe was not sent."
                    return
                }
                if (injectingNow) return
                injecting = true
                val (port, wPx, hPx) = previewPortAndSize()
                fun px(fx: Float) = (fx.coerceIn(0f, 1f) * wPx).roundToInt().coerceIn(0, (wPx - 1).coerceAtLeast(0))
                fun py(fy: Float) = (fy.coerceIn(0f, 1f) * hPx).roundToInt().coerceIn(0, (hPx - 1).coerceAtLeast(0))
                val x1 = px(fx1); val y1 = py(fy1); val x2 = px(fx2); val y2 = py(fy2)
                val distPx = hypot((fx2 - fx1) * wPx, (fy2 - fy1) * hPx)
                val estMs = if (velocityPx > 1f) (distPx / velocityPx * 1000f).toLong() else DEFAULT_SWIPE_MS_VALUE
                val durationMs = estMs.coerceIn(MIN_SWIPE_MS_VALUE, MAX_SWIPE_MS_VALUE)
                scope.launch {
                    val r = m.userInput(s) { port.swipe(x1, y1, x2, y2, durationMs) }
                    resultLine = manualResultLine(r,
                        nullLine = "Not sent: manual control was lost (the agent has the phone again). Nothing was swiped.",
                        okLine = "Swipe sent.",
                        failedLine = { result -> "Swipe failed: ${result.reason}" })
                    injecting = false
                }
            }
            Box(
                // IMP-083: portrait frames keep their aspect (was fixed 300dp
                // + FillBounds, squashing portrait screenshots) without
                // growing unbounded: a tall portrait frame at full width
                // (9:19.5 on 360dp ~= 780dp) would push the takeover
                // buttons/type field off-screen. heightIn caps the box and
                // ContentScale.Fit letterboxes inside it, keeping taps on
                // the shown picture accurate (fractions are of the drawn
                // image: Fit centres it, so edge taps still land in-frame).
                Modifier.fillMaxWidth().heightIn(max = 420.dp)
                    .then(
                        if (touchBmp != null && touchBmp!!.height > 0) {
                            Modifier.aspectRatio(touchBmp!!.width.toFloat() / touchBmp!!.height.toFloat())
                        } else {
                            Modifier.height(300.dp)
                        },
                    )
                    .clip(RoundedCornerShape(16.dp)).background(c.fill)
                    .pointerInput(running.id) {
                        // IMP-181 takeover gestures in one gesture loop:
                        // release inside slop = tap, a static hold past the
                        // long-press timeout = long-press, movement past
                        // slop = one swipe (velocity-scaled, clamped).
                        // Static-hold long-press needs its own timer because
                        // a motionless finger emits no events at all.
                        val slop = viewConfiguration.touchSlop
                        val longMs = viewConfiguration.longPressTimeoutMillis
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            // IMP-083: fractions of the drawn picture (Fit
                            // may letterbox), so taps land where shown.
                            val startFx = if (size.width > 0) {
                                fitFractionX(
                                    down.position.x / size.width,
                                    size.width.toFloat(), size.height.toFloat(),
                                )
                            } else 0f
                            val startFy = if (size.height > 0) {
                                fitFractionY(
                                    down.position.y / size.height,
                                    size.width.toFloat(), size.height.toFloat(),
                                )
                            } else 0f
                            var dragged = false
                            var longFired = false
                            val tracker = VelocityTracker()
                            tracker.addPosition(down.uptimeMillis, down.position)
                            down.consume()
                            val heldJob = scope.launch {
                                delay(longMs.toLong())
                                if (!dragged) {
                                    longFired = true
                                    injectTouch(startFx, startFy, longPress = true)
                                }
                            }
                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    tracker.addPosition(change.uptimeMillis, change.position)
                                    val dist = hypot(
                                        (change.position.x - down.position.x).toDouble(),
                                        (change.position.y - down.position.y).toDouble(),
                                    ).toFloat()
                                    if (!dragged && dist > slop) {
                                        dragged = true
                                        heldJob.cancel()
                                    }
                                    if (!change.pressed) {
                                        val endFx = if (size.width > 0) {
                                            fitFractionX(
                                                change.position.x / size.width,
                                                size.width.toFloat(), size.height.toFloat(),
                                            )
                                        } else 0f
                                        val endFy = if (size.height > 0) {
                                            fitFractionY(
                                                change.position.y / size.height,
                                                size.width.toFloat(), size.height.toFloat(),
                                            )
                                        } else 0f
                                        when {
                                            dragged -> {
                                                val v = tracker.calculateVelocity()
                                                val vel = hypot(v.x.toDouble(), v.y.toDouble()).toFloat()
                                                injectSwipe(startFx, startFy, endFx, endFy, vel)
                                            }
                                            !longFired -> injectTouch(endFx, endFy, longPress = false)
                                        }
                                        change.consume()
                                        break
                                    }
                                    change.consume()
                                }
                            } finally {
                                heldJob.cancel()
                            }
                        }
                    },
            ) {
                val bmp = touchBmp
                if (bmp != null) {
                    Image(
                        bmp, contentDescription = "Live agent screen — tap to touch there",
                        contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        "screen unavailable — no readable frame; the Tap centre button below still taps the device centre while you hold manual control.",
                        style = ShiinaType.Hint, color = c.ink3,
                        modifier = Modifier.align(Alignment.Center).padding(12.dp),
                    )
                }
            }
            Text(
                "Tap, long-press, or swipe the preview; touches only land while you hold manual control.",
                style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(16.dp))
            Text(
                when {
                    manual == null ->
                        "No live manual-control handle for this run yet — tap/type are unavailable, but Send as steer and Stop below still work."
                    mcState == ManualControl.State.Manual ->
                        "You have the phone now (agent paused): tap anywhere on the preview or type into the focused field, then hand back to resume the agent."
                    mcState == ManualControl.State.Requesting ->
                        "Handing over — waiting for the agent's current action to finish…"
                    waitingTakeover ->
                        "The agent asked you to take over for a step (login, payment, or similar) and is paused waiting for your hand-back. Take over, do the step, then Hand back to tell it you finished — or Skip step."
                    else ->
                        "The agent has the phone. Take over to tap/type yourself, or send a steer instead."
                },
                style = ShiinaType.Caption, color = c.ink3,
            )
            Text("Manual control: ${mcState.name}", style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(12.dp))
            // IMP-050: FlowRow (not horizontalScroll) so the long takeover
            // labels wrap to a second visible line on 360dp instead of
            // clipping; every action stays visible without scrolling.
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (manual != null && mcState == ManualControl.State.Automatic) {
                    Text(
                        "Take over (pause agent)", style = ShiinaType.BodyStrong, color = c.accent,
                        modifier = Modifier.clickable(enabled = !injecting) {
                            injecting = true
                            resultLine = "Asking the agent to finish its current action and hand over…"
                            val m = manual
                            scope.launch {
                                val s = ManualControl.Session()
                                // Assigned before begin finishes so the dispose/
                                // back cleanup above can cancel+end this session
                                // even if the screen leaves mid-handover.
                                session = s
                                val ok = m?.begin(session = s) ?: false
                                if (ok) {
                                    resultLine = "You have the phone now."
                                } else {
                                    s.cancel()
                                    if (session === s) session = null
                                    resultLine = "The agent did not hand over (mid-action, or the run ended). Nothing was taken over — Send as steer below still works."
                                }
                                injecting = false
                            }
                        }.padding(8.dp),
                    )
                }
                if (isManual) {
                    Text(
                        "Hand back (resume agent)", style = ShiinaType.BodyStrong, color = c.ink,
                        modifier = Modifier.clickable(enabled = !injecting) { handBack(resolveTakeover = true) }.padding(8.dp),
                    )
                    Text(
                        "Refresh agent screen", style = ShiinaType.BodyStrong, color = c.ink,
                        modifier = Modifier.clickable(enabled = !injecting) {
                            injecting = true
                            val m = manual
                            scope.launch {
                                // reconfigure: drains manual input, re-reads the
                                // screen, and bumps the control version on success
                                // so the agent's stale plan/observation is dropped.
                                val ok = m?.reconfigure { state.liveScreenshotPng() != null } ?: false
                                resultLine = if (ok) {
                                    "Agent screen refreshed; the agent's old plan was dropped."
                                } else {
                                    "Could not refresh the agent screen (screen unavailable, or control was lost)."
                                }
                                injecting = false
                            }
                        }.padding(8.dp),
                    )
                }
                Text(
                    "Tap centre", style = ShiinaType.BodyStrong, color = if (isManual) c.ink else c.ink3,
                    modifier = Modifier.clickable(enabled = isManual && !injecting) {
                        injecting = true
                        val m = manual
                        val s = session
                        scope.launch {
                            val r = if (m != null && s != null) m.userInput(s) {
                                val (port, wPx, hPx) = previewPortAndSize()
                                port.tapXY(wPx / 2, hPx / 2)
                            } else null
                            resultLine = manualResultLine(r,
                                nullLine = "Not sent: manual control was lost (the agent has the phone again). Nothing was tapped.",
                                okLine = "Tap sent.",
                                failedLine = { result -> "Tap failed: ${result.reason}" })
                            injecting = false
                        }
                    }.padding(8.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            // IMP-181 takeover keyboard row: Back, Enter, and Delete go
            // through the same manual gate as touches and typing. Back
            // uses the port (the helper's injectKey on the virtual
            // display, a11y global back, or browser history), Enter the
            // soft-keyboard enter, Delete one DEL press. Each refuses
            // with a hint while the agent holds the phone.
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    "Back key", style = ShiinaType.BodyStrong, color = if (isManual) c.ink else c.ink3,
                    modifier = Modifier.clickable(enabled = isManual && !injecting) {
                        injectKey(android.view.KeyEvent.KEYCODE_BACK, "Back key")
                    }.padding(8.dp),
                )
                Text(
                    "Enter", style = ShiinaType.BodyStrong, color = if (isManual) c.ink else c.ink3,
                    modifier = Modifier.clickable(enabled = isManual && !injecting) {
                        injectKey(android.view.KeyEvent.KEYCODE_ENTER, "Enter")
                    }.padding(8.dp),
                )
                Text(
                    "Delete", style = ShiinaType.BodyStrong, color = if (isManual) c.ink else c.ink3,
                    modifier = Modifier.clickable(enabled = isManual && !injecting) {
                        injectKey(android.view.KeyEvent.KEYCODE_DEL, "Delete")
                    }.padding(8.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = typeText, onValueChange = { typeText = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Type into the focused field…", style = ShiinaType.Body, color = c.ink3) },
                    maxLines = 3,
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Type", style = ShiinaType.BodyStrong, color = if (isManual) c.accent else c.ink3,
                    modifier = Modifier.clickable(enabled = isManual && !injecting && typeText.isNotBlank()) {
                        injecting = true
                        val toType = typeText
                        val m = manual
                        val s = session
                        scope.launch {
                            val r = if (m != null && s != null) m.userInput(s) {
                                previewPortAndSize().first.typeText(null, null, toType)
                            } else null
                            resultLine = manualResultLine(r,
                                nullLine = "Not typed: manual control was lost (the agent has the phone again). Nothing was typed.",
                                okLine = "Typed.",
                                failedLine = { result -> "Type failed: ${result.reason}${result.hint?.let { " — $it" } ?: ""}" })
                            if (r is ActionResult.Ok) typeText = ""
                            injecting = false
                        }
                    }.padding(8.dp),
                )
                Text(
                    "Send as steer", style = ShiinaType.BodyStrong, color = c.ink,
                    modifier = Modifier.clickable(enabled = !injecting && typeText.isNotBlank()) {
                        state.queueSteer(typeText)
                        typeText = ""
                        resultLine = "Sent as steer to the running task."
                    }.padding(8.dp),
                )
            }
            resultLine?.let { line ->
                Text(line, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 8.dp))
            }
            Spacer(Modifier.height(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (waitingTakeover) {
                    // Agent-requested takeover: Skip resolves the parked
                    // HandBack ask as skipped (agent continues without the
                    // user's step) and drops any manual session we hold.
                    Text(
                        "Skip step", style = ShiinaType.BodyStrong, color = c.ink,
                        modifier = Modifier.clickable(enabled = !injecting) {
                            state.resolveNeed("Skip")
                            handBack { onClose() }
                        }.padding(8.dp),
                    )
                }
                Text("Stop task", style = ShiinaType.BodyStrong, color = c.bad, modifier = Modifier.clickable { handBack { state.stopTask(running.id) } }.padding(8.dp))
                Text("Close", style = ShiinaType.BodyStrong, color = c.ink, modifier = Modifier.clickable { handBack { onClose() } }.padding(8.dp))
            }
        }
    }
}

/** Feedback for a manual `userInput` attempt; each caller keeps its own verb/wording. */
private fun manualResultLine(
    result: ActionResult?,
    nullLine: String,
    okLine: String,
    failedLine: (ActionResult.Failed) -> String,
): String = when (result) {
    null -> nullLine
    is ActionResult.Ok -> okLine
    is ActionResult.Failed -> failedLine(result)
}

// IMP-181 takeover swipe bounds: the a11y port coerces swipe durations
// to 50..5000 ms, so clamping here keeps every port (virtual stroke,
// browser touch, a11y gesture) dispatched once with an in-range value.
private const val DEFAULT_SWIPE_MS_VALUE = DEFAULT_SWIPE_MS
private const val MIN_SWIPE_MS_VALUE = 50L
private const val MAX_SWIPE_MS_VALUE = 5_000L
