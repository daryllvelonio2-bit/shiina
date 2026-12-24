package com.example.shiina.chat

import com.example.shiina.i18n.I18nPrefs
import com.example.shiina.i18n.ClockFormat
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import com.example.shiina.core.ChatLogic
import com.example.shiina.core.agent.DeskTurn
import com.example.shiina.core.chat.AttachmentNames
import com.example.shiina.core.frontdesk.DeskAttribution
import com.example.shiina.core.frontdesk.DeskInitiator
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.userBubble

/**
 * Process-wide decoded-thumbnail cache (composer chips, sent-bubble image
 * tiles, screen thumbs): scrolling a tile off-screen and back used to
 * re-decode its file from scratch every time. Keyed by source + target
 * size; bounded to a slice of the heap. Decoded replacements for the same
 * path are overwritten by the newer decode, never served stale.
 */
internal object AttachmentThumbCache {
    private val maxBytes = (Runtime.getRuntime().maxMemory() / 8).toInt()
        .coerceIn(4 * 1024 * 1024, 16 * 1024 * 1024)
    private val cache = object : android.util.LruCache<String, androidx.compose.ui.graphics.ImageBitmap>(maxBytes) {
        override fun sizeOf(key: String, value: androidx.compose.ui.graphics.ImageBitmap): Int =
            maxOf(1, value.width * value.height * 4)
    }

    fun get(key: String): androidx.compose.ui.graphics.ImageBitmap? = cache.get(key)

    fun put(key: String, value: androidx.compose.ui.graphics.ImageBitmap) {
        cache.put(key, value)
    }
}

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
    val context = androidx.compose.ui.platform.LocalContext.current
    // IMP-040: consume the persisted ClockFormat choice (24h when picked,
    // system default otherwise).
    val use24 = remember(ms) {
        val fmt = I18nPrefs.loadClockFormat(context.filesDir)
        when (fmt) {
            ClockFormat.H24 -> true
            ClockFormat.H12 -> false
            ClockFormat.SYSTEM -> android.text.format.DateFormat.is24HourFormat(context)
        }
    }
    Text(
        ChatLogic.formatTimeMark(ms, System.currentTimeMillis(), use24Hour = use24),
        modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 10.dp),
        style = ShiinaType.Hint, color = c.ink3,
        textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1,
    )
}

@Composable
fun UserTurn(
    msg: ChatMsg,
    state: ChatState? = null,
    source: String? = null,
    // IMP-164: in-chat search query to highlight inside this bubble.
    highlightQuery: String? = null,
) {
    val c = LocalShiinaColors.current
    val bubble: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp),
            horizontalAlignment = Alignment.End,
        ) {
            if (msg.attachments.isNotEmpty()) FileCards(msg.attachments)
            Surface(color = c.userBubble, shape = RoundedCornerShape(16.dp), modifier = Modifier.widthIn(max = 320.dp)) {
                if (msg.text.isNotEmpty()) {
                    if (source == null) {
                        Text(
                            userHighlighted(msg.text, highlightQuery, c.accentSoft),
                            style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)),
                            color = c.ink, modifier = Modifier.padding(horizontal = 13.dp, vertical = 9.dp),
                        )
                    } else {
                        UserBubbleText(msg.text, source, highlightQuery = highlightQuery)
                    }
                }
            }
        }
    }
    if (state != null) MessageLongPress(msg, state) { bubble() } else bubble()
}

/**
 * The words of a user turn with the small grey attribution line naming who
 * handed them over (upstream `UserBubbleText`): the line sits at the end of the
 * text's last line, baseline-aligned, exactly like a messenger's timestamp; when
 * it does not fit there it gets its own line, right-aligned. Without a source the
 * bubble is a plain text block.
 */
