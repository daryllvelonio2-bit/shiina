package com.example.shiina.chat

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.userBubble

@Composable
fun PulsingDot(color: Color, size: androidx.compose.ui.unit.Dp = 9.dp) {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "alpha")
    Box(Modifier.size(size).alpha(a).clip(CircleShape).background(color))
}

/** Centered small grey time mark between exchanges (today: "12:33 am"). */
@Composable
fun TimeMarkLine(ms: Long) {
    val c = LocalShiinaColors.current
    Text(
        ChatLogic.formatTimeMark(ms, System.currentTimeMillis()),
        modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
        style = ShiinaType.Hint, color = c.ink3,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1,
    )
}

@Composable
fun UserTurn(msg: ChatMsg) {
    val c = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.End,
    ) {
        if (msg.attachments.isNotEmpty()) {
            Row(modifier = Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                msg.attachments.forEach { att ->
                    Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
                        Text(att.name, style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                    }
                }
            }
        }
        Surface(color = c.userBubble, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 320.dp)) {
            if (msg.text.isNotEmpty()) {
                Text(
                    msg.text, style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)),
                    color = c.ink, modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                )
            }
        }
    }
}

@Composable
fun AssistantTurn(msg: ChatMsg) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        if (msg.toolChip != null) {
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
                Text(msg.toolChip, style = ShiinaType.Micro, color = c.ink3, modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp))
            }
            Spacer(Modifier.height(8.dp))
        }
        Surface(color = c.answer, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 360.dp)) {
            val answerStyle = ShiinaType.Body.copy(
                fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp),
                lineHeight = androidx.compose.ui.unit.TextUnit(23.5f, androidx.compose.ui.unit.TextUnitType.Sp),
                letterSpacing = androidx.compose.ui.unit.TextUnit(0.2f, androidx.compose.ui.unit.TextUnitType.Sp),
            )
            Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                msg.text.split("\n").forEachIndexed { idx, line ->
                    if (line.isBlank()) {
                        Spacer(Modifier.height(6.dp))
                    } else if (line.startsWith("•")) {
                        if (idx > 0) Spacer(Modifier.height(3.dp))
                        Row {
                            Text("•", style = answerStyle, color = c.ink3)
                            Spacer(Modifier.size(8.dp))
                            Text(line.removePrefix("•").trim(), style = answerStyle, color = c.body, modifier = Modifier.weight(1f))
                        }
                    } else {
                        if (idx > 0) Spacer(Modifier.height(3.dp))
                        Text(line, style = answerStyle, color = c.body)
                    }
                }
            }
        }
    }
}

@Composable
fun ThinkingBubble() {
    val c = LocalShiinaColors.current
    Surface(color = c.answer, shape = RoundedCornerShape(16.dp)) {
        Row(modifier = Modifier.padding(horizontal = 13.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            CitiesDots()
            Spacer(Modifier.size(8.dp))
            Text("Thinking", style = ShiinaType.Caption, color = c.ink3)
        }
    }
}

@Composable
fun CitiesDots() {
    val c = LocalShiinaColors.current
    val t = rememberInfiniteTransition(label = "dots")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(3) { i ->
            val a by t.animateFloat(0.3f, 1f, infiniteRepeatable(tween(500 + i * 150, delayMillis = i * 150), RepeatMode.Reverse), label = "dot$i")
            Box(Modifier.size(6.dp).alpha(a).clip(CircleShape).background(c.ink3))
        }
    }
}

@Composable
fun WorkBlock(progress: String, steps: List<TaskStep>, elapsedSeconds: Int, paused: Boolean = false) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (paused) Box(Modifier.size(9.dp).clip(CircleShape).background(c.warnSolid))
            else PulsingDot(c.accent)
            Spacer(Modifier.size(8.dp))
            Text(if (paused) "Paused" else progress, style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.ink, modifier = Modifier.weight(1f))
            Text(ChatLogic.formatClock(elapsedSeconds), style = ShiinaType.Hint, color = c.ink3)
        }
        Spacer(Modifier.height(8.dp))
        steps.takeLast(5).forEachIndexed { idx, step ->
            Row {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(6.dp).clip(CircleShape)
                            .background(when (step.state) { StepState.Current -> if (paused) c.warnSolid else c.accent; StepState.Failed -> c.bad; else -> c.ink3 }),
                    )
                    if (idx < steps.takeLast(5).lastIndex) Box(Modifier.size(width = 1.dp, height = 14.dp).background(c.hair))
                }
                Spacer(Modifier.size(10.dp))
                Column(Modifier.padding(bottom = 6.dp)) {
                    Text(
                        step.label,
                        style = ShiinaType.Caption.copy(fontWeight = if (step.state == StepState.Current) androidx.compose.ui.text.font.FontWeight.Medium else androidx.compose.ui.text.font.FontWeight.Normal),
                        color = if (step.state == StepState.Current) c.ink else c.ink2,
                    )
                    if (step.subtask != null) Text(step.subtask, style = ShiinaType.Hint, color = c.ink3)
                }
            }
        }
        Text("See how it went ›", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(start = 16.dp, top = 4.dp))
    }
}

