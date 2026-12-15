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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.run.ManualControl
import com.example.shiina.core.run.record.RunEvent
import com.example.shiina.core.safety.verify.AnswerSource
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlin.math.roundToInt

/**
 * A12/A13/A14 run detail page. Renders buildTimeline(runEvents) — label,
 * elapsed, typed/tapped inputs (detailOf activities), outcome — plus the
 * real screenshot bitmap only when one was recorded (screenshotPng bytes
 * from the a11y port; never a placeholder image). Live while running:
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
    val (header, steps) = remember(events, taskState) { buildTimeline(events, taskState) }
    var zoomPng by remember { mutableStateOf<ByteArray?>(null) }
    val screenshot by androidx.compose.runtime.produceState<ByteArray?>(initialValue = null, taskId) {
        value = if (events.any { it is RunEvent.Media }) state.liveScreenshotPng() else null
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
        if (screenshot != null) {
            GroupLabel("Screenshot")
            val bmp = remember(screenshot) { screenshot?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
            if (bmp != null) {
                Image(
                    bitmap = bmp.asImageBitmap(), contentDescription = "Run screenshot",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .clickable { zoomPng = screenshot },
                )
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
        if (sources.isNotEmpty()) SourceList(sources, onZoom = { zoomPng = screenshot })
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
        }
        val mediaIds = events.filterIsInstance<RunEvent.Media>().map { it.mediaId }
        if (mediaIds.isNotEmpty()) {
            Text(
                "Screenshots recorded: ${mediaIds.size} (ids ${mediaIds.joinToString(", ")}). Pixels are shown only from the live port above.",
                style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(top = 8.dp),
            )
        }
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

/** P62 SourceScreen list + screenshot tap→zoom (handled by caller via [onZoom]). */
@Composable
fun SourceScreen(sources: List<AnswerSource>, onZoom: () -> Unit = {}, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    if (sources.isEmpty()) return
    Column(modifier) {
        Text("Sources", style = ShiinaType.Label, color = c.ink3)
        sources.forEach { src ->
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp)
                    .then(if (src.mediaIds.isNotEmpty()) Modifier.clickable { onZoom() } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        listOfNotNull(src.place, src.title).joinToString(" · ").ifBlank { src.kind },
                        style = ShiinaType.Caption, color = c.ink2,
                    )
                    Text(
                        "Step ${src.step}" + if (src.mediaIds.isNotEmpty()) " · screenshot" else "",
                        style = ShiinaType.Hint, color = c.ink3,
                    )
                }
                if (src.mediaIds.isNotEmpty()) {
                    Icon(ShiinaIcons.ChevronRight, contentDescription = "View screenshot", tint = c.ink3, modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

@Composable
private fun SourceList(sources: List<AnswerSource>, onZoom: () -> Unit) {
    GroupLabel("Sources")
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            SourceScreen(sources, onZoom)
        }
    }
}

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
 * P60 AgentPip chrome: draggable picture-in-picture style card over the REAL
 * screenshot from AnyAppScreenPort.screenshotPng() (via [ChatState.liveScreenshotPng]).
 * Close collapses to a ClosedPip chip; orange while awaiting the user.
 * When no screenshot is available the body honestly says "screen unavailable".
 */
@Composable
fun AgentPip(
    state: ChatState,
    awaitingUser: Boolean,
    onOpenDetail: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    var closed by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }
    if (closed) {
        ClosedPipChip(awaitingUser, onReopen = { closed = false }, modifier = modifier)
        return
    }
    val png by androidx.compose.runtime.produceState<ByteArray?>(initialValue = null, awaitingUser) {
        value = state.liveScreenshotPng()
    }
    Box(
        modifier
            .offset { IntOffset(dragX.roundToInt(), dragY.roundToInt()) }
            .widthIn(max = 150.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(c.surface)
            .border(1.dp, if (awaitingUser) c.warnSolid else c.edge, RoundedCornerShape(14.dp))
            .clickable { onOpenDetail() }
            .then(
                Modifier.size(150.dp, 220.dp),
            ),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(8.dp).clip(CircleShape)
                        .background(if (awaitingUser) c.warnSolid else c.accent),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    if (awaitingUser) "Needs you" else "Agent screen",
                    style = ShiinaType.Micro, color = c.ink2, modifier = Modifier.weight(1f),
                )
                Icon(
                    Icons.Filled.Close, contentDescription = "Close agent screen", tint = c.ink2,
                    modifier = Modifier.size(16.dp).clickable { closed = true },
                )
            }
            Box(Modifier.fillMaxSize().padding(8.dp), contentAlignment = Alignment.Center) {
                val bmp = remember(png) { png?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
                if (bmp != null) {
                    Image(bmp.asImageBitmap(), contentDescription = "Live agent screen", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)))
                } else {
                    Text("screen unavailable", style = ShiinaType.Hint, color = c.ink3)
                }
            }
            // Draggable chrome: drag the handle strip to move the PiP.
            Box(
                Modifier.fillMaxWidth().height(18.dp).background(c.fill)
                    .pointerInput(Unit) {
                        detectDragGestures { change, drag ->
                            change.consume()
                            dragX += drag.x
                            dragY += drag.y
                        }
                    },
            )
        }
    }
}