@Composable
private fun UserBubbleText(words: String, source: String, highlightQuery: String? = null) {
    val c = LocalShiinaColors.current
    val style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp))
    val padding = Modifier.padding(horizontal = 13.dp, vertical = 9.dp)
    val shownWords = remember(words, highlightQuery) { userHighlighted(words, highlightQuery, c.accentSoft) }
    // IMP-085: measure both texts up front with a TextMeasurer. The old
    // version wrote the last line's right edge into a remembered IntArray(1)
    // from onTextLayout — after that pass had already laid out — so the
    // first frame placed the tag from a stale zero and then jumped.
    val measurer = rememberTextMeasurer()
    val tagLayout = remember(measurer, source) { measurer.measure(source, style = ShiinaType.Micro) }
    androidx.compose.ui.layout.Layout(
        content = {
            Text(shownWords, style = style, color = c.ink)
            Text(source, style = ShiinaType.Micro, color = c.ink3, maxLines = 1)
        },
        modifier = padding,
    ) { measurables, constraints ->
        val closed = constraints.copy(minWidth = 0, minHeight = 0)
        val text = measurables[0].measure(closed)
        val tag = measurables[1].measure(androidx.compose.ui.unit.Constraints())
        val gap = 8.dp.roundToPx()
        // Re-measure the words at the width this pass actually offers (the
        // Layout pass above gets the full bubble width): last-line right
        // edge comes from this same-frame result, never a stale callback.
        val offerWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else text.width
        val wordsLayout = measurer.measure(
            shownWords, style = style,
            constraints = androidx.compose.ui.unit.Constraints(maxWidth = offerWidth.coerceAtLeast(0)),
        )
        val lastRight = if (wordsLayout.lineCount == 0) 0 else
            kotlin.math.ceil(wordsLayout.getLineRight(wordsLayout.lineCount - 1)).toInt()
        val tagWidth = maxOf(tag.width, tagLayout.size.width)
        val tail = lastRight + gap + tagWidth
        val inline = !constraints.hasBoundedWidth || tail <= constraints.maxWidth
        val width = maxOf(text.width, if (inline) tail else tagWidth)
            .coerceAtMost(if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE)
        val textBase = text[androidx.compose.ui.layout.LastBaseline]
        val tagBase = tag[androidx.compose.ui.layout.FirstBaseline]
        val tagY = if (inline && textBase != androidx.compose.ui.layout.AlignmentLine.Unspecified &&
            tagBase != androidx.compose.ui.layout.AlignmentLine.Unspecified
        ) {
            textBase - tagBase
        } else if (inline) text.height - tag.height else text.height + 2.dp.roundToPx()
        val height = maxOf(text.height, tagY + tag.height)
        layout(width, height) {
            text.placeRelative(0, 0)
            tag.placeRelative(width - tag.width, tagY)
        }
    }
}

/**
 * Who handed over the turn that starts at [index]: the origin its task card
 * carries (see [TaskCard.origin]), read from the run record — else, for a page
 * painted from stored turns, the turn's own recorded source ([ChatMsg.source]).
 * Null for a turn started on this phone, so no line is drawn.
 */
fun taskSourceLabel(items: List<ChatItem>, index: Int): String? {
    for (i in index + 1 until items.size) {
        when (val item = items[i]) {
            is ChatItem.Task -> sourceLabel(item.card.origin)?.let { return it }
            // The next user turn begins a new exchange: nothing left to attribute.
            is ChatItem.Msg -> if (item.msg.role == com.example.shiina.chat.Role.User) break
            is ChatItem.Work -> Unit
            is ChatItem.PendingSave -> Unit
            is ChatItem.PendingBranch -> Unit
        }
    }
    return sourceLabel((items.getOrNull(index) as? ChatItem.Msg)?.msg?.source)
}

/** Upstream DirectTurn.sourceLabel: the three initiators that get a line; a phone turn says nothing. */
fun sourceLabel(origin: String?): String? = when (DeskAttribution.initiator(origin)) {
    DeskInitiator.Computer -> "From a computer"
    DeskInitiator.Channel -> "From a channel"
    DeskInitiator.Schedule -> "Scheduled task"
    null -> null
}