@Composable
fun TaskCardView(card: TaskCard, onToggle: () -> Unit, onStop: () -> Unit, onNeed: (String) -> Unit) {
    val c = LocalShiinaColors.current
    if (card.phase == TaskPhase.Done || card.phase == TaskPhase.Failed || card.phase == TaskPhase.Cancelled) {
        // Finished tasks collapse to one muted row: icon, "Title · outcome", "See process ›".
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 2.dp, bottom = 8.dp)
                .clip(RoundedCornerShape(12.dp)).clickable { onToggle() }.padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(18.dp).clip(CircleShape).background(c.fill), contentAlignment = Alignment.Center) {
                Icon(
                    if (card.phase == TaskPhase.Failed) Icons.Filled.Close else Icons.Filled.Check,
                    contentDescription = null,
                    tint = c.ink2, modifier = Modifier.size(11.dp),
                )
            }
            Text(
                "${card.title} · ${card.phase.label}", style = ShiinaType.Caption,
                color = c.ink2, modifier = Modifier.weight(1f), maxLines = 1,
            )
            Text("See process ›", style = ShiinaType.Caption, color = c.ink2, maxLines = 1)
        }
        return
    }
    val needsYou = card.phase == TaskPhase.NeedsYou
    Surface(
        color = c.surface, shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        border = androidx.compose.foundation.BorderStroke(if (needsYou) 1.dp else 0.5.dp, if (needsYou) c.warnSolid else c.edge),
        shadowElevation = 3.dp,
    ) {
        Column {
            Row(
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when (card.phase) {
                    TaskPhase.Running -> PulsingDot(c.ink, 8.dp)
                    TaskPhase.NeedsYou -> PulsingDot(c.warnSolid, 8.dp)
                    else -> Box(Modifier.size(8.dp).clip(CircleShape).background(c.ink3))
                }
                Spacer(Modifier.size(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(card.title, style = ShiinaType.BodyStrong.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.ink, maxLines = 1)
                    Text(
                        if (needsYou) (card.needTitle ?: "Needs you") else card.steps.firstOrNull { it.state == StepState.Current }?.label ?: "Getting ready",
                        style = ShiinaType.Caption, color = if (needsYou) c.warn else c.ink2, maxLines = 1,
                    )
                }
                Text(ChatLogic.formatClock(card.elapsedSeconds), style = ShiinaType.Hint, color = c.ink3)
                Spacer(Modifier.size(6.dp))
                Text("⌄", style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.rotate(if (card.expanded) 180f else 0f).clickable { onToggle() })
            }
            if (card.expanded) {
                if (card.steps.size > 6) {
                    Text("${card.steps.size - 6} earlier steps", style = ShiinaType.Hint, color = c.ink3, modifier = Modifier.padding(start = 32.dp, bottom = 4.dp))
                }
                Column(Modifier.padding(horizontal = 14.dp)) {
                    card.steps.takeLast(6).forEach { step ->
                        Row(modifier = Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(7.dp).clip(CircleShape)
                                    .background(when (step.state) { StepState.Current -> if (needsYou) c.warnSolid else c.ink; StepState.Failed -> c.bad; else -> c.ink3.copy(alpha = 0.55f) }),
                            )
                            Spacer(Modifier.size(10.dp))
                            Text(step.label, style = ShiinaType.Caption, color = if (step.state == StepState.Current) c.ink else c.ink2, modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
            if (needsYou && card.needTitle != null) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        .clip(RoundedCornerShape(9.dp)).background(c.warnSoft).padding(12.dp),
                ) {
                    Text(card.needTitle, style = ShiinaType.BodyStrong, color = c.ink)
                    if (card.needBody != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(card.needBody, style = ShiinaType.Body, color = c.ink2)
                    }
                    Spacer(Modifier.height(10.dp))
                    card.needOptions.forEach { opt ->
                        val primary = opt == card.needPrimary
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp).height(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (primary) c.accent else c.fill)
                                .clickable { onNeed(opt) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(opt, style = ShiinaType.BodyStrong, color = if (primary) c.onAccent else c.ink)
                        }
                    }
                    Text("None of these? Type below or hold to talk.", style = ShiinaType.Hint, color = c.ink3)
                }
            }
            Box(Modifier.fillMaxWidth().height(0.5.dp).background(c.hair))
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Stop", style = ShiinaType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.ink2, modifier = Modifier.clickable { onStop() }.padding(4.dp))
                Text("See process ›", style = ShiinaType.Caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.ink2)
            }
        }
    }
}
