package com.example.shiina.chat

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Mail
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.ui.components.ShiinaLogo
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.cos
import kotlin.math.sin

data class ExamplePrompt(val title: String, val prompt: String)

val EXAMPLES = listOf(
    ExamplePrompt("Star a GitHub project", "Star the Nova project on GitHub"),
    ExamplePrompt("Follow a creator", "Follow my favorite creator"),
    ExamplePrompt("Summarize a group chat", "Summarize the group chat from today"),
    ExamplePrompt("Share Shiina with a friend", "Share Shiina with a friend"),
)

@Composable
fun ChatScreen(
    state: ChatState,
    hasRunningOtherChats: Boolean,
    onOpenDrawer: () -> Unit,
    onNewChat: () -> Unit,
    onMenuAction: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    var showPlus by remember { mutableStateOf(false) }
    var showModel by remember { mutableStateOf(false) }
    var showUsage by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val canScrollForward by remember { derivedStateOf { listState.canScrollForward } }

    LaunchedEffect(state.items.size, state.thinking) {
        if (state.items.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(state.items.lastIndex + if (state.thinking) 1 else 0) }
        }
    }

    Box(Modifier.fillMaxSize().background(c.bg)) {
        if (state.items.isEmpty() && !state.thinking) {
            EmptyChat(state)
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().alpha(if (state.holding) 0.45f else 1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 76.dp, bottom = 150.dp),
            ) {
                itemsIndexed(state.items, key = { _, it -> when (it) { is ChatItem.Msg -> it.msg.id; is ChatItem.Task -> it.card.id; is ChatItem.Work -> it.progress + it.steps.size } }) { index, item ->
                    // Centered time mark before the first exchange, and again after a gap of 5+ minutes.
                    if (item is ChatItem.Msg && item.msg.role == Role.User && item.msg.timeMs != null) {
                        val prevTime = state.items.take(index)
                            .filterIsInstance<ChatItem.Msg>().lastOrNull()?.msg?.timeMs
                        val thisTime = item.msg.timeMs!!
                        if (prevTime == null || thisTime - prevTime > 5 * 60_000L) {
                            TimeMarkLine(thisTime)
                        }
                    }
                    when (item) {
                        is ChatItem.Msg -> if (item.msg.role == Role.User) UserTurn(item.msg) else AssistantTurn(item.msg)
                        is ChatItem.Task -> TaskCardView(
                            card = item.card.copy(elapsedSeconds = if (item.card.phase == TaskPhase.Running || item.card.phase == TaskPhase.NeedsYou) state.elapsed else item.card.elapsedSeconds),
                            onToggle = { state.toggleTask(item.card.id) },
                            onStop = { state.stop() },
                            onNeed = { state.resolveNeed(it) },
                        )
                        is ChatItem.Work -> WorkBlock(item.progress, item.steps, item.elapsedSeconds)
                    }
                }
                if (state.thinking) {
                    item(key = "thinking") {
                        Column(Modifier.padding(bottom = 8.dp)) { ThinkingBubble() }
                    }
                }
            }
        }

        if (canScrollForward && state.items.isNotEmpty()) {
            Surface(
                color = c.glass, shape = CircleShape, shadowElevation = 8.dp,
                border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 128.dp).size(40.dp)
                    .clickable { scope.launch { runCatching { listState.animateScrollToItem(state.items.lastIndex) } } },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.ArrowDownward, contentDescription = "Scroll to bottom", tint = c.ink, modifier = Modifier.size(20.dp))
                }
            }
        }

        // header fade + floating header
        Box(
            Modifier.fillMaxWidth().height(110.dp)
                .background(Brush.verticalGradient(listOf(c.bg, c.bg.copy(alpha = 0f)))),
        )
        ChatHeader(
            hasRunningOtherChats = hasRunningOtherChats,
            onOpenDrawer = onOpenDrawer,
            onNewChat = onNewChat,
            onTitleClick = { showUsage = true },
            onMenuAction = onMenuAction,
            hasHistory = state.hasHistory,
            modifier = Modifier.align(Alignment.TopCenter),
        )

        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            DockedComposer(state, onShowPlus = { showPlus = true }, onShowModel = { showModel = true })
        }
    }

    if (showPlus) {
        PlusSheet(state, onDismiss = { showPlus = false }, onChangeModel = { showModel = true }, onInfo = { onMenuAction(it) })
    }
    if (showModel) {
        MainModelSheet(
            state = state, defaultModel = null, onDismiss = { showModel = false },
            onMoreModels = { onMenuAction("Models") },
            options = listOf("gpt-5-mini" to "OpenAI", "claude-sonnet-4-5" to "Anthropic", "gemini-2.5-flash" to "Google"),
        )
    }
    if (showUsage) {
        UsageSheet(state) { showUsage = false }
    }
}