/**
 * P69 FileCards for file/attachment turns. An image attachment whose inbox
 * copy is on disk draws as the picture itself; every other attachment —
 * non-images, a copy that cannot be read, a still-pending pick — keeps the
 * file-name card, so nothing is ever drawn that is not really there.
 */
@Composable
fun FileCards(attachments: List<Attachment>) {
    val c = LocalShiinaColors.current
    if (attachments.isEmpty()) return
    Column(modifier = Modifier.padding(bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        attachments.forEach { att ->
            val file = att.path?.let { java.io.File(it) }?.takeIf { it.isFile }
            if (file != null && AttachmentNames.isImage(att.kind)) {
                AttachmentImageTile(file, att.name)
            } else {
                Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
                    Text(att.name, style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
                }
            }
        }
    }
}

/**
 * The picture of one image attachment, downsampled off the main thread like
 * [ScreenThumb]; the file-name card stands in until the decode lands or when
 * the file cannot be decoded, so the tile is never blank or invented.
 */
@Composable
private fun AttachmentImageTile(file: java.io.File, name: String) {
    val c = LocalShiinaColors.current
    val cacheKey = "file:${file.absolutePath}:720"
    val img by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = AttachmentThumbCache.get(cacheKey), file.absolutePath,
    ) {
        value = AttachmentThumbCache.get(cacheKey) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 720 && bounds.outHeight / (sample * 2) >= 720) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                android.graphics.BitmapFactory.decodeFile(file.path, opts)?.asImageBitmap()
            }.getOrNull()?.also { AttachmentThumbCache.put(cacheKey, it) }
        }
    }
    val bitmap = img
    if (bitmap != null) {
        androidx.compose.foundation.Image(
            bitmap = bitmap, contentDescription = name,
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            modifier = Modifier.width(220.dp).height(180.dp).clip(RoundedCornerShape(12.dp)),
        )
    } else {
        Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
            Text(name, style = ShiinaType.Hint, color = c.ink2, modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
        }
    }
}

/**
 * IMP-164: the user-bubble twin of MarkdownText.highlighted — accent-soft
 * spans on every case-insensitive hit; a blank query returns plain text.
 */
private fun userHighlighted(text: String, query: String?, fill: Color): AnnotatedString {
    val annotated = AnnotatedString(text)
    val ranges = ChatPins.matchRanges(text, query.orEmpty())
    if (ranges.isEmpty()) return annotated
    return buildAnnotatedString {
        append(text)
        for (range in ranges) {
            addStyle(SpanStyle(background = fill), range.first, range.last + 1)
        }
    }
}

