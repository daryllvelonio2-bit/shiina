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
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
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
                    // P72: assistant bubbles render Markdown; P70 splits a
                    // pre-sources-era "依据:" tail into the evidence capsule.
                    val (main, _) = splitEvidence(msg.text)
                    MarkdownText(main)
                }
            }
            // P67 ScreenMessage only when the turn has screenshot metadata.
            if (msg.hasScreenshot) {
                Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Text("Screenshot recorded for this turn.", style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
            // P70 ChatEvidence capsule: sources of this turn, when known.
            ChatEvidence(msg.evidence, onClick = { msg.evidenceTaskId?.let(onOpenRunDetail) })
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

/** P69: GeneratedAudio/Video cards from real turn fields; omitted when empty. Tap opens the file. */
@Composable
fun GeneratedMediaCards(msg: ChatMsg) {
    val c = LocalShiinaColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    if (msg.audios.isEmpty() && msg.videos.isEmpty()) return
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        msg.audios.forEach { audio ->
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable { openMediaFile(context, audio.path, "audio/*") }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play audio", tint = c.ink2, modifier = Modifier.size(18.dp))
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
                Row(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable { openMediaFile(context, video.path, "video/*") }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "Play video", tint = c.ink2, modifier = Modifier.size(18.dp))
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

/** Opens a workspace media file with the system player (P69); missing files just don't open. */
private fun openMediaFile(context: android.content.Context, workspacePath: String, mime: String) {
    val rel = workspacePath.removePrefix("/workspace/").trimStart('/')
    if (rel.startsWith("/") || rel.contains("..")) return
    val file = java.io.File(
        com.example.shiina.files.SandboxWorkspaceDirs.dirFor(context, "shiina-chat"), rel,
    )
    val uri = runCatching {
        androidx.core.content.FileProvider.getUriForFile(
            context.applicationContext, "${context.packageName}.fileprovider", file,
        )
    }.getOrNull() ?: return
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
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
fun WorkBlock(progress: String, steps: List<TaskStep>, elapsedSeconds: Int, paused: Boolean = false, onSeeProcess: () -> Unit = {}, onSeeHowItWent: () -> Unit = {}) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (paused) Box(Modifier.size(9.dp).clip(CircleShape).background(c.warnSolid))
            else PulsingDot(c.accent)
            Spacer(Modifier.size(8.dp))
            Text(if (paused) "Paused" else progress, style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.ink, modifier = Modifier.weight(1f), maxLines = 1)
            Text(ChatLogic.formatClock(elapsedSeconds), style = ShiinaType.Hint, color = c.ink3)
        }
        if (steps.isNotEmpty()) {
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
                "See how it went ›",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onSeeHowItWent() }.padding(4.dp),
            )
            Spacer(Modifier.size(8.dp))
            Text(
                "See process ›", style = ShiinaType.Caption, color = c.accent,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { onSeeProcess() }.padding(4.dp),
            )
        }
    }
}

/**
 * P70 ChatEvidence: the "sources" capsule under an answer. Shown only when
 * the turn carries real evidence (a RunEvent.Sources entry); tap opens the
 * run detail's sources. Never a placeholder count.
 */
@Composable
fun ChatEvidence(
    evidence: EvidenceSource?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (evidence == null) return
    val c = LocalShiinaColors.current
    val label = sourceLabel(evidence)
    Surface(
        color = c.fill, shape = RoundedCornerShape(16.dp),
        modifier = modifier.padding(top = 6.dp),
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(16.dp)).clickable { onClick() }
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = ShiinaType.Hint, color = c.ink2, maxLines = 1)
            Spacer(Modifier.width(4.dp))
            Icon(
                ShiinaIcons.ChevronRight, contentDescription = "View sources",
                tint = c.ink3, modifier = Modifier.size(14.dp),
            )
        }
    }
}

/**
 * P67 ScreenMessage rows of a user turn: each [[screen:id]] line with its
 * stored metadata (app + time + note). The thumbnail decodes from the
 * conversation workspace's screens/<id>.jpg when present; a missing image
 * says so instead of showing placeholder art.
 */