@Composable
private fun ChatHeader(
    hasRunningOtherChats: Boolean,
    onOpenDrawer: () -> Unit,
    onNewChat: () -> Unit,
    onTitleClick: () -> Unit,
    onMenuAction: (String) -> Unit,
    hasHistory: Boolean,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        modifier = modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassBlock {
            Box {
                HeaderIcon(ShiinaIcons.MenuLines, "Menu", onOpenDrawer)
                if (hasRunningOtherChats) {
                    Box(Modifier.size(7.dp).align(Alignment.TopEnd).padding(top = 2.dp).background(c.accent, CircleShape))
                }
            }
            HeaderIcon(ShiinaIcons.Pencil, "New chat", onNewChat)
        }
        Spacer(Modifier.weight(1f))
        Surface(
            color = c.glass, shape = RoundedCornerShape(14.dp), shadowElevation = 6.dp,
            border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
            modifier = Modifier.clickable { onTitleClick() },
        ) {
            Box(Modifier.height(44.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text("Shiina", style = ShiinaType.Wordmark, color = c.ink)
            }
        }
        Spacer(Modifier.weight(1f))
        GlassBlock {
            HeaderIcon(ShiinaIcons.Waveform, "Voice chat") { onMenuAction("Voice chat history") }
            Box {
                HeaderIcon(ShiinaIcons.MoreDots, "More") { menuOpen = true }
                DropdownMenu(
                    expanded = menuOpen, onDismissRequest = { menuOpen = false },
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)),
                ) {
                    DropdownMenuItem(
                        text = { Text("Voice chat history") },
                        leadingIcon = { Icon(ShiinaIcons.Waveform, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onMenuAction("Voice chat history") },
                    )
                    DropdownMenuItem(
                        text = { Text("Tasks in this chat") },
                        leadingIcon = { Icon(ShiinaIcons.List, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onMenuAction("Tasks in this chat") },
                    )
                    DropdownMenuItem(
                        text = { Text("Voice chat settings") },
                        leadingIcon = { Icon(ShiinaIcons.Gear, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onMenuAction("Voice chat settings") },
                    )
                    if (hasHistory) DropdownMenuItem(
                        text = { Text("Export conversation") },
                        leadingIcon = { Icon(ShiinaIcons.Share, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onMenuAction("Export conversation") },
                    )
                }
            }
        }
    }
}

@Composable
private fun GlassBlock(content: @Composable () -> Unit) {
    val c = LocalShiinaColors.current
    Surface(
        color = c.glass, shape = RoundedCornerShape(14.dp), shadowElevation = 6.dp,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, c.glassEdge),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) { content() }
    }
}

@Composable
private fun HeaderIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(modifier = Modifier.size(44.dp).clickable { onClick() }, contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = c.ink, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun EmptyChat(state: ChatState) {
    val c = LocalShiinaColors.current
    val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            OrbitMark(dimmed = state.focused)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                ChatLogic.greetingForHour(hour),
                style = ShiinaType.LargeTitle.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp),
                color = c.ink,
            )
            Spacer(Modifier.height(6.dp))
            Text(ChatLogic.VALUE_LINE, style = ShiinaType.Body, color = c.ink3)
            if (state.draft.isEmpty()) {
                Spacer(Modifier.height(16.dp))
                val ex = EXAMPLES.first()
                Surface(
                    color = c.fill, shape = RoundedCornerShape(20.dp),
                    modifier = Modifier.widthIn(max = 340.dp).height(48.dp).clickable { state.fillDraft(ex.prompt) },
                ) {
                    Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(26.dp).background(c.surface, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                            Text("🐙", fontSize = 15.sp)
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(ex.title, style = ShiinaType.Hint.copy(fontWeight = FontWeight.Medium), color = c.ink, maxLines = 2, modifier = Modifier.weight(1f))
                        Icon(ShiinaIcons.ChevronRight, contentDescription = null, tint = c.ink3, modifier = Modifier.size(12.dp))
                    }
                }
            }
        }
        Spacer(Modifier.height(90.dp))
        Spacer(Modifier.weight(0.2f))
    }
}

private enum class OrbitKind { Facebook, Telegram, WhatsApp, X, TikTok, Chrome, Github, Mail, Settings, Youtube, Camera, Calendar }

/**
 * Static elliptical orbit mark for the empty chat: two thin rings, app-mark
 * tiles on the rings, and the black Shiina logo in the center. Deterministic
 * (no rotation), dims while the composer is focused.
 */