@Composable
fun AssistantTurn(
    msg: ChatMsg,
    onUndoMemory: (NoteLine) -> Unit = {},
    state: ChatState? = null,
    onOpenRunDetail: (String) -> Unit = {},
    // IMP-164: in-chat search query to highlight inside this reply.
    highlightQuery: String? = null,
) {
    val c = LocalShiinaColors.current
    // IMP-051: a failed turn reads as an error — red wash + border — with a
    // Retry chip that re-asks via the existing regenerate path. Restored
    // bubbles carry no flag, so resolve from the stored turn: a desk failure
    // note, a failed outcome type/status, or the no-provider notice text.
    val stored = if (state != null && !msg.isError) runCatching { state.storedTurnForBubble(msg) }.getOrNull() else null
    val isError = msg.isError || stored?.let {
        it.outcomeSystemType == "failed" || it.status == "failed" || DeskTurn.failure(it) != null ||
            it.outcome.startsWith("Add a model provider first, then Shiina can reply.")
    } == true
    val canRetry = isError && state != null && !state.working
    val body: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            if (msg.toolChip != null) {
                Surface(color = c.fill, shape = RoundedCornerShape(12.dp)) {
                    Text(msg.toolChip, style = ShiinaType.Micro, color = c.ink3, modifier = Modifier.padding(horizontal = 8.dp, vertical = 1.dp))
                }
                Spacer(Modifier.height(8.dp))
            }
            Surface(
                color = if (isError) c.badSoft else c.answer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.widthIn(max = 360.dp)
                    .then(if (isError) Modifier.border(1.dp, c.bad, RoundedCornerShape(16.dp)) else Modifier),
            ) {
                Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                    // P72: assistant bubbles render Markdown; P70 splits a
                    // pre-sources-era "evidence:" tail into the evidence capsule.
                    val (main, _) = splitEvidence(msg.text)
                    MarkdownText(main, color = if (isError) c.bad else null, highlightQuery = highlightQuery)
                }
            }
            if (canRetry && state != null) {
                Text(
                    "Retry", style = ShiinaType.Caption, color = c.accent, maxLines = 1,
                    modifier = Modifier.clip(CircleShape)
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { state.regenerateMessage(msg) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                )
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
            // IMP-085: the open conversation's workspace owns the media.
            GeneratedMediaCards(msg, workspaceId = state?.conversationId)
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

/**
 * IMP-165: the `< n/m >` alternative-branches switcher under a bubble whose
 * stored turn belongs to a group with siblings (regenerations / edited
 * re-sends). Either the origin or a shown sibling resolves to the same
 * group; shown only when the group really has more than one version; the
 * chevrons wrap.
 */
@Composable
fun AltSwitcherRow(state: ChatState, turnIndex: Int?) {
    if (turnIndex == null || turnIndex < 0) return
    val group = state.altGroupOf(turnIndex) ?: return
    val (origin, total, position) = group
    val c = LocalShiinaColors.current
    Row(
        Modifier.fillMaxWidth().padding(bottom = 8.dp)
            .testTag("chat/alt-switcher/$origin"),
        horizontalArrangement = Arrangement.End,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "‹", style = ShiinaType.Body, color = c.ink3,
            modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                state.switchAlternative(origin, AltBranches.nextPosition(position, total, forward = false))
            }.semantics { stateDescription = "Previous alternative" }.padding(horizontal = 10.dp, vertical = 6.dp),
        )
        Text(
            AltBranches.label(position, total), style = ShiinaType.Caption, color = c.ink2,
            modifier = Modifier.semantics { stateDescription = "Alternative ${position + 1} of $total" },
        )
        Text(
            "›", style = ShiinaType.Body, color = c.ink3,
            modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                state.switchAlternative(origin, AltBranches.nextPosition(position, total, forward = true))
            }.semantics { stateDescription = "Next alternative" }.padding(horizontal = 10.dp, vertical = 6.dp),
        )
    }
}