@Composable
fun ScreenMessageRows(
    screens: List<MsgScreen>,
    workspaceDir: java.io.File,
    modifier: Modifier = Modifier,
) {
    if (screens.isEmpty()) return
    val c = LocalShiinaColors.current
    Column(modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        screens.forEach { screen ->
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    ScreenThumb(workspaceDir, screen.id)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        Text(
                            listOfNotNull("Your screen", screen.app, screen.takenAtMs?.let { screenClock(it) })
                                .joinToString(" · "),
                            style = ShiinaType.Hint, color = c.ink2, maxLines = 1,
                        )
                    }
                    if (!screen.note.isNullOrBlank()) {
                        Text(screen.note, style = ShiinaType.Caption, color = c.ink3, modifier = Modifier.padding(top = 2.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ScreenThumb(workspaceDir: java.io.File, id: String) {
    val c = LocalShiinaColors.current
    val img by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(initialValue = null, id) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val file = java.io.File(java.io.File(workspaceDir, "screens"), "$id.jpg")
            if (!file.isFile) null else runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 720) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                android.graphics.BitmapFactory.decodeFile(file.path, opts)?.asImageBitmap()
            }.getOrNull()
        }
    }
    val bitmap = img
    if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap, contentDescription = "Sent screen",
            contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
            modifier = Modifier.fillMaxWidth().height(160.dp).clip(RoundedCornerShape(10.dp)),
        )
    } else {
        Text("Screen image not available", style = ShiinaType.Hint, color = c.ink3)
    }
}

private fun screenClock(ms: Long): String =
    java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

/** [[screen:id]] lines of [rawUserText] (metadata comes from the stored note). */
fun parseScreenLines(rawUserText: String): List<MsgScreen> =
    com.example.shiina.core.screen.user.UserScreenMessage.parse(rawUserText).screens.map { id -> MsgScreen(id = id) }

/** Metadata lookup for one stored screen note (screens/<id>.json via core UserScreenJson). */
fun screenNote(workspaceDir: java.io.File, id: String): MsgScreen? = runCatching {
    val file = java.io.File(java.io.File(workspaceDir, "screens"), "$id.json")
    if (!file.isFile) return null
    val screen = com.example.shiina.core.screen.user.UserScreenJson.decode(file.readText()) ?: return null
    MsgScreen(
        id = screen.id,
        app = screen.app.takeIf { it.isNotBlank() },
        takenAtMs = screen.takenAt,
        note = screen.lines.firstOrNull()?.text,
    )
}.getOrNull()

/** P70: evidence of a run from its events (Sources event, else last-media fallback). */
fun evidenceSource(
    events: List<com.example.shiina.core.run.record.RunEvent>,
    appLabel: (String) -> String = { it },
): EvidenceSource? {
    val sources = events.filterIsInstance<com.example.shiina.core.run.record.RunEvent.Sources>()
        .lastOrNull()?.items.orEmpty()
    if (sources.isNotEmpty()) {
        fun where(p: String?) = p?.let { evidencePlaceLabel(it, appLabel) }
        val items = sources.map { s ->
            listOfNotNull("Step ${s.step}", where(s.place), s.title).joinToString(" · ")
        }
        return EvidenceSource(
            place = sources.asReversed().firstNotNullOfOrNull { where(it.place) },
            screenshots = sources.flatMap { it.mediaIds }.distinct(),
            items = items,
        )
    }
    val shots = events.filterIsInstance<com.example.shiina.core.run.record.RunEvent.Media>()
    val lastStep = shots.maxOfOrNull { it.step } ?: return null
    val place = shots.lastOrNull { it.place != null }?.place?.let { p ->
        if (p.startsWith(WEBSITE_PREFIX)) p.removePrefix(WEBSITE_PREFIX) else appLabel(p)
    }
    return EvidenceSource(place, shots.filter { it.step == lastStep }.map { it.mediaId }.distinct())
}

private const val WEBSITE_PREFIX = "网站 "

private fun evidencePlaceLabel(place: String, appLabel: (String) -> String): String = when {
    place.startsWith(WEBSITE_PREFIX) -> place.removePrefix(WEBSITE_PREFIX)
    place.startsWith("http://") || place.startsWith("https://") ->
        runCatching { java.net.URI(place).host }.getOrNull() ?: place
    Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$").matches(place) -> appLabel(place)
    else -> place
}

/** "Sources · <place> · N screenshots" — segments omitted when unknown (Mika sourceLabel). */
fun sourceLabel(source: EvidenceSource?): String = listOfNotNull(
    "Sources",
    source?.place,
    source?.screenshots?.size?.takeIf { it > 0 }?.let { n -> if (n == 1) "1 screenshot" else "$n screenshots" },
).joinToString(" · ")

/** P70: answer/evidence split for pre-sources-era text ("依据: …" tail). */
fun splitEvidence(answer: String): Pair<String, String?> {
    val m = EVIDENCE_SPLIT.find(answer) ?: return answer.trim() to null
    val evidence = answer.substring(m.range.last + 1).trim()
    val main = answer.substring(0, m.range.first + m.groupValues[1].length).trim()
    if (evidence.isEmpty() || main.isEmpty()) return answer.trim() to null
    return main to evidence
}

private val EVIDENCE_SPLIT = Regex("""(^|\n|[。.!！?？]\s*)[\s*#>\-]*\**(?:依据|证据|来源)\**\s*[:：]\**""")
