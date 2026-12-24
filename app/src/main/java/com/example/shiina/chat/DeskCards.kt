package com.example.shiina.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shiina.core.ChatLogic
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.runrecords.RunEventsStore

/** Steps shown expanded on the card; older steps collapse into one "N earlier steps" line (Shiina CARD_STEPS_SHOWN). */
private const val DeskCardStepsShown = 6

private val DeskCardShape = RoundedCornerShape(16.dp)
private val DeskChipShape = RoundedCornerShape(12.dp)
private val DeskTileShape = RoundedCornerShape(9.dp)

/** Shiina TrayText: Caption at 13sp/18sp (Shiina Caption is already that). */
private val DeskTrayText = ShiinaType.Caption
private val DeskClockText = ShiinaType.Hint.copy(fontFeatureSettings = "tnum")

/** Shiina NeedTitle: Value SemiBold. */
private val DeskNeedTitle = ShiinaType.Value.copy(fontWeight = FontWeight.SemiBold)

/**
 * Shiina's desk task card (`DeskTaskCard.kt`) adapted for Shiina's [TaskCard]:
 * running/queued/needs-you cards are a surface card with status dot, title,
 * current-step line, elapsed clock, expandable recent steps, an inline need
 * block when waiting on the user, and a Stop / See process footer. Finished
 * cards collapse to [DeskTaskDoneRow].
 */
@Composable
fun DeskTaskCardView(card: TaskCard, elapsedSeconds: () -> Int = { card.elapsedSeconds }, onStop: () -> Unit = {}, onSeeProcess: () -> Unit = {}, onNeed: (String) -> Unit = {}, onSeeHowItWent: () -> Unit = {}, onRetry: (() -> Unit)? = null) {
    if (card.phase == TaskPhase.Done || card.phase == TaskPhase.Failed || card.phase == TaskPhase.Cancelled) {
        DeskTaskDoneRow(card, onSeeProcess, onSeeHowItWent, onRetry)
        return
    }
    val c = LocalShiinaColors.current
    val needsYou = card.phase == TaskPhase.NeedsYou &&
        (card.needTitle != null || card.needBody != null || card.needOptions.isNotEmpty())
    var expanded by rememberSaveable(card.id) { mutableStateOf(card.expanded) }
    val steps = card.steps
    // IMP-083: tapping "N earlier steps" expands the full history on the card.
    var showAllSteps by rememberSaveable(card.id) { mutableStateOf(false) }
    // Second line: what is happening right now. NeedsYou shows what is being
    // waited on (first line of the need body, then its title); otherwise the
    // last step, or the phase label while queued, or "Getting ready".
    val stepLine = when {
        card.phase == TaskPhase.NeedsYou ->
            card.needBody?.lineSequence()?.firstOrNull { it.isNotBlank() }?.trim()
                ?: card.needTitle?.takeIf { it.isNotBlank() }
                ?: card.phase.label
        card.phase == TaskPhase.Queued -> steps.lastOrNull()?.label ?: card.phase.label
        else -> steps.lastOrNull()?.label ?: "Getting ready"
    }
    Surface(
        color = c.surface,
        shape = DeskCardShape,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        border = BorderStroke(if (needsYou) 1.dp else 0.5.dp, if (needsYou) c.warnSolid else c.edge),
        shadowElevation = 3.dp,
    ) {
        Column(Modifier.clip(DeskCardShape)) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(
                        enabled = steps.isNotEmpty(),
                        role = Role.Button,
                        onClickLabel = if (expanded) "Collapse" else "Expand",
                    ) { expanded = !expanded }
                    .padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                DeskStatusDot(card.phase)
                Column(Modifier.weight(1f)) {
                    Text(
                        card.title,
                        style = ShiinaType.BodyStrong.copy(fontSize = 15.sp, lineHeight = 20.sp),
                        color = c.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stepLine,
                        Modifier.padding(top = 1.dp),
                        style = DeskTrayText,
                        color = if (card.phase == TaskPhase.NeedsYou) c.warn else c.ink2,
                        // The task's own words (app names, titles) may need two lines.
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                if (card.phase == TaskPhase.Running || card.phase == TaskPhase.Queued || card.phase == TaskPhase.NeedsYou) {
                    Text(ChatLogic.formatClock(elapsedSeconds()), style = DeskClockText, color = c.ink3, maxLines = 1)
                }
                if (steps.isNotEmpty()) {
                    Icon(
                        ShiinaIcons.ChevronRight, null,
                        Modifier.size(16.dp).padding(16.dp).rotate(if (expanded) 90f else -90f),
                        tint = c.ink3,
                    )
                }
            }
            if (needsYou) {
                DeskNeedBlock(card, onNeed)
            }
            if (expanded && steps.isNotEmpty()) {
                val earlier = (steps.size - DeskCardStepsShown).coerceAtLeast(0)
                Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 6.dp)) {
                    if (earlier > 0 && !showAllSteps) {
                        // IMP-083: clickable — expands the full step history.
                        Text(
                            "$earlier earlier steps",
                            Modifier.clip(CircleShape)
                                .clickable(role = Role.Button) { showAllSteps = true }
                                .padding(start = 18.dp, bottom = 2.dp, top = 2.dp, end = 8.dp),
                            style = ShiinaType.Hint, color = c.accent,
                        )
                    }
                    val shown = if (showAllSteps) steps else steps.takeLast(DeskCardStepsShown)
                    shown.forEachIndexed { i, step ->
                        val last = i == shown.lastIndex
                        val kind = when {
                            step.state == StepState.Failed -> DeskStepKind.Failed
                            step.state == StepState.Waiting -> DeskStepKind.Waiting
                            !last -> DeskStepKind.Done
                            card.phase == TaskPhase.NeedsYou -> DeskStepKind.Waiting
                            else -> DeskStepKind.Current
                        }
                        DeskStepRow(step, kind, last)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    "Stop",
                    Modifier.clip(CircleShape).clickable(role = Role.Button) { onStop() }.padding(vertical = 9.dp),
                    style = DeskTrayText, fontWeight = FontWeight.Medium, color = c.ink2,
                )
                Text(
                    "See process ›",
                    Modifier.clip(CircleShape).clickable(role = Role.Button) { onSeeProcess() }.padding(vertical = 9.dp),
                    style = DeskTrayText, fontWeight = FontWeight.Medium, color = c.ink2,
                )
            }
        }
    }
}

