package com.example.shiina.chat

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.launch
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
    onScreenshot: (ByteArray) -> Unit = {},
) {
    val events by state.runEventsFlow(taskId).collectAsState()
    val taskState by state.runStateFlow(taskId).collectAsState()
    val tools = remember { com.example.shiina.ui.ToolLabels() }
    val (header, steps) = remember(events, taskState) { buildTimeline(events, taskState, toolLabel = tools::label) }
    var zoomPng by remember { mutableStateOf<ByteArray?>(null) }
    // P29/P61: this page's takeover caller (below), mounting the same
    // InteractiveOperationScreen ChatScreen mounts from DeskPill.
    var takeOverVisible by remember { mutableStateOf(false) }
    val mediaCount = events.count { it is RunEvent.Media }
    val screenshot by androidx.compose.runtime.produceState<ByteArray?>(initialValue = null, taskId, mediaCount) {
        value = if (mediaCount > 0) state.liveScreenshotPng() else null
    }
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
            val bmp = remember(screenshot) { screenshot?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
            if (bmp != null) {
                Row(verticalAlignment = Alignment.Top) {
                    Image(
                        bitmap = bmp.asImageBitmap(), contentDescription = "Run screenshot thumbnail",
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
        val sources = events.filterIsInstance<RunEvent.Sources>().lastOrNull()?.items.orEmpty()
        // P62: SourceScreen resolves screenshots by mediaId from
        // SourcePixelStore (pixels arrive via RunSink.media); the live
        // capture above stays only as its fallback zoom when no stored
        // frame matches a source. Excerpts key by observation id.
        val excerpts = events.filterIsInstance<RunEvent.Observed>()
            .filter { it.id != 0 }
            .associateBy({ it.id }, { it.text })
        if (sources.isNotEmpty()) {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            SourceList(
                sources,
                onZoomSource = if (screenshot != null) { { zoomPng = screenshot } } else null,
                excerpts = excerpts,
                // P62: persisted frames back the in-memory pixel store, so
                // sources still zoom after the process (or its 48-entry
                // pixel cache) is gone.
                resolvePng = { id ->
                    val rid = state.runIdFor(taskId)
                    SourcePixelStore.get(rid, id)
                        ?: rid?.let {
                            com.example.shiina.runrecords.RunEventsStore.screenFile(ctx, it, id)?.readBytes()
                        }
                },
            )
        }
        if (steps.isNotEmpty()) {
            GroupLabel(if (steps.size == 1) "1 step" else "${steps.size} steps")
            GroupCard {
                Column(Modifier.padding(start = 16.dp)) {
                    steps.forEach { s ->
                        Column(Modifier.padding(top = 10.dp, bottom = 10.dp, end = 16.dp)) {
                            Row {
                                Text("Step ${s.step}", style = ShiinaType.Label, color = LocalShiinaColors.current.ink3)
                                Text(s.title, style = ShiinaType.Body, color = LocalShiinaColors.current.ink, modifier = Modifier.weight(1f).padding(start = 8.dp))
                            }
                            Text(s.timingLabel, style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(top = 2.dp))
                            if (s.said.isNotBlank()) Text(s.said, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(top = 6.dp))
                            s.activities.forEach { a ->
                                Text(a, style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2, modifier = Modifier.padding(top = 3.dp))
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
        val bmp = remember(zoomPng) { zoomPng?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
        Dialog(onDismissRequest = { zoomPng = null }) {
            Surface(shape = RoundedCornerShape(16.dp), color = LocalShiinaColors.current.surface) {
                Column(Modifier.padding(12.dp)) {
                    if (bmp != null) {
                        Image(bmp.asImageBitmap(), contentDescription = "Screenshot zoom", contentScale = ContentScale.FillWidth, modifier = Modifier.fillMaxWidth())
                    } else {
                        Text("Screenshot could not be decoded.", style = ShiinaType.Caption, color = LocalShiinaColors.current.bad)
                    }
                    Text("Close", style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
                        modifier = Modifier.align(Alignment.End).padding(top = 8.dp).clickable { zoomPng = null })
                }
            }
        }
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
    val tapJob = remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val onOpenDetailNow by androidx.compose.runtime.rememberUpdatedState(onOpenDetail)
    val onCollapsedChangeNow by androidx.compose.runtime.rememberUpdatedState(onCollapsedChange)
    val collapsedNow by androidx.compose.runtime.rememberUpdatedState(collapsed)
    val png by androidx.compose.runtime.produceState<ByteArray?>(initialValue = null, awaitingUser) {
        // Live view: re-capture on an interval while the PiP is composed, not
        // a single frame frozen at first composition.
        while (true) {
            if (!collapsedNow) value = state.liveScreenshotPng()
            kotlinx.coroutines.delay(2_000L)
        }
    }
    val bmp = remember(png) { png?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
    androidx.compose.runtime.LaunchedEffect(bmp?.width, bmp?.height, resized) {
        if (!resized && bmp != null && bmp.width > 0 && bmp.height > 0) {
            // Desktop view: landscape frames (desktop/web) start wide,
            // phone frames tall; height always follows the frame aspect.
            widthDp = if (bmp.width > bmp.height) 320f else 260f
            heightDp = (widthDp * bmp.height / bmp.width).coerceIn(130f, 480f)
        }
    }
    // Reopening from the collapsed chip always starts windowed.
    androidx.compose.runtime.LaunchedEffect(collapsed) {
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
                                kotlinx.coroutines.delay(350L)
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
            if (bmp != null) {
                Image(bmp.asImageBitmap(), contentDescription = "Live agent screen", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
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
        // Bottom-right controls: magnifier − shrinks, magnifier + enlarges,
        // corners open the true full-screen view. Taps on these buttons are
        // consumed here so they never fall through to the frame tap above
        // (which would open the run detail).
        Row(
            Modifier.align(Alignment.BottomEnd).padding(6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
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
            bmp = bmp,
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
        border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge),
        modifier = Modifier.size(34.dp).clickable(onClick = onClick),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = description, tint = c.ink, modifier = Modifier.size(18.dp))
        }
    }
}

/**
 * True full-screen agent screen: a transparent, edge-to-edge dialog over
 * the whole window with the live frame fitted whole (never cropped) and
 * only a restore button — system Back also leaves it. Status and
 * navigation bars are hidden while it is up (immersive sticky). The frame
 * is the latest one the caller captured; no navigation happens here.
 */
@Composable
private fun AgentFullscreenDialog(
    bmp: android.graphics.Bitmap?,
    awaitingUser: Boolean,
    onClose: () -> Unit,
) {
    val c = LocalShiinaColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.DisposableEffect(Unit) {
        val activity = context as? android.app.Activity
        val window = activity?.window
        val controller = window?.let { androidx.core.view.WindowCompat.getInsetsController(it, it.decorView) }
        val wasStatus = controller?.isAppearanceLightStatusBars
        val wasNav = controller?.isAppearanceLightNavigationBars
        controller?.hide(androidx.core.view.WindowInsetsCompat.Type.statusBars() or
            androidx.core.view.WindowInsetsCompat.Type.navigationBars())
        controller?.systemBarsBehavior =
            androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        onDispose {
            controller?.show(androidx.core.view.WindowInsetsCompat.Type.statusBars() or
                androidx.core.view.WindowInsetsCompat.Type.navigationBars())
            if (wasStatus != null) controller.isAppearanceLightStatusBars = wasStatus
            if (wasNav != null) controller.isAppearanceLightNavigationBars = wasNav
        }
    }
    androidx.activity.compose.BackHandler { onClose() }
    Dialog(
        onDismissRequest = onClose,
        properties = androidx.compose.ui.window.DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black)
                .border(2.dp, if (awaitingUser) c.warnSolid else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(), contentDescription = "Live agent screen, full screen",
                    contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize(),
                )
            } else {
                Text(
                    "No agent screen frame yet.",
                    style = ShiinaType.Body, color = Color.White,
                )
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
}

/** ClosedPip dot shown after AgentPip is closed (P60); tap to reopen. */
@Composable
fun ClosedPipChip(awaitingUser: Boolean, onReopen: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.surface, shape = CircleShape, shadowElevation = 4.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (awaitingUser) c.warnSolid else c.edge),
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
@Composable
fun InteractiveOperationScreen(
    state: ChatState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = state.runningTaskCard() ?: return
    val c = LocalShiinaColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    // P61: live run state, to tell a user-initiated takeover (ManualControl
    // only) apart from an agent-requested one (WaitingTakeover parks the
    // loop on RunInput.HandBack, resolved via ChatState.resolveNeed).
    val runState by state.runStateFlow(running.id).collectAsState()
    val waitingTakeover = runState is TaskState.WaitingTakeover
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var typeText by remember { mutableStateOf("") }
    var resultLine by remember { mutableStateOf<String?>(null) }
    var injecting by remember { mutableStateOf(false) }
    // P61: the live per-run handle. ChatLoopRunner assigns it inside its IO
    // start coroutine, so poll briefly until it appears instead of freezing
    // a null read at first composition.
    var manual by remember(running.id) { mutableStateOf(state.runningManualControl() ?: state.manualControlFor(running.id)) }
    androidx.compose.runtime.LaunchedEffect(running.id) {
        while (manual == null) {
            kotlinx.coroutines.delay(1_000L)
            manual = state.runningManualControl() ?: state.manualControlFor(running.id)
        }
    }
    val mcState by androidx.compose.runtime.produceState(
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
    androidx.compose.runtime.DisposableEffect(manualForDispose, sessionForDispose) {
        onDispose {
            val m = manualForDispose
            val s = sessionForDispose
            if (m != null && s != null) {
                s.cancel()
                kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
                    .launch { runCatching { m.end(s) { true } } }
            }
        }
    }
    androidx.activity.compose.BackHandler { handBack { onClose() } }

    Box(modifier.fillMaxSize().background(c.bg)) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text("Interactive operation", style = ShiinaType.Title, color = c.ink)
            Text(running.title, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(16.dp))
            // P61 touch overlay: the live preview IS the touch surface.
            // The screenshot is shown FillBounds, so a tap fraction maps
            // linearly to device pixels. Taps inject through userInput
            // only while this screen's session owns Manual; in Automatic
            // they are refused with a hint (the Tap centre button below
            // stays as the labelled fallback when no frame is readable).
            val touchPng by androidx.compose.runtime.produceState<ByteArray?>(initialValue = null, running.id) {
                while (true) {
                    value = state.liveScreenshotPng()
                    kotlinx.coroutines.delay(2_000L)
                }
            }
            val touchBmp = remember(touchPng) { touchPng?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
            val manualNow by androidx.compose.runtime.rememberUpdatedState(manual)
            val sessionNow by androidx.compose.runtime.rememberUpdatedState(session)
            val isManualNow by androidx.compose.runtime.rememberUpdatedState(isManual)
            val injectingNow by androidx.compose.runtime.rememberUpdatedState(injecting)
            // The port + pixel size matching the preview's source (the same
            // priority as ChatState.liveScreenshotPng): Shiina's virtual
            // display, then the built-in browser page, then the main screen.
            // Fractions map into that source's pixels, so a touch lands where
            // the user tapped on the picture actually shown.
            fun previewPortAndSize(): Triple<com.example.shiina.core.screen.uistate.ScreenPort, Int, Int> {
                val host = com.example.shiina.cap.phone.vdisplay.VirtualDisplayHost.of(context)
                if (host.displayId.value > 0) {
                    return Triple(
                        com.example.shiina.cap.phone.vdisplay.virtualScreenPort(context),
                        host.width, host.height,
                    )
                }
                val bmp = touchBmp
                val tab = runCatching { com.example.shiina.browser.BrowserStore.of(context).currentTab }.getOrNull()
                if (tab != null && tab.url.value.isNotBlank()) {
                    val wv = tab.webView
                    val w = wv?.width?.takeIf { it > 0 } ?: bmp?.width ?: context.resources.displayMetrics.widthPixels
                    val h = wv?.height?.takeIf { it > 0 } ?: bmp?.height ?: context.resources.displayMetrics.heightPixels
                    return Triple(com.example.shiina.browser.BrowserStore.of(context).webPort, w, h)
                }
                val metrics = context.resources.displayMetrics
                return Triple(
                    com.example.shiina.a11y.AnyAppScreenPort(context),
                    bmp?.width?.takeIf { it > 0 } ?: metrics.widthPixels,
                    bmp?.height?.takeIf { it > 0 } ?: metrics.heightPixels,
                )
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
                    resultLine = when (r) {
                        null -> "Not sent: manual control was lost (the agent has the phone again). Nothing was touched."
                        is com.example.shiina.core.screen.uistate.ActionResult.Ok ->
                            if (longPress) "Long-press sent." else "Tap sent."
                        is com.example.shiina.core.screen.uistate.ActionResult.Failed ->
                            "${if (longPress) "Long-press" else "Tap"} failed: ${r.reason}"
                    }
                    injecting = false
                }
            }
            Box(
                Modifier.fillMaxWidth().height(300.dp).clip(RoundedCornerShape(16.dp)).background(c.fill)
                    .pointerInput(running.id) {
                        detectTapGestures(
                            onTap = { off ->
                                injectTouch(if (size.width > 0) off.x / size.width else 0f, if (size.height > 0) off.y / size.height else 0f, longPress = false)
                            },
                            onLongPress = { off ->
                                injectTouch(if (size.width > 0) off.x / size.width else 0f, if (size.height > 0) off.y / size.height else 0f, longPress = true)
                            },
                        )
                    },
            ) {
                val bmp = touchBmp
                if (bmp != null) {
                    Image(
                        bmp.asImageBitmap(), contentDescription = "Live agent screen — tap to touch there",
                        contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize(),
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
                "Tap the preview to touch there; long-press for a long press. Touches only land while you hold manual control.",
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                            resultLine = when (r) {
                                null -> "Not sent: manual control was lost (the agent has the phone again). Nothing was tapped."
                                is com.example.shiina.core.screen.uistate.ActionResult.Ok -> "Tap sent."
                                is com.example.shiina.core.screen.uistate.ActionResult.Failed -> "Tap failed: ${r.reason}"
                            }
                            injecting = false
                        }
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
                            resultLine = when (r) {
                                null -> "Not typed: manual control was lost (the agent has the phone again). Nothing was typed."
                                is com.example.shiina.core.screen.uistate.ActionResult.Ok -> "Typed."
                                is com.example.shiina.core.screen.uistate.ActionResult.Failed ->
                                    "Type failed: ${r.reason}${r.hint?.let { " — $it" } ?: ""}"
                            }
                            if (r is com.example.shiina.core.screen.uistate.ActionResult.Ok) typeText = ""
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
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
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
                Text("Stop task", style = ShiinaType.BodyStrong, color = c.bad, modifier = Modifier.clickable { handBack { state.stop() } }.padding(8.dp))
                Text("Close", style = ShiinaType.BodyStrong, color = c.ink, modifier = Modifier.clickable { handBack { onClose() } }.padding(8.dp))
            }
        }
    }
}