/** P69: GeneratedAudio/Video cards from real turn fields; omitted when empty. Tap opens the file. */
@Composable
fun GeneratedMediaCards(msg: ChatMsg, workspaceId: String? = null) {
    val c = LocalShiinaColors.current
    val context = androidx.compose.ui.platform.LocalContext.current
    if (msg.audios.isEmpty() && msg.videos.isEmpty()) return
    Column(Modifier.padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        msg.audios.forEach { audio ->
            Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Row(
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable { openMediaFile(context, audio.path, "audio/*", workspaceId) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(ShiinaIcons.Play, contentDescription = "Play audio", tint = c.ink2, modifier = Modifier.size(18.dp))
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
                    Modifier.clip(RoundedCornerShape(12.dp)).clickable { openMediaFile(context, video.path, "video/*", workspaceId) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(ShiinaIcons.Play, contentDescription = "Play video", tint = c.ink2, modifier = Modifier.size(18.dp))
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
private fun openMediaFile(context: android.content.Context, workspacePath: String, mime: String, conversationId: String? = null) {
    val rel = workspacePath.removePrefix("/workspace/").trimStart('/')
    if (rel.startsWith("/") || rel.contains("..")) return
    // IMP-085: generated media lives in the owning conversation's workspace
    // (filesDir/workspaces/c-<id>/...), so resolve against that conversation
    // — falling back to the default "shiina-chat" workspace only when the
    // caller has no conversation (e.g. a restored task card). The earlier
    // workspacesRoot + "shiina-chat" form pointed at c-shiina-chat for every
    // chat, so media generated in a 2nd conversation never opened.
    val workspace = conversationId?.takeIf { it.isNotBlank() } ?: "shiina-chat"
    val dir = com.example.shiina.files.SandboxWorkspaceDirs.dirFor(context.applicationContext, workspace)
    val file = java.io.File(dir, rel).takeIf { it.exists() && it.isFile } ?: return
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

/**
 * Live header for a running task before its card exists: status dot, current
 * label and elapsed time only. Once the task card ([DeskTaskCardView]) is in
 * the list it supersedes this row — showing both duplicated the same run.
 * IMP-011: [elapsedSeconds] is a lambda so the caller reads `state.elapsed`
 * inside the clock Text only — re-composing this row (or the whole card)
 * every second just to advance the clock is avoided. */
@Composable
fun WorkBlock(progress: String, elapsedSeconds: () -> Int, paused: Boolean = false) {
    val c = LocalShiinaColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (paused) Box(Modifier.size(9.dp).clip(CircleShape).background(c.warnSolid))
        else PulsingDot(c.accent)
        Spacer(Modifier.size(8.dp))
        Text(if (paused) "Paused" else progress, style = ShiinaType.Body.copy(fontSize = androidx.compose.ui.unit.TextUnit(15f, androidx.compose.ui.unit.TextUnitType.Sp)), color = c.ink, modifier = Modifier.weight(1f), maxLines = 1)
        Text(ChatLogic.formatClock(elapsedSeconds()), style = ShiinaType.Hint, color = c.ink3)
    }
}

/**
 * P3 gate: a talker-requested memory save waiting for the user's choice.
 * Three choices — this session, globally, deny. Once [ChatItem.PendingSave.decided]
 * is set the card shows the outcome and the buttons are gone.
 */
@Composable
fun PendingSaveCard(item: ChatItem.PendingSave, onChoose: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .testTag("chat/pending-save/${item.id}")
            // Non-merged, no Role.Button: this card is not itself tappable —
            // its ChoiceButtons are. Merging made TalkBack/tools see ONE
            // disabled "Button" swallowing all three choices and the detail.
            .semantics {
                stateDescription = if (item.decided == null) "Shiina wants to remember — awaiting your choice" else item.decided!!
            }
            .clip(RoundedCornerShape(16.dp)).background(c.fill)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text("Shiina wants to remember", style = ShiinaType.Label, color = c.ink3)
        Spacer(Modifier.size(4.dp))
        Text(item.detail, style = ShiinaType.Body, color = c.ink)
        if (item.decided == null) {
            Spacer(Modifier.size(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceButton("This session", Modifier.weight(1f), primary = true) { onChoose("Save to this session") }
                ChoiceButton("Globally", Modifier.weight(1f)) { onChoose("Save globally") }
                ChoiceButton("Deny", Modifier.weight(1f)) { onChoose("Deny") }
            }
        } else {
            Spacer(Modifier.size(6.dp))
            Text(item.decided, style = ShiinaType.Hint, color = c.ink3)
        }
    }
}

/** Cross-workspace branch ahead: owner reviews, merges, or discards by session. */
@Composable
fun PendingBranchCard(item: ChatItem.PendingBranch, onChoose: (String) -> Unit) {
    val c = LocalShiinaColors.current
    val counts = listOf(
        if (item.added > 0) "${item.added} added" else null,
        if (item.modified > 0) "${item.modified} changed" else null,
        if (item.deleted > 0) "${item.deleted} deleted" else null,
        if (item.conflicts > 0) "${item.conflicts} conflict(s)" else null,
    ).filterNotNull().joinToString(" · ")
    Column(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .testTag("chat/pending-branch/${item.id}")
            // Non-merged, no Role.Button — see PendingSaveCard: the three
            // ChoiceButtons below own the Button role, not this container.
            .semantics {
                stateDescription = if (item.decided == null) "Branch awaiting review" else item.decided!!
            }
            .clip(RoundedCornerShape(16.dp)).background(c.fill)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text("Branch from ${item.visitorTitle}", style = ShiinaType.Label, color = c.ink3)
        Spacer(Modifier.size(4.dp))
        Text(if (counts.isBlank()) "A branch is waiting for review." else counts, style = ShiinaType.Body, color = c.ink)
        if (item.decided == null) {
            Spacer(Modifier.size(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ChoiceButton("Review", Modifier.weight(1f)) { onChoose("Review") }
                ChoiceButton("Merge", Modifier.weight(1f), primary = true) { onChoose("Merge") }
                ChoiceButton("Discard", Modifier.weight(1f)) { onChoose("Discard") }
            }
        } else {
            Spacer(Modifier.size(6.dp))
            Text(item.decided, style = ShiinaType.Hint, color = c.ink3)
        }
    }
}

@Composable
private fun ChoiceButton(label: String, modifier: Modifier = Modifier, primary: Boolean = false, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier.height(42.dp)
            .testTag("chat/choice/${label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "item" }}")
            // Non-merged: keep the label as searchable text; role is also on
            // the clickable below so the merged TalkBack node keeps it.
            .semantics { role = androidx.compose.ui.semantics.Role.Button }
            .clip(RoundedCornerShape(12.dp))
            .background(if (primary) c.accent else c.surface)
            .border(0.5.dp, c.fill, RoundedCornerShape(12.dp))
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = ShiinaType.BodyStrong, color = if (primary) c.onAccent else c.ink, maxLines = 1)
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
    val screenFile = java.io.File(java.io.File(workspaceDir, "screens"), "$id.jpg")
    val cacheKey = "screen:${screenFile.absolutePath}:720"
    val img by androidx.compose.runtime.produceState<androidx.compose.ui.graphics.ImageBitmap?>(
        initialValue = AttachmentThumbCache.get(cacheKey), cacheKey,
    ) {
        value = AttachmentThumbCache.get(cacheKey) ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            if (!screenFile.isFile) null else runCatching {
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(screenFile.path, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 720) sample *= 2
                val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                android.graphics.BitmapFactory.decodeFile(screenFile.path, opts)?.asImageBitmap()
            }.getOrNull()?.also { AttachmentThumbCache.put(cacheKey, it) }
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

private const val WEBSITE_PREFIX = "Website "

private fun evidencePlaceLabel(place: String, appLabel: (String) -> String): String = when {
    place.startsWith(WEBSITE_PREFIX) -> place.removePrefix(WEBSITE_PREFIX)
    place.startsWith("http://") || place.startsWith("https://") ->
        runCatching { java.net.URI(place).host }.getOrNull() ?: place
    Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$").matches(place) -> appLabel(place)
    else -> place
}

/** "Sources · <place> · N screenshots" — segments omitted when unknown (Shiina sourceLabel). */
fun sourceLabel(source: EvidenceSource?): String = listOfNotNull(
    "Sources",
    source?.place,
    source?.screenshots?.size?.takeIf { it > 0 }?.let { n -> if (n == 1) "1 screenshot" else "$n screenshots" },
).joinToString(" · ")

/** P70: answer/evidence split for pre-sources-era text ("evidence: ..." tail). */
fun splitEvidence(answer: String): Pair<String, String?> {
    val m = EVIDENCE_SPLIT.find(answer) ?: return answer.trim() to null
    val evidence = answer.substring(m.range.last + 1).trim()
    val main = answer.substring(0, m.range.first + m.groupValues[1].length).trim()
    if (evidence.isEmpty() || main.isEmpty()) return answer.trim() to null
    return main to evidence
}

private val EVIDENCE_SPLIT = Regex("""(^|\n|[.!?]\s*)[\s*#>\-]*\**(?:evidence|source)\**\s*[:]\**""")