/** Finished task collapsed to one grey row: circle check/x, "title · outcome", "How it went ›" / "See process ›". */
@Composable
private fun DeskTaskDoneRow(card: TaskCard, onSeeProcess: () -> Unit, onSeeHowItWent: () -> Unit = {}, onRetry: (() -> Unit)? = null) {
    val c = LocalShiinaColors.current
    val ok = card.phase == TaskPhase.Done
    // IMP-084: restored cards show "See process" only when the run's
    // persisted events.jsonl exists (checked off-Main); live cards always.
    val deskContext = LocalContext.current
    val persistedProcess by produceState(initialValue = card.liveRun, card.id, card.runId, card.liveRun) {
        value = if (card.liveRun) true else {
            val rid = card.runId
            if (rid.isNullOrBlank()) false else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                RunEventsStore.eventsFile(deskContext.applicationContext, rid)?.isFile == true
            }
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 4.dp)
            .clip(DeskChipShape)
            .then(if (persistedProcess) Modifier.clickable(role = Role.Button, onClick = onSeeProcess) else Modifier)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(18.dp).background(c.fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(if (ok) ShiinaIcons.Check else ShiinaIcons.Close, null, Modifier.size(11.dp), tint = c.ink2)
        }
        // The name may be long: only it is clipped, "· outcome" always stays
        // (upstream TaskDoneRow keeps the outcome beside a shortened title).
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Text(
                card.title, Modifier.weight(1f, fill = false),
                style = DeskTrayText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Text(
                " · ${deskOutcomeLabel(card.phase)}", style = DeskTrayText, color = c.ink2, maxLines = 1,
            )
        }
        // IMP-084: see persistedProcess above (events.jsonl gate).
        if (persistedProcess) {
            if (!ok && onRetry != null) {
                Text("Retry", style = DeskTrayText, color = c.accent, maxLines = 1,
                    modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { onRetry() }.padding(vertical = 4.dp))
            }
            Text("How it went ›", style = DeskTrayText, color = c.ink2, maxLines = 1,
                modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { onSeeHowItWent() }.padding(vertical = 4.dp))
            Text("See process ›", style = DeskTrayText, color = c.ink2, maxLines = 1,
                modifier = Modifier.clip(CircleShape).clickable(role = Role.Button) { onSeeProcess() }.padding(vertical = 4.dp))
        }
    }
}

