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
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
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
fun UserTurn(msg: ChatMsg, state: ChatState? = null) {
    val c = LocalShiinaColors.current
    val bubble: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.End,
        ) {
            if (msg.attachments.isNotEmpty()) FileCards(msg.attachments)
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
    if (state != null) MessageLongPress(msg, state) { bubble() } else bubble()
}

/** P69 FileCards for file/attachment turns. */
@Composable
fun FileCards(attachments: List<Attachment>) {
    val c = LocalShiinaColors.current
    if (attachments.isEmpty()) return
    Row(modifier = Modifier.padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        attachments.forEach { att ->
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
                Text(att.name, style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
            }
        }
    }
}

@Composable
fun AssistantTurn(msg: ChatMsg, onUndoMemory: (NoteLine) -> Unit = {}, state: ChatState? = null, onOpenRunDetail: (String) -> Unit = {}) {
    val c = LocalShiinaColors.current
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            if (msg.toolChip != null) {
                Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
                    Text(msg.toolChip, style = ShiinaType.Micro, color = c.ink3, modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp))
                }
                Spacer(Modifier.height(8.dp))
            }
            Surface(color = c.answer, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 360.dp)) {
                Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                    // P72: assistant bubbles render Markdown.
                    MarkdownText(msg.text)
                }
            }
            // P67 ScreenMessage only when the turn has screenshot metadata.
            if (msg.hasScreenshot) {
                Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Text("Screenshot recorded for this turn.", style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
            // P69 generated media cards only when the turn carries them.
            GeneratedMediaCards(msg)
            if (msg.noteLines.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Column {
                    msg.noteLines.forEach { line ->
                        Text(
                            line.text,
                            style = ShiinaType.Hint,
                            color = c.ink3,
                            modifier = Modifier
                                .then(if (line.undoToken != null) Modifier.clickable { onUndoMemory(line) } else Modifier)
                                .padding(vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
    if (state != null) MessageLongPress(msg, state) { body() } else body()
}

/** P69: GeneratedAudio/Video cards from real turn fields; omitted when empty. */
@Composable
fun GeneratedMediaCards(msg: ChatMsg) {
    val c = LocalShiinaColors.current
    if (msg.audios.isEmpty() && msg.videos.isEmpty()) return
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        msg.audios.forEach { audio ->
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = c.ink2, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(audio.path.substringAfterLast('/'), style = ShiinaType.Caption, color = c.ink, maxLines = 1)
                        audio.durationMs?.let { Text(ChatLogic.formatClock((it / 1000).toInt()), style = ShiinaType.Hint, color = c.ink3) }
                    }
                }
            }
        }
        msg.videos.forEach { video ->
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = c.ink2, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.size(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(video.path.substringAfterLast('/'), style = ShiinaType.Caption, color = c.ink, maxLines = 1)
                        if (video.width > 0) Text("${video.width}×${video.height}", style = ShiinaType.Hint, color = c.ink3)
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
fun WorkBlock(progress: String, steps: List<TaskStep>, elapsedSeconds: Int, paused: Boolean = false, onSeeProcess: () -> Unit = {}) {
    val c = LocalShiinaColors.current
    var expanded by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (paused) Box(Modifier.size(9.dp).clip(CircleShape).background(c.warnSolid))
            else PulsingDot(c.accent)
            Spacer(Modifier.size(8.dp))
            Text(if (paused) "Paused" else progress, style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.ink, modifier = Modifier.weight(1f), maxLines = 1)
            Text(ChatLogic.formatClock(elapsedSeconds), style = ShiinaType.Hint, color = c.ink3)
        }
        if (expanded) {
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
        }
        Row(Modifier.padding(start = 16.dp, top = 4.dp)) {
            Text(
                if (expanded) "Show less" else "See how it went ›",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { expanded = !expanded }.padding(4.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                "See process ›", style = ShiinaType.Caption, color = c.accent,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onSeeProcess() }.padding(4.dp),
            )
        }
    }
}