/** ClosedPip chip shown bottom-right after AgentPip is closed (P60). */
@Composable
fun ClosedPipChip(awaitingUser: Boolean, onReopen: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.surface, shape = CircleShape, shadowElevation = 4.dp,
        border = androidx.compose.foundation.BorderStroke(1.dp, if (awaitingUser) c.warnSolid else c.edge),
        modifier = modifier.clickable { onReopen() },
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(8.dp).clip(CircleShape)
                    .background(if (awaitingUser) c.warnSolid else c.ink3),
            )
            Spacer(Modifier.width(6.dp))
            Text(if (awaitingUser) "Needs you" else "Agent screen", style = ShiinaType.Micro, color = c.ink2)
        }
    }
}

/**
 * P61 InteractiveOperationScreen: takeover shell over the live port.
 * Core ManualControl exists (begin/end/userInput state machine) but Shiina's
 * ChatLoopRunner wiring does not expose a live ManualControl instance to the
 * chat layer (grep: ManualControl used inside core ToolDispatcher only), so
 * this shell calls [ChatState.queueSteer]/stop through the task runner and
 * says so honestly instead of faking a takeover that never hands control.
 * Omitted entirely when [state] has no running task.
 */
@Composable
fun InteractiveOperationScreen(
    state: ChatState,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val running = state.runningTaskCard() ?: return
    val c = LocalShiinaColors.current
    val awaiting = running.phase == TaskPhase.NeedsYou
    Box(modifier.fillMaxSize().background(c.bg)) {
        Column(Modifier.fillMaxSize().padding(20.dp)) {
            Text("Interactive operation", style = ShiinaType.Title, color = c.ink)
            Text(running.title, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(16.dp))
            AgentPip(state, awaitingUser = awaiting)
            Spacer(Modifier.height(16.dp))
            Text(
                "Manual takeover: core ManualControl exists but is not exposed by the current runner wiring, so this screen routes through the task steer/stop path instead of a real control handover.",
                style = ShiinaType.Caption, color = c.ink3,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Stop task", style = ShiinaType.BodyStrong, color = c.bad, modifier = Modifier.clickable { state.stop() }.padding(8.dp))
                Text("Close", style = ShiinaType.BodyStrong, color = c.ink, modifier = Modifier.clickable { onClose() }.padding(8.dp))
            }
            ManualControlHandleNote()
        }
    }
}

@Composable
private fun ManualControlHandleNote() {
    // Reference so the absence of a live handle is explicit, not accidental.
    val kind = ManualControl.State.Automatic.name
    Text("Core control state machine: $kind (no live instance wired in ChatLoopRunner).", style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3, modifier = Modifier.padding(top = 4.dp))
}
