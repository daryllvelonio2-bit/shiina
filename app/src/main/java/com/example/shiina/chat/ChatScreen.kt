package com.example.shiina.chat

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.core.chat.AttachmentNames
import com.example.shiina.settings.Feature
import com.example.shiina.settings.FeaturePage
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsState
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
    conversationId: String = ChatModelChoice.SINGLE_CONVERSATION,
    /** Agent-1 wiring (Route.RunDetail): open run detail for a task id. */
    onOpenRunDetail: (String) -> Unit = {},
    /** Agent-1 wiring: open the How-it-went page for a task id. */
    onOpenHowItWent: (String) -> Unit = {},
    /** Agent-1 wiring: open voice chat history; default falls back via onMenuAction("Voice chat history"). */
    onOpenVoiceHistory: () -> Unit = {},
    /** Agent-1 wiring: open voice chat settings; default falls back via onMenuAction("Voice chat settings"). */
    onOpenVoiceSettings: () -> Unit = {},
    /** Agent-1 wiring: export this conversation; default does a minimal markdown share intent here. */
    onExportConversation: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var showPlus by rememberSaveable { mutableStateOf(false) }
    var showModel by rememberSaveable { mutableStateOf(false) }
    var showUsage by rememberSaveable { mutableStateOf(false) }
    var showSkills by rememberSaveable { mutableStateOf(false) }
    var showDeskTasks by rememberSaveable { mutableStateOf(false) }
    var zoomPng by remember { mutableStateOf<ByteArray?>(null) }
    var composerNote by rememberSaveable { mutableStateOf<String?>(null) }
    // P91/P92 replace guard: filling a saved task over a non-empty draft asks first.
    var pendingReplace by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCapture by remember { mutableStateOf<CaptureTarget?>(null) }
    val listState = rememberLazyListState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val canScrollForward by remember { derivedStateOf { listState.canScrollForward } }
    // P92 host fill: empty draft fills directly; a non-empty draft asks first
    // (Mika pendingExample parity) and cancel leaves the draft untouched.
    fun fillDraftGuarded(text: String) {
        if (state.draft.isEmpty()) state.fillDraft(text) else pendingReplace = text
    }
    val fullNote = "This message already carries ${AttachmentNames.MAX_ATTACHMENTS} files."

    // The model this conversation was left on, restored from the per-conversation choice.
    LaunchedEffect(conversationId) {
        if (state.chatModel == null) ChatModelChoice.load(context, conversationId)?.let { state.chatModel = it }
    }

    /**
     * Attaches the really-picked URIs, up to what still fits, and reports what
     * could not be attached instead of attaching something invented.
     */
    fun attachPicked(uris: List<Uri>) {
        val room = AttachmentNames.remaining(state.attachments.size)
        if (room == 0) {
            composerNote = fullNote
            return
        }
        val attempted = uris.take(room)
        var added = 0
        var failure: String? = null
        attempted.forEach { uri ->
            when (val read = AttachmentPicker.read(context, uri)) {
                is Picked.Ok -> { AttachmentPicker.attach(state, read.picked); added++ }
                is Picked.Failed -> failure = read.message
            }
        }
        val notes = listOfNotNull(
            failure,
            AttachmentNames.overflowNote(added = added, skipped = uris.size - attempted.size),
        )
        composerNote = when {
            notes.isNotEmpty() -> notes.joinToString(" ")
            added == 0 -> "Nothing was attached."
            else -> null
        }
    }

    // The pickers are launched from here, not from the ＋ sheet: the sheet closes
    // before the system picker opens, and this composable keeps its place (and its
    // pending result) across rotation.
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val target = pendingCapture
        pendingCapture = null
        when {
            target == null -> composerNote = "The photo was not attached: the capture was lost."
            !saved -> { target.discard(context); composerNote = "No photo taken." }
            else -> { target.keep(context); attachPicked(listOf(target.uri)) }
        }
    }
    val photosLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(AttachmentPicker.MAX_ATTACHMENTS),
    ) { uris ->
        if (uris.isEmpty()) composerNote = "No photos picked." else attachPicked(uris)
    }
    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri == null) composerNote = "No photo picked." else attachPicked(listOf(uri))
    }
    val filesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isEmpty()) composerNote = "No files picked." else attachPicked(uris)
    }

    fun takePhoto() {
        if (AttachmentNames.remaining(state.attachments.size) == 0) { composerNote = fullNote; return }
        if (!CameraCapture.available(context)) { composerNote = "No camera app on this phone."; return }
        val target = CameraCapture.target(context)
        if (target == null) { composerNote = "Shiina could not create a file for the photo."; return }
        pendingCapture = target
        runCatching { cameraLauncher.launch(target.uri) }.onFailure {
            pendingCapture = null
            target.discard(context)
            composerNote = "No camera app answered."
        }
    }

    fun pickPhotos() {
        val room = AttachmentNames.remaining(state.attachments.size)
        if (room == 0) { composerNote = fullNote; return }
        val request = PickVisualMediaRequest.Builder()
            .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly)
            .build()
        // One slot left: the single-image picker, so the system never offers more than fits.
        if (room == 1) photoLauncher.launch(request) else photosLauncher.launch(request)
    }

    fun pickFiles() {
        if (AttachmentNames.remaining(state.attachments.size) == 0) { composerNote = fullNote; return }
        filesLauncher.launch(arrayOf("*/*"))
    }

    /** Clipboard text goes into the message field: a clip has no name or size to attach. */
    fun pasteClipboard() {
        val text = ClipboardReader.text(context)
        if (text == null) { composerNote = "The clipboard has nothing to paste."; return }
        state.draft = if (state.draft.isBlank()) text else state.draft.trimEnd() + "\n" + text
    }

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
                        is ChatItem.Msg -> if (item.msg.role == Role.User) UserTurn(item.msg, state) else AssistantTurn(item.msg, onUndoMemory = state::undoMemory, state = state)
                        is ChatItem.Task -> Column {
                            DeskTaskCardView(
                                card = item.card.copy(elapsedSeconds = if (item.card.phase == TaskPhase.Running || item.card.phase == TaskPhase.NeedsYou) state.elapsed else item.card.elapsedSeconds),
                                onStop = { state.stop() },
                                onSeeProcess = { onOpenRunDetail(item.card.id) },
                                onNeed = { state.resolveNeed(it) },
                            )
                            DeskTaskExtras(item.card, onZoomScreenshot = {
                                scope.launch { state.liveScreenshotPng()?.let { zoomPng = it } }
                            })
                        }
                        is ChatItem.Work -> WorkBlock(item.progress, item.steps, item.elapsedSeconds, onSeeProcess = { onOpenRunDetail(item.taskId) })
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
            onVoiceHistory = { if (onOpenVoiceHistory !== {}) onOpenVoiceHistory() else onMenuAction("Voice chat history") },
            onVoiceSettings = { if (onOpenVoiceSettings !== {}) onOpenVoiceSettings() else onMenuAction("Voice chat settings") },
            onTasksInChat = { showDeskTasks = true },
            onExport = {
                if (onExportConversation !== {}) onExportConversation()
                else exportConversationMarkdown(context, state.exportMarkdown())
            },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // P55/P65 above-composer stacks + P71 DeskPill for the running task.
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 12.dp)) {
            state.runningTaskCard()?.let { card ->
                DeskPill(card, onStop = { state.stop() }, onSeeProcess = { onOpenRunDetail(card.id) },
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp))
            }
            QuoteChip(state)
            EditMessageBanner(state)
            FollowUpBar(state)
        }
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
            DockedComposer(
                state = state,
                note = composerNote,
                onDismissNote = { composerNote = null },
                onShowPlus = { showPlus = true },
                onShowModel = { showModel = true },
            )
        }

        if (showSkills) {
            // The real Skills page (the same composable Settings › Skills opens);
            // FeaturePage only needs a bound SettingsState for the pages that read it.
            val settingsState = remember(context) { SettingsState().apply { bind(context) } }
            BackHandler { showSkills = false }
            FeaturePage(Feature.SKILLS, settingsState, onBack = { showSkills = false })
        }
    }

    if (showPlus) {
        PlusSheet(
            state = state,
            onDismiss = { showPlus = false },
            onChangeModel = { showModel = true },
            onOpenSkills = { showSkills = true },
            onCamera = { takePhoto() },
            onPhotos = { pickPhotos() },
            onFiles = { pickFiles() },
            onClipboard = { pasteClipboard() },
            onFillDraft = { text -> fillDraftGuarded(text) },
        )
    }
    pendingReplace?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pendingReplace = null },
            containerColor = c.surface,
            title = { Text("Replace current draft?", style = ShiinaType.Title, color = c.ink) },
            text = { Text("This task will replace what you've already typed.", style = ShiinaType.Body, color = c.ink2) },
            confirmButton = {
                TextButton(onClick = { state.fillDraft(text); pendingReplace = null }) { Text("Replace draft", color = c.accent) }
            },
            dismissButton = { TextButton(onClick = { pendingReplace = null }) { Text("Cancel", color = c.ink) } },
        )
    }
    if (showModel) {
        // The options are the models the saved providers really hold.
        val providers = remember { ProviderStore.load(context) }
        MainModelSheet(
            state = state,
            defaultModel = ProviderStore.loadMainModel(context),
            options = providers.flatMap { p -> p.models.map { ModelOption(model = it, provider = p.name) } },
            onDismiss = { showModel = false },
            onPick = { model ->
                state.chatModel = model
                ChatModelChoice.save(context, conversationId, model)
            },
            onMoreModels = { onMenuAction("Models") },
        )
    }
    if (showUsage) {
        ConversationUsageSheet(state) { showUsage = false }
    }
    if (showDeskTasks) {
        DeskTasksSheet(
            tasks = state.tasksInChat(),
            onDismiss = { showDeskTasks = false },
            onOpenTask = { taskId -> showDeskTasks = false; onOpenRunDetail(taskId) },
        )
    }
    zoomPng?.let { png ->
        ScreenshotZoomDialog(png) { zoomPng = null }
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
    onVoiceHistory: () -> Unit = { onMenuAction("Voice chat history") },
    onVoiceSettings: () -> Unit = { onMenuAction("Voice chat settings") },
    onTasksInChat: () -> Unit = { onMenuAction("Tasks in this chat") },
    onExport: () -> Unit = { onMenuAction("Export conversation") },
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
            HeaderIcon(ShiinaIcons.Waveform, "Voice chat") { onVoiceHistory() }
            Box {
                HeaderIcon(ShiinaIcons.MoreDots, "More") { menuOpen = true }
                DropdownMenu(
                    expanded = menuOpen, onDismissRequest = { menuOpen = false },
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)),
                ) {
                    DropdownMenuItem(
                        text = { Text("New chat") },
                        leadingIcon = { Icon(ShiinaIcons.Pencil, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onNewChat() },
                    )
                    DropdownMenuItem(
                        text = { Text("Voice chat history") },
                        leadingIcon = { Icon(ShiinaIcons.Waveform, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onVoiceHistory() },
                    )
                    DropdownMenuItem(
                        text = { Text("Tasks in this chat") },
                        leadingIcon = { Icon(ShiinaIcons.List, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onTasksInChat() },
                    )
                    DropdownMenuItem(
                        text = { Text("Voice chat settings") },
                        leadingIcon = { Icon(ShiinaIcons.Gear, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onVoiceSettings() },
                    )
                    if (hasHistory) DropdownMenuItem(
                        text = { Text("Export conversation") },
                        leadingIcon = { Icon(ShiinaIcons.Share, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
                        onClick = { menuOpen = false; onExport() },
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
                ChatEmptyState(state)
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


/**
 * A10/P64 empty state: ALL examples from real sources — installed launchable
 * apps (PackageManager via ChatState.launchableApps) + recent conversation
 * titles (ConversationStore.list()). Rotating featured line per app on a
 * timer; tap fills the composer; dims while typing/focused.
 */
@Composable
fun ChatEmptyState(state: ChatState) {
    val c = LocalShiinaColors.current
    var tick by remember { mutableStateOf(0) }
    val apps = remember { state.launchableApps(24) }
    val titles = remember { state.recentConversationTitles(6) }
    LaunchedEffect(Unit) {
        while (true) { delay(4_000L); tick++ }
    }
    val examples = buildList<ExamplePrompt> {
        apps.forEach { (_, label) -> add(ExamplePrompt("Open $label", "Open $label")) }
        titles.forEach { t -> add(ExamplePrompt(t, t)) }
    }
    if (examples.isEmpty()) {
        Text("No examples yet — type below to start.", style = ShiinaType.Hint, color = c.ink3)
        return
    }
    val featured = examples[tick % examples.size]
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.alpha(if (state.focused || state.draft.isNotEmpty()) 0.45f else 1f),
    ) {
        Surface(
            color = c.fill, shape = RoundedCornerShape(20.dp),
            modifier = Modifier.widthIn(max = 340.dp).height(48.dp).clickable { state.fillDraft(featured.prompt) },
        ) {
            Row(modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(26.dp).background(c.surface, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                    Text(featured.title.take(1).uppercase(), fontSize = 15.sp, color = c.ink)
                }
                Spacer(Modifier.width(8.dp))
                Text(featured.title, style = ShiinaType.Hint.copy(fontWeight = FontWeight.Medium), color = c.ink, maxLines = 2, modifier = Modifier.weight(1f))
                Icon(ShiinaIcons.ChevronRight, contentDescription = null, tint = c.ink3, modifier = Modifier.size(12.dp))
            }
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp)
                .androidx_compose_foundation_horizontalScrollCompat(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            examples.forEach { ex ->
                Surface(
                    color = c.surface, shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(0.5.dp, c.edge),
                    modifier = Modifier.clickable { state.fillDraft(ex.prompt) },
                ) {
                    Text(ex.title, style = ShiinaType.Hint, color = c.ink2, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
        }
    }
}

@Composable
private fun Modifier.androidx_compose_foundation_horizontalScrollCompat(): Modifier =
    this.then(Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()))

/** P54 DeskTasksSheet: bottom sheet of this conversation's tasks; tap -> run detail. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeskTasksSheet(tasks: List<TaskCard>, onDismiss: () -> Unit, onOpenTask: (String) -> Unit) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Tasks in this chat", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(12.dp))
            if (tasks.isEmpty()) {
                Text("No tasks in this chat yet.", style = ShiinaType.Body, color = c.ink2)
            } else {
                tasks.forEach { card ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { onOpenTask(card.id) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(card.title, style = ShiinaType.Body, color = c.ink, maxLines = 1)
                            Text(card.phase.label, style = ShiinaType.Hint, color = c.ink3)
                        }
                        Icon(ShiinaIcons.ChevronRight, contentDescription = "Open task", tint = c.ink3, modifier = Modifier.size(16.dp))
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** Minimal real export: share the markdown via the system share sheet. */
fun exportConversationMarkdown(context: android.content.Context, markdown: String) {
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(android.content.Intent.EXTRA_SUBJECT, "Shiina conversation")
        putExtra(android.content.Intent.EXTRA_TEXT, markdown)
    }
    runCatching {
        context.startActivity(android.content.Intent.createChooser(send, "Export conversation"))
    }
}

@Composable
private fun ScreenshotZoomDialog(png: ByteArray, onDismiss: () -> Unit) {
    val bmp = remember(png) { android.graphics.BitmapFactory.decodeByteArray(png, 0, png.size) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(16.dp), color = LocalShiinaColors.current.surface) {
            Column(Modifier.padding(12.dp)) {
                if (bmp != null) {
                    androidx.compose.foundation.Image(
                        bitmap = bmp.asImageBitmap(), contentDescription = "Screenshot",
                        contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Text("Screenshot could not be decoded.", style = ShiinaType.Caption, color = LocalShiinaColors.current.bad)
                }
                Text("Close", style = ShiinaType.Caption, color = LocalShiinaColors.current.ink2,
                    modifier = Modifier.align(Alignment.End).padding(top = 8.dp).clickable { onDismiss() })
            }
        }
    }
}