@Composable
private fun OrbitMark(dimmed: Boolean) {
    val c = LocalShiinaColors.current
    Box(
        modifier = Modifier.size(width = 320.dp, height = 240.dp).alpha(if (dimmed) 0.32f else 1f),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width / 2
            val cy = size.height / 2
            val ring = c.ink3.copy(alpha = 0.22f)
            listOf(0.48f to 0.27f, 0.35f to 0.19f).forEach { (fw, fh) ->
                val w = size.width * fw
                val h = size.height * fh
                drawOval(
                    ring, topLeft = Offset(cx - w, cy - h),
                    size = androidx.compose.ui.geometry.Size(w * 2, h * 2),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()),
                )
            }
        }
        val outer = listOf(
            -170f to OrbitKind.Facebook, -128f to OrbitKind.Telegram, -88f to OrbitKind.WhatsApp,
            -48f to OrbitKind.X, -8f to OrbitKind.TikTok, 32f to OrbitKind.Chrome,
            72f to OrbitKind.Github, 112f to OrbitKind.Mail, 152f to OrbitKind.Settings,
        )
        outer.forEach { (deg, kind) ->
            val rad = Math.toRadians(deg.toDouble())
            val x = (132 * cos(rad)).toFloat()
            val y = (54 * sin(rad)).toFloat()
            OrbitTile(kind, 34.dp, Modifier.align(Alignment.Center).offset(x.dp, y.dp))
        }
        val inner = listOf(
            165f to OrbitKind.Youtube, 105f to OrbitKind.Camera, 30f to OrbitKind.Calendar,
            -60f to OrbitKind.Github, -150f to OrbitKind.Chrome,
        )
        inner.forEach { (deg, kind) ->
            val rad = Math.toRadians(deg.toDouble())
            val x = (94 * cos(rad)).toFloat()
            val y = (37 * sin(rad)).toFloat()
            OrbitTile(kind, 28.dp, Modifier.align(Alignment.Center).offset(x.dp, y.dp))
        }
        ShiinaLogo(size = 76.dp, radius = 24.dp)
    }
}

@Composable
private fun OrbitTile(kind: OrbitKind, size: Dp, modifier: Modifier = Modifier) {
    val c = LocalShiinaColors.current
    val bg = when (kind) {
        OrbitKind.Facebook -> Color(0xFF1877F2)
        OrbitKind.Telegram -> Color(0xFF229ED9)
        OrbitKind.WhatsApp -> Color(0xFF25D366)
        OrbitKind.Youtube -> Color(0xFFFF0000)
        OrbitKind.Mail -> Color(0xFFD93025)
        OrbitKind.Settings, OrbitKind.Camera -> c.fill
        else -> c.surface
    }
    val shape = RoundedCornerShape(size * 0.28f)
    Box(
        modifier = modifier.size(size).shadow(3.dp, shape).clip(shape).background(bg),
        contentAlignment = Alignment.Center,
    ) {
        when (kind) {
            OrbitKind.Facebook -> Text("f", color = Color.White, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.55f).sp)
            OrbitKind.Telegram -> Icon(Icons.Filled.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.5f))
            OrbitKind.WhatsApp -> Icon(Icons.Filled.Chat, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.52f))
            OrbitKind.X -> Text("X", color = c.ink, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.5f).sp)
            OrbitKind.TikTok -> Icon(Icons.Filled.MusicNote, contentDescription = null, tint = c.ink, modifier = Modifier.size(size * 0.52f))
            OrbitKind.Chrome -> Icon(Icons.Filled.Language, contentDescription = null, tint = Color(0xFF4285F4), modifier = Modifier.size(size * 0.55f))
            OrbitKind.Github -> Icon(Icons.Filled.Code, contentDescription = null, tint = c.ink, modifier = Modifier.size(size * 0.55f))
            OrbitKind.Mail -> Icon(Icons.Filled.Mail, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.52f))
            OrbitKind.Settings -> Icon(ShiinaIcons.Gear, contentDescription = null, tint = c.ink2, modifier = Modifier.size(size * 0.55f))
            OrbitKind.Youtube -> Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.6f))
            OrbitKind.Camera -> Icon(Icons.Filled.CameraAlt, contentDescription = null, tint = c.ink2, modifier = Modifier.size(size * 0.52f))
            OrbitKind.Calendar -> Icon(Icons.Filled.CalendarMonth, contentDescription = null, tint = Color(0xFFE0306A), modifier = Modifier.size(size * 0.52f))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UsageSheet(state: ChatState, onDismiss: () -> Unit) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Conversation usage and context", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(16.dp))
            UsageRow("Messages in this chat", state.items.size.toString())
            UsageRow("Main model", state.chatModel ?: "Default")
            UsageRow("Context used", "—")
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun UsageRow(label: String, value: String) {
    val c = LocalShiinaColors.current
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = ShiinaType.Body, color = c.ink2)
        Text(value, style = ShiinaType.Body, color = c.ink)
    }
}