private fun deskOutcomeLabel(phase: TaskPhase): String = when (phase) {
    TaskPhase.Done -> "Done"
    TaskPhase.Failed -> "Didn’t work out"
    TaskPhase.Cancelled -> "Stopped"
    else -> phase.label
}

private enum class DeskStepKind { Done, Current, Waiting, Failed }

/** One step on the card: dot on a short rail (line down to the next step), then the step label. */
@Composable
private fun DeskStepRow(step: TaskStep, kind: DeskStepKind, last: Boolean) {
    val c = LocalShiinaColors.current
    val dot = when (kind) {
        DeskStepKind.Done -> c.ink3.copy(alpha = 0.55f)
        DeskStepKind.Current -> c.ink
        DeskStepKind.Waiting -> c.warnSolid
        DeskStepKind.Failed -> c.bad
    }
    val ink = when (kind) {
        DeskStepKind.Done -> c.ink2
        DeskStepKind.Current -> c.ink
        DeskStepKind.Waiting -> c.warn
        DeskStepKind.Failed -> c.ink2
    }
    Row(
        Modifier.fillMaxWidth().height(IntrinsicSize.Min).padding(top = 3.dp, bottom = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(
            Modifier.width(8.dp).fillMaxHeight().padding(top = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier.size(7.dp)
                    .drawBehind {
                        if (kind == DeskStepKind.Waiting) {
                            drawCircle(c.warnSoft, radius = size.minDimension / 2 + 3.dp.toPx())
                        }
                    }
                    .background(dot, CircleShape),
            )
            if (!last) {
                Spacer(Modifier.height(4.dp))
                Box(Modifier.width(1.dp).weight(1f).background(c.hair))
            }
        }
        Column(Modifier.weight(1f)) {
            Text(step.label, style = DeskTrayText, color = ink)
            if (step.subtask != null) {
                Text(step.subtask, style = ShiinaType.Hint, color = c.ink3)
            }
        }
    }
}

/**
 * Inline need block inside the card (Shiina `NeedCard` inline variant): soft
 * warn tile, orange dot + title, body, one full-width button per option
 * ([TaskCard.needPrimary] is the accent one), and the type-below footer.
 */
@Composable
private fun DeskNeedBlock(card: TaskCard, onNeed: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Box(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 10.dp)) {
        Column(
            Modifier.fillMaxWidth().background(c.warnSoft, DeskTileShape)
                .padding(horizontal = 12.dp, vertical = 12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(8.dp).background(c.warnSolid, CircleShape))
                Text(card.needTitle ?: card.phase.label, style = DeskNeedTitle, color = c.ink)
            }
            val body = card.needBody
            if (!body.isNullOrBlank()) {
                Text(body, Modifier.padding(top = 6.dp), style = ShiinaType.Body, color = c.ink2)
            }
            if (card.needOptions.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    card.needOptions.forEach { opt ->
                        val primary = opt == card.needPrimary
                        Box(
                            Modifier.fillMaxWidth().height(42.dp)
                                .clip(DeskChipShape)
                                .background(if (primary) c.accent else c.fill)
                                .clickable(role = Role.Button) { onNeed(opt) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                opt, style = ShiinaType.BodyStrong,
                                color = if (primary) c.onAccent else c.ink,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            Text(
                if (card.needOptions.isNotEmpty()) {
                    "None of these? Type below or hold to talk."
                } else {
                    "Type below or hold to talk."
                },
                Modifier.fillMaxWidth().padding(top = 10.dp),
                style = ShiinaType.Hint, color = c.ink3, textAlign = TextAlign.Center,
            )
        }
    }
}

/** Status dot: expanding ring while running (ink), breathing halo when waiting on you (orange), static grey while queued. */
@Composable
private fun DeskStatusDot(phase: TaskPhase) {
    val c = LocalShiinaColors.current
    val color = when (phase) {
        TaskPhase.NeedsYou -> c.warnSolid
        TaskPhase.Running -> c.ink
        else -> c.ink3
    }
    val t by rememberInfiniteTransition(label = "desk-dot").animateFloat(
        0f, 1f,
        if (phase == TaskPhase.Running) {
            infiniteRepeatable<Float>(tween(1600, easing = LinearEasing))
        } else {
            infiniteRepeatable<Float>(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse)
        },
        label = "desk-dot-t",
    )
    Box(
        Modifier.size(8.dp)
            .drawBehind {
                val r = size.minDimension / 2
                when (phase) {
                    TaskPhase.Running -> drawCircle(
                        color.copy(alpha = 0.7f * (1f - t)),
                        radius = (r + 4.dp.toPx()) * (0.5f + 0.9f * t),
                        style = Stroke(2.dp.toPx()),
                    )
                    TaskPhase.NeedsYou -> drawCircle(
                        color.copy(alpha = 0.25f - 0.2f * t),
                        radius = (r + 4.dp.toPx()) * (1f + 0.3f * t),
                    )
                    else -> Unit
                }
            }
            .background(color, CircleShape),
    )
}

/** P66 KeptPageRow: only from Turn.keptPage data carried on TaskCard; omitted otherwise. Tapping opens the Browser at the kept page. */
@Composable
fun KeptPageRow(card: TaskCard, onOpen: () -> Unit = {}, modifier: Modifier = Modifier) {
    val page = card.keptPage ?: return
    val c = LocalShiinaColors.current
    Row(
        modifier.fillMaxWidth().padding(start = 2.dp, bottom = 6.dp).clip(DeskChipShape)
            .clickable { onOpen() }.padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(18.dp).background(c.fill, CircleShape), contentAlignment = Alignment.Center) {
            Icon(ShiinaIcons.Link, null, Modifier.size(11.dp), tint = c.ink2)
        }
        Text("Kept open: $page", Modifier.weight(1f), style = DeskTrayText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** P60 Draggable DeskPill for a running task (compact; full AgentPip chrome lives in RunDetailPage). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DeskPill(card: TaskCard, onStop: () -> Unit = {}, onSeeProcess: () -> Unit = {}, modifier: Modifier = Modifier, onTakeOver: () -> Unit = {}, elapsedSeconds: () -> Int = { card.elapsedSeconds }) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.glass, shape = RoundedCornerShape(17.dp), shadowElevation = 6.dp,
        border = BorderStroke(0.5.dp, c.glassEdge),
        modifier = modifier,
    ) {
        // IMP-050: FlowRow wraps the 7 pill items onto a second line on
        // 360dp instead of clipping Take over/Stop/See process off-screen.
        // Callbacks/labels unchanged; only layout wraps. FlowRow (foundation
        // 1.7.6) has no itemVerticalAlignment param, so per-item align()
        // replaces Row's verticalAlignment (FlowRowScope extends RowScope).
        FlowRow(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(Modifier.align(Alignment.CenterVertically)) { DeskStatusDot(card.phase) }
            Spacer(Modifier.width(8.dp).align(Alignment.CenterVertically))
            Text(card.title, style = DeskTrayText, fontWeight = FontWeight.Medium, color = c.ink, maxLines = 1, modifier = Modifier.weight(1f, fill = false).align(Alignment.CenterVertically))
            Spacer(Modifier.width(8.dp).align(Alignment.CenterVertically))
            Text(
                if (card.phase == TaskPhase.NeedsYou) "Needs you" else card.phase.label,
                style = DeskTrayText, color = if (card.phase == TaskPhase.NeedsYou) c.warn else c.ink2, maxLines = 1,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            Spacer(Modifier.width(8.dp).align(Alignment.CenterVertically))
            Text(ChatLogic.formatClock(elapsedSeconds()), style = DeskClockText, color = c.ink3, modifier = Modifier.align(Alignment.CenterVertically))
            Spacer(Modifier.width(4.dp).align(Alignment.CenterVertically))
            Text(
                "Take over", style = DeskTrayText, color = c.ink2,
                modifier = Modifier.align(Alignment.CenterVertically).clip(CircleShape).clickable(role = Role.Button) { onTakeOver() }.padding(4.dp),
            )
            Text(
                "Stop", style = DeskTrayText, fontWeight = FontWeight.Medium, color = c.ink2,
                modifier = Modifier.align(Alignment.CenterVertically).clip(CircleShape).clickable(role = Role.Button) { onStop() }.padding(4.dp),
            )
            Text(
                "See process ›", style = DeskTrayText, color = c.accent,
                modifier = Modifier.align(Alignment.CenterVertically).clip(CircleShape).clickable(role = Role.Button) { onSeeProcess() }.padding(4.dp),
            )
        }
    }
}

/**
 * Opt-in agent-screen pin: shown in the conversation once a task's screen has
 * opened. Tapping pins (or unpins) the live preview; it only shows/hides the
 * PiP and never starts, stops, or steers the task.
 */
@Composable
fun PinScreenPill(pinned: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.glass, shape = RoundedCornerShape(17.dp), shadowElevation = 6.dp,
        border = BorderStroke(0.5.dp, c.glassEdge),
        modifier = modifier.clip(CircleShape).clickable(role = Role.Button) { onClick() },
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                ShiinaIcons.Maximize,
                contentDescription = if (pinned) "Unpin agent screen" else "Pin agent screen",
                tint = c.accent,
                modifier = Modifier.size(15.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                if (pinned) "Unpin screen" else "Pin screen",
                style = DeskTrayText, color = c.ink, fontWeight = FontWeight.Medium, maxLines = 1,
            )
        }
    }
}

/** P65 FollowUpBar: queued steers above the composer with per-item cancel. */
@Composable
fun FollowUpBar(state: ChatState) {
    val c = LocalShiinaColors.current
    if (state.queuedSteers.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        state.queuedSteers.forEach { steer ->
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Steer queued", style = ShiinaType.Micro, color = c.accent)
                    Spacer(Modifier.width(8.dp))
                    Text(steer.text, style = ShiinaType.Hint, color = c.ink2, maxLines = 1, modifier = Modifier.weight(1f))
                    Icon(
                        ShiinaIcons.Close, contentDescription = "Cancel steer", tint = c.ink3,
                        modifier = Modifier.size(16.dp).clickable(role = Role.Button) { state.cancelSteer(steer.id) }.padding(2.dp),
                    )
                }
            }
        }
    }
}

/**
 * P62/P67/P69 extras under a finished card: kept page and generated media.
 * What the task saw (source excerpts, screenshot thumbnails) is deliberately
 * NOT shown in the conversation -- it stays on the run-detail page
 * ([SourceList] via "See process"), keeping the chat to the user's words and
 * the answer. The answer bubble's one-line Sources capsule is the only
 * trace of it here.
 */
@Composable
fun DeskTaskExtras(card: TaskCard, onOpenKeptPage: () -> Unit = {}, workspaceId: String? = null) {
    Column(Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 8.dp)) {
        KeptPageRow(card, onOpenKeptPage)
        // Generated media on restored cards (P69) via the same cards as bubbles.
        if (card.audios.isNotEmpty() || card.videos.isNotEmpty()) {
            // IMP-085: media lives in the owning conversation's workspace.
            GeneratedMediaCards(ChatMsg(role = com.example.shiina.chat.Role.Assistant, text = "", audios = card.audios, videos = card.videos), workspaceId = workspaceId)
        }
    }
}
