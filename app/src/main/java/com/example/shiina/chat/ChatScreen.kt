package com.example.shiina.chat

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.itemsIndexed
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.example.shiina.settings.ProviderModelFactory
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.example.shiina.core.ChatLogic
import com.example.shiina.core.chat.AttachmentNames
import com.example.shiina.files.TreeBrowser
import com.example.shiina.files.rememberOpenDocumentTreeLauncher
import com.example.shiina.settings.Feature
import com.example.shiina.settings.FeaturePage
import com.example.shiina.settings.ProviderStore
import com.example.shiina.settings.SettingsState
import com.example.shiina.exporting.ExportConversationSheet
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.random.Random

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
    /** Agent-1 wiring: open voice chat history; null falls back via onMenuAction("Voice chat history"). */
    onOpenVoiceHistory: (() -> Unit)? = null,
    /** Agent-1 wiring: open voice chat settings; null falls back via onMenuAction("Voice chat settings"). */
    onOpenVoiceSettings: (() -> Unit)? = null,
    /** Agent-1 wiring: export this conversation; null opens the in-screen export sheet here (IMP-128, no unredacted fallback). */
    onExportConversation: (() -> Unit)? = null,
    /** Terminal for this conversation (header ⋯ menu); null falls back via onMenuAction("Terminal"). */
    onOpenTerminal: (() -> Unit)? = null,
    /** Kept-page row tap: open the Browser at the kept tab; wired by the host (no-op default). */
    onOpenKeptPage: () -> Unit = {},
    /**
     * IMP-161: live glass backdrop state from the host root. Non-null only
     * while the resolved studio glass blur is live; the floating header
     * blurs the captured background through it (Haze RenderEffect on
     * API 31+), and falls back to the plain translucent glass surface
     * when null or on unsupported platforms.
     */
    glassBackdrop: dev.chrisbanes.haze.HazeState? = null,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    var showPlus by rememberSaveable { mutableStateOf(false) }
    var showNextTurn by rememberSaveable { mutableStateOf(false) }
    var showUsage by rememberSaveable { mutableStateOf(false) }
    var showExportSheet by rememberSaveable { mutableStateOf(false) }
    var showSkills by rememberSaveable { mutableStateOf(false) }
    var showDeskTasks by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    var takeoverVisible by rememberSaveable { mutableStateOf(false) }
    var composerNote by rememberSaveable { mutableStateOf<String?>(null) }
    // IMP-085: an off-page host note (incoming-share overflow/refusal) parked
    // on chat state; consume it here so the composer shows it once.
    LaunchedEffect(state.pendingComposerNote) {
        state.consumeComposerNote()?.let { composerNote = it }
    }
    // IMP-192: bumped whenever clipboard history changes so the + sheet,
    // already composed with a stale remember{} snapshot, re-reads the store.
    var clipboardHistoryVersion by rememberSaveable { mutableStateOf(0) }
    // P91/P92 replace guard: filling a saved task over a non-empty draft asks first.
    // IMP-081: saveable so an Activity recreation ("Don't keep activities")
    // cannot lose the camera capture target mid-flight.
    var pendingCaptureUri by rememberSaveable { mutableStateOf<String?>(null) }
    val pendingCapture: CaptureTarget? = pendingCaptureUri?.let { saved ->
        runCatching { android.net.Uri.parse(saved) }.getOrNull()?.let { uri ->
            // CameraCapture writes cacheDir/capture/<name>, so its FileProvider
            // URI path is exactly ["capture", name]: restore that cache file.
            // (paths.drop(1) rebuilt cacheDir/<name> — wrong directory, so a
            // restored FileProvider capture degraded to a MediaStore row.)
            val file = runCatching {
                val paths = uri.pathSegments
                if (paths.size == 2 && paths[0] == "capture") {
                    java.io.File(java.io.File(context.cacheDir, "capture"), paths[1])
                } else null
            }.getOrNull()
            if (file != null && file.exists()) CaptureTarget.CachedFile(file, uri)
            else CaptureTarget.PendingImage(uri)
        }
    }
    val listState = rememberLazyStaggeredGridState()
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val canScrollForward by remember { snapshotFlow { listState.canScrollForward } }.collectAsState(initial = false)
    // IMP-079: distance from the final item's end that still counts as "at
    // the end" for streaming auto-follow (see isNearEnd below).
    val scrollNearEndPx = with(LocalDensity.current) { 48.dp.toPx() }
    // P92 host fill: empty draft fills directly; a non-empty draft asks first
    // (Shiina pendingExample parity) and cancel leaves the draft untouched.
    fun fillDraftGuarded(text: String) {
        state.requestFillDraft(text)
    }
    val fullNote = "This message already carries ${AttachmentNames.MAX_ATTACHMENTS} files."

    // The model this conversation was left on, restored from the per-conversation choice.
    LaunchedEffect(conversationId) {
        if (state.chatModel == null) ChatModelChoice.load(context, conversationId)?.let { state.chatModel = it }
        if (state.contextWindowOverride == null) {
            ChatContextChoice.load(context, conversationId)?.let { state.contextWindowOverride = it }
        }
    }

    // IMP-191: silence notifications for the conversation on screen.
    // AppForeground is the single process truth read by
    // TaskNotifications and ProactiveNotifier; the TaskNotifications
    // companion re-export is kept for older callers.
    androidx.compose.runtime.DisposableEffect(conversationId) {
        com.example.shiina.notifications.AppForeground.conversationId = conversationId
        onDispose {
            if (com.example.shiina.notifications.AppForeground.conversationId == conversationId) {
                com.example.shiina.notifications.AppForeground.conversationId = null
            }
        }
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
                is Picked.Ok -> {
                    // P68: at most 200 MiB each — refuse by name, never truncate.
                    val size = read.picked.sizeBytes
                    if (size != null && size > 200L * 1024 * 1024) {
                        failure = "${read.picked.name} is ${size shr 20} MiB; at most 200 MiB can be attached."
                    } else {
                        AttachmentPicker.attach(state, read.picked); added++
                    }
                }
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

    // The pickers are launched from here, not from the  +  sheet: the sheet closes
    // before the system picker opens, and this composable keeps its place (and its
    // pending result) across rotation.
    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val target = pendingCapture
        pendingCaptureUri = null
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
    // P119: grant a whole folder tree (not a single file). The launcher
    // persists the SAF grant; the agent then reaches files inside it through
    // list_folder_files / list_device_files / copy_device_file. Declared here
    // for the same reason as the pickers above: this composable stays put
    // while the system picker is up.
    val grantFolderLauncher = rememberOpenDocumentTreeLauncher { uri ->
        composerNote = "Folder granted: ${TreeBrowser.rootName(context, uri)}. " +
            "Shiina can read files inside it — ask for one by name."
    }

    fun takePhoto() {
        if (AttachmentNames.remaining(state.attachments.size) == 0) { composerNote = fullNote; return }
        if (!CameraCapture.available(context)) { composerNote = "No camera app on this phone."; return }
        val target = CameraCapture.target(context)
        if (target == null) { composerNote = "Shiina could not create a file for the photo."; return }
        pendingCaptureUri = target.uri.toString()
        runCatching { cameraLauncher.launch(target.uri) }.onFailure {
            pendingCaptureUri = null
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

    /** IMP-192: attach the live clipboard image (sheet stays open so the attachment chips can follow in one more tap). */
    fun attachClipboardImage(picked: PickedFile) {
        if (state.attachments.any { AttachmentMeta.of(it)?.uri == picked.uri }) return
        if (AttachmentNames.remaining(state.attachments.size) == 0) { composerNote = fullNote; return }
        AttachmentPicker.attach(state, picked)
    }

    /** In-app recent photo tap: detach it when already attached, otherwise attach the really-queried file (sheet stays open). */
    fun toggleRecent(picked: PickedFile) {
        val existing = state.attachments.firstOrNull { AttachmentMeta.of(it)?.uri == picked.uri }
        if (existing != null) {
            AttachmentPicker.forget(existing)
            state.removeAttachment(existing)
            return
        }
        if (AttachmentNames.remaining(state.attachments.size) == 0) { composerNote = fullNote; return }
        val size = picked.sizeBytes
        if (size != null && size > 200L * 1024 * 1024) {
            composerNote = "${picked.name} is ${size shr 20} MiB; at most 200 MiB can be attached."
            return
        }
        AttachmentPicker.attach(state, picked)
    }

    /** Clipboard text goes into the message field: a clip has no name or size to attach. */
    fun pasteClipboard() {
        val text = ClipboardReader.text(context)
        if (text == null) { composerNote = "The clipboard has nothing to paste."; return }
        // IMP-192: remember each pasted text in the clipboard history.
        ClipboardHistory.remember(context, text)
        clipboardHistoryVersion++
        state.draft = if (state.draft.isBlank()) text else state.draft.trimEnd() + "\n" + text
    }

    // IMP-192: append an older history entry to the draft (never replaces typed text without asking).
    fun pasteHistory(text: String) {
        state.draft = if (state.draft.isBlank()) text else state.draft.trimEnd() + "\n" + text
    }

    /** IMP-192: save the live clipboard copy into history without pasting it. */
    fun saveClipboardToHistory(text: String) {
        ClipboardHistory.remember(context, text)
        clipboardHistoryVersion++
        composerNote = "Saved to clipboard history."
    }

    /** IMP-192: user-clearable clipboard history (sheet "Clear all"). */
    fun clearClipboardHistory() {
        ClipboardHistory.clear(context)
        clipboardHistoryVersion++
        composerNote = "Clipboard history cleared."
    }

    /** IMP-192: remove one entry from clipboard history (sheet per-row ×). */
    fun removeClipboardHistoryEntry(index: Int) {
        ClipboardHistory.removeAt(context, index)
        clipboardHistoryVersion++
    }

    /** IMP-192: quick-ask — combine an instruction with clipboard/history text and send in one tap. */
    fun quickAskSend(instruction: String, text: String) {
        if (text.isBlank()) { composerNote = "Clipboard is empty — nothing to ask. Copy something first."; return }
        ClipboardHistory.remember(context, text)
        clipboardHistoryVersion++
        state.draft = "$instruction\n\n$text"
        state.send()
    }

    /** IMP-192: quick-ask about the attachments already pending on the draft. */
    fun quickAskAttachments(prompt: String) {
        if (state.attachments.isEmpty()) { composerNote = "Attach something first, then ask about it."; return }
        state.draft = prompt
        state.send()
    }

    // The final answer replaces the streamed preview bubble one-for-one (one
    // item removed, one appended), so items.size and thinking can both stay the
    // same and the effect below would never re-run. Key on the tail item
    // itself — any in-place growth (streamed text, Work progress, card edits)
    // produces a new instance — otherwise content lands below the fold and
    // the user has to scroll down by hand to read it.
    val tail = state.items.lastOrNull()
    // IMP-079: follow the tail only at (or within 48dp of) the very end —
    // nothing further to scroll (!listState.canScrollForward), or the final
    // item's end within 48dp of the viewport's content bottom
    // (viewportEndOffset minus afterContentPadding) — rather than the last
    // two items: a tall streamed reply no longer drags a reader who has
    // scrolled up back down, while a reader at the bottom still pins
    // smoothly. (The instant scrollToItem below landed earlier; this pass
    // adds the 48dp tolerance and the upward-scroll pause.)
    fun isNearEnd(): Boolean {
        val info = listState.layoutInfo
        if (info.totalItemsCount == 0) return true
        val last = info.visibleItemsInfo.lastOrNull() ?: return false
        return last.index >= info.totalItemsCount - 1 &&
            (!listState.canScrollForward ||
                (last.offset.y + last.size.height) -
                    (info.viewportEndOffset - info.afterContentPadding) <= scrollNearEndPx)
    }
    val atEnd by remember(scrollNearEndPx) {
        snapshotFlow { isNearEnd() }
    }.collectAsState(initial = true)
    // IMP-079: pause auto-follow when the user scrolls up (even within the
    // 48dp tolerance) and resume only once they return to the near-end
    // zone — manually or via the scroll-down FAB, whose animated jump is
    // unchanged and needs no call-site change to re-enable follow.
    var autoFollowTail by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        var prevIndex = -1
        var prevOffset = 0
        snapshotFlow {
            Triple(
                listState.firstVisibleItemIndex,
                listState.firstVisibleItemScrollOffset,
                listState.isScrollInProgress,
            )
        }.collect { (index, offset, scrolling) ->
            val movedUp = prevIndex >= 0 &&
                (index < prevIndex || (index == prevIndex && offset < prevOffset))
            prevIndex = index
            prevOffset = offset
            if (movedUp && scrolling) {
                autoFollowTail = false
            } else if (isNearEnd()) {
                autoFollowTail = true
            }
        }
    }
    LaunchedEffect(state.items.size, state.thinking, tail) {
        // IMP-079: the live isScrollInProgress check (not just the collected
        // atEnd state) closes the race where a token lands in the same frame
        // as an upward drag/fling, and avoids fighting the FAB animation;
        // the next token re-pins once the scroll settles at the end.
        if (state.items.isNotEmpty() && atEnd && autoFollowTail && !listState.isScrollInProgress) {
            // Offset trick: the huge offset is clamped, anchoring the item's
            // END to the viewport bottom — a plain scrollToItem shows the
            // item's head and leaves the tail below the fold.
            // IMP-079: instant scrollToItem while streaming (animateScrollToItem
            // restarts its animation on every token and stutters); the FAB
            // keeps the animated jump.
            runCatching {
                listState.scrollToItem(
                    state.items.lastIndex + if (state.thinking) 1 else 0,
                    10_000_000,
                )
            }
        }
    }

    // IMP-020: single IME source. The root imePadding below is the ONLY
    // place that pads for the keyboard (it consumes the IME insets, so
    // descendants see zero); the composer must not pad for IME again or
    // the keyboard height is counted twice and the composer jumps/gaps.
    // Keyboard up: the root imePadding shrinks this whole screen (list,
    // above-composer stacks, composer) above the IME, but the shrink alone
    // strands a conversation that was sitting at its end — its tail ends up
    // below the fold and the list's own bottom content padding cannot clear
    // an IME outside the list's bounds. When the keyboard opens on a list
    // that was at its end, restore that end position.
    val imeBottom = WindowInsets.ime.getBottom(LocalDensity.current)
    var atEndBeforeIme by remember { mutableStateOf(false) }
    // IMP-164: in-chat full-text search + pinned filter. Pinned messages
    // always stay visible; other items filter to text matches. The search
    // bar jumps between matching turns, highlights the current match, and
    // the pinned chip in the header scrolls to the pinned message.
    var chatSearchOpen by rememberSaveable { mutableStateOf(false) }
    var chatSearchQuery by rememberSaveable { mutableStateOf("") }
    var chatSearchIndex by remember { mutableStateOf(-1) }
    var chatHighlightedId by remember { mutableStateOf<String?>(null) }
    var chatPinnedOnly by rememberSaveable { mutableStateOf(false) }
    // IMP-164 verify: pins toggle under state.conversationId
    // (MessageLongPress) and forget under the store id (drawer delete),
    // so the screen must load under that same id — the conversationId
    // param defaults to "shiina-chat" at the only call site and never
    // matches a real conversation, which left chips/marks/filter empty.
    val pinConversationId = state.conversationId ?: conversationId
    val pinnedIds = remember(pinConversationId, state.chatPinsRevision) {
        ChatPins.load(context, pinConversationId)
    }
    val visibleItems = remember(state.items, chatSearchQuery, chatPinnedOnly, pinnedIds) {
        val q = chatSearchQuery.trim()
        when {
            chatPinnedOnly -> state.items.filter { item ->
                (item is ChatItem.Msg && ChatPins.isPinnedVisible(item.msg.id, pinnedIds)) ||
                    (item is ChatItem.Task && ChatPins.isVisible(item.card.id, item.card.title, q, pinnedIds) && q.isNotEmpty())
            }
            q.isEmpty() -> state.items
            else -> state.items.filter { item ->
                when (item) {
                    is ChatItem.Msg -> ChatPins.isVisible(item.msg.id, item.msg.text, q, pinnedIds)
                    is ChatItem.Task -> ChatPins.isVisible(item.card.id, item.card.title, q, pinnedIds)
                    else -> false
                }
            }
        }
    }
    // IMP-164: matching turns in visible order for the search bar jumps.
    // A blank query has no matches (ChatPins.matchingIndices already
    // returns empty), so the bar reads "No matches" rather than a count
    // of every visible row.
    val searchMatches = remember(visibleItems, chatSearchQuery, pinnedIds) {
        val pairs = visibleItems.map { item ->
            when (item) {
                is ChatItem.Msg -> item.msg.id to item.msg.text
                is ChatItem.Task -> item.card.id to item.card.title
                else -> "" to ""
            }
        }
        ChatPins.matchingIndices(pairs, chatSearchQuery, pinnedIds)
    }
    fun jumpToMatch(visibleIndex: Int) {
        if (visibleIndex < 0) return
        chatSearchIndex = visibleIndex
        val item = visibleItems.getOrNull(visibleIndex)
        chatHighlightedId = when (item) {
            is ChatItem.Msg -> item.msg.id
            is ChatItem.Task -> item.card.id
            is ChatItem.Work -> "work:" + item.taskId
            is ChatItem.PendingSave -> "save:" + item.id
            is ChatItem.PendingBranch -> "branch:" + item.id
            null -> null
        }
        scope.launch {
            runCatching { listState.animateScrollToItem(visibleIndex) }
        }
    }
    fun jumpToNextMatch() {
        val next = ChatPins.nextMatch(searchMatches, chatSearchIndex)
        if (next >= 0) jumpToMatch(next)
    }
    fun jumpToPrevMatch() {
        val prev = ChatPins.prevMatch(searchMatches, chatSearchIndex)
        if (prev >= 0) jumpToMatch(prev)
    }
    // IMP-084: a task-notification deep link highlights its card here once
    // the conversation's items have rendered (the tapped run may belong to
    // a task still streaming steps, so resolve against both key spaces).
    LaunchedEffect(state.chatHighlightedTaskId, visibleItems) {
        val target = state.chatHighlightedTaskId ?: return@LaunchedEffect
        val idx = visibleItems.indexOfFirst { item ->
            (item is ChatItem.Task && item.card.id == target) ||
                (item is ChatItem.Task && item.card.runId == target) ||
                (item is ChatItem.Work && item.taskId == target)
        }
        if (idx >= 0) {
            chatHighlightedId = target
            listState.animateScrollToItem(idx)
            state.chatHighlightedTaskId = null
        }
    }
    fun jumpToPinned() {
        // Resolve against the list the grid will show after any in-flight
        // pinned-only toggle (the search-bar chip flips chatPinnedOnly and
        // jumps in the same click, before visibleItems recomputes), so the
        // scroll index and highlight id name the first pinned turn in the
        // list actually on screen. Mirrors the visibleItems filter above.
        val items = if (chatPinnedOnly) {
            val q = chatSearchQuery.trim()
            state.items.filter { item ->
                (item is ChatItem.Msg && ChatPins.isPinnedVisible(item.msg.id, pinnedIds)) ||
                    (item is ChatItem.Task && ChatPins.isVisible(item.card.id, item.card.title, q, pinnedIds) && q.isNotEmpty())
            }
        } else visibleItems
        val pinnedIndex = items.indexOfFirst {
            it is ChatItem.Msg && it.msg.id in pinnedIds
        }
        if (pinnedIndex < 0) return
        val pinnedItem = items[pinnedIndex]
        chatSearchIndex = pinnedIndex
        chatHighlightedId = (pinnedItem as? ChatItem.Msg)?.msg?.id
        scope.launch {
            runCatching { listState.animateScrollToItem(pinnedIndex) }
        }
    }
    // IMP-011: precomputed per-visible-row derivations, keyed in the same
    // pass as the search filter so indices always refer to visibleItems
    // (the previous take(index)/forward-scan used state.items indices,
    // which mismatched under an active search filter).
    val visibleState = remember(visibleItems, state.items) {
        val showMark = BooleanArray(visibleItems.size)
        var prevTime: Long? = null
        visibleItems.forEachIndexed { i, item ->
            if (item is ChatItem.Msg && item.msg.role == Role.User) {
                val t = item.msg.timeMs
                if (t != null) {
                    showMark[i] = prevTime == null || t - prevTime > 5 * 60_000L
                    prevTime = t
                }
            }
        }
        // Source attribution resolves against the FULL item list: a task
        // card may be filtered out by search while its user turn stays.
        val fullIndex = HashMap<String, Int>(visibleItems.size)
        state.items.forEachIndexed { i, item ->
            when (item) {
                is ChatItem.Msg -> fullIndex[item.msg.id] = i
                is ChatItem.Task -> fullIndex[item.card.id] = i
                is ChatItem.Work -> fullIndex["work:" + item.taskId] = i
                is ChatItem.PendingSave -> fullIndex["save:" + item.id] = i
                is ChatItem.PendingBranch -> fullIndex["branch:" + item.id] = i
            }
        }
        val sources = HashMap<Int, String?>()
        visibleItems.forEachIndexed { i, item ->
            if (item is ChatItem.Msg && item.msg.role == Role.User) {
                val fi = fullIndex[item.msg.id]
                sources[i] = if (fi != null) taskSourceLabel(state.items, fi) else null
            }
        }
        showMark to sources
    }
    val showTimeMarks = visibleState.first
    val visibleSources = visibleState.second
    // IMP-165: stored-turn index behind each visible bubble (for the
    // alternative-branches < n/m > switcher). Best match wins: exact
    // text+time first, then a same-group turn (a shown sibling resolves to
    // its origin), then text-only. Live/streaming bubbles map to nothing.
    val altTurnIndex = remember(visibleItems, state.altBranches, state.altSelections) {
        val turns = try { state.storedTurnsForAlt() } catch (_: Exception) { emptyList() }
        val groupOf = HashMap<Int, Int>()
        for ((origin, siblings) in state.altBranches) {
            groupOf[origin] = origin
            for (s in siblings) groupOf[s] = origin
        }
        HashMap<Int, Int>().apply {
            visibleItems.forEachIndexed { i, item ->
                if (item is ChatItem.Msg) {
                    val msg = item.msg
                    val exact = turns.indexOfLast { t ->
                        ((t.outcome == msg.text && msg.role == Role.Assistant) ||
                            (t.userText == msg.text && msg.role == Role.User) ||
                            (com.example.shiina.core.agent.AttachmentLines.words(t.userText) == msg.text && msg.role == Role.User)) &&
                            (msg.timeMs == null || t.atMs == msg.timeMs)
                    }
                    val at = if (exact >= 0) exact else turns.indexOfLast { t ->
                        (t.outcome == msg.text && msg.role == Role.Assistant) ||
                            (t.userText == msg.text && msg.role == Role.User) ||
                            (com.example.shiina.core.agent.AttachmentLines.words(t.userText) == msg.text && msg.role == Role.User)
                    }
                    if (at >= 0) put(i, groupOf[at] ?: at)
                }
            }
        }
    }
    // IMP-047 (single bottom-docked stack): pills/banners and DockedComposer
    // share ONE Column anchored to BottomCenter (see below), ending with the
    // composer, so every item stacks directly above it and grows with it —
    // no hardcoded 112.dp offset, no per-pill lift, no overlap when the
    // composer grows to 2-5 lines. composerReservePx is that column's
    // measured height: the list bottom padding must cover it in full.
    // 150dp stands only until the first measure lands.
    var aboveComposerPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    val composerReservePx = aboveComposerPx
    val listBottomPadding = if (composerReservePx > 0) {
        with(density) { (composerReservePx.toDp() + 12.dp) }
    } else {
        150.dp
    }
    LaunchedEffect(imeBottom) {
        if (imeBottom == 0) {
            atEndBeforeIme = !listState.canScrollForward
        } else if (atEndBeforeIme && state.items.isNotEmpty()) {
            runCatching {
                listState.scrollToItem(
                    state.items.lastIndex + if (state.thinking) 1 else 0,
                    10_000_000,
                )
            }
        }
    }

    Box(Modifier.fillMaxSize().background(c.bg).imePadding()) {
        if (state.items.isEmpty() && !state.thinking) {
            EmptyChat(state, onGuideToModels = { onMenuAction("Models") })
        } else {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(1),
                state = listState,
                modifier = Modifier.fillMaxSize().alpha(if (state.holding) 0.45f else 1f),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 16.dp, end = 16.dp, top = 76.dp, bottom = listBottomPadding),
            ) {
                itemsIndexed(
                    items = visibleItems,
                    key = { _, it -> when (it) { is ChatItem.Msg -> it.msg.id; is ChatItem.Task -> it.card.id; is ChatItem.Work -> "work:" + it.taskId; is ChatItem.PendingSave -> "save:" + it.id; is ChatItem.PendingBranch -> "branch:" + it.id } },
                    contentType = { _, it -> when (it) {
                        is ChatItem.Msg -> if (it.msg.role == Role.User) "user" else "assistant"
                        is ChatItem.Task -> "task"
                        is ChatItem.Work -> "work"
                        is ChatItem.PendingSave -> "save"
                        is ChatItem.PendingBranch -> "branch"
                    } },
                ) { index, item ->
                    // Centered time mark before the first exchange, and again after a gap of 5+ minutes.
                    // Precomputed in visibleState (visible-index space); see above.
                    if (item is ChatItem.Msg && item.msg.role == Role.User && item.msg.timeMs != null && showTimeMarks.getOrElse(index) { false }) {
                        TimeMarkLine(item.msg.timeMs!!)
                    }
                    when (item) {
                        is ChatItem.Msg -> if (item.msg.role == Role.User) {
                            Column(
                                Modifier.then(
                                    if (item.msg.id == chatHighlightedId) {
                                        Modifier.background(c.accentSoft.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                                    } else Modifier,
                                ),
                            ) {
                                // The attribution line names who handed this turn over:
                                // a computer, a channel or a schedule (never a phone turn).
                                UserTurn(
                                    item.msg, state, source = visibleSources[index],
                                    highlightQuery = chatSearchQuery.takeIf { it.isNotBlank() },
                                )
                                // IMP-164: a pin mark on bookmarked rows, so a
                                // pinned reply stays recognisable in the list
                                // itself, not only through the header chip.
                                if (item.msg.id in pinnedIds) {
                                    Row(
                                        Modifier.fillMaxWidth().padding(bottom = 4.dp),
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            ShiinaIcons.Pin, contentDescription = "Pinned message",
                                            tint = c.accent, modifier = Modifier.size(12.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text("Pinned", style = ShiinaType.Caption, color = c.accent)
                                    }
                                }
                                // IMP-165: < n/m > alternative switcher for this turn.
                                AltSwitcherRow(state, altTurnIndex[index])
                                // P67 ScreenMessage rows (app + time + note) from the stored
                                // note. The JSON read was synchronous on Main inside the item
                                // lambda; it now loads off-Main and the rows appear once ready.
                                val workspaceDir = remember(item.msg.id) { state.conversationWorkspaceDir() }
                                val enriched by produceState(initialValue = item.msg.screens, item.msg.id, workspaceDir) {
                                    value = withContext(Dispatchers.IO) {
                                        item.msg.screens.map { s -> screenNote(workspaceDir, s.id) ?: s }
                                    }
                                }
                                ScreenMessageRows(enriched, workspaceDir)
                            }
                        } else Column(
                            Modifier.then(
                                if (item.msg.id == chatHighlightedId) {
                                    Modifier.background(c.accentSoft.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                                } else Modifier,
                            ),
                        ) {
                            AssistantTurn(
                                item.msg,
                                onUndoMemory = state::undoMemory,
                                state = state,
                                onOpenRunDetail = onOpenRunDetail,
                                highlightQuery = chatSearchQuery.takeIf { it.isNotBlank() },
                            )
                            // IMP-164: a pin mark on bookmarked rows (see the
                            // user-row mark above).
                            if (item.msg.id in pinnedIds) {
                                Row(
                                    Modifier.fillMaxWidth().padding(bottom = 4.dp),
                                    horizontalArrangement = Arrangement.End,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        ShiinaIcons.Pin, contentDescription = "Pinned message",
                                        tint = c.accent, modifier = Modifier.size(12.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Pinned", style = ShiinaType.Caption, color = c.accent)
                                }
                            }
                            // IMP-165: < n/m > alternative switcher for this answer.
                            AltSwitcherRow(state, altTurnIndex[index])
                        }
                        is ChatItem.Task -> Column(
                            Modifier.then(
                                if (item.card.id == chatHighlightedId) {
                                    Modifier.background(c.accentSoft.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                                } else Modifier,
                            ),
                        ) {
                            DeskTaskCardView(
                                card = item.card,
                                elapsedSeconds = {
                                    if (item.card.phase == TaskPhase.Running || item.card.phase == TaskPhase.NeedsYou) state.elapsed else item.card.elapsedSeconds
                                },
                                onStop = { state.stopTask(item.card.id) },
                                onSeeProcess = { onOpenRunDetail(item.card.id) },
                                onSeeHowItWent = { onOpenHowItWent(item.card.id) },
                                onNeed = { state.resolveNeed(it) },
                                // IMP-090: failed cards offer Retry — refill
                                // the composer with the goal title for an
                                // immediate re-ask (no auto-send).
                                onRetry = if (item.card.phase == TaskPhase.Failed || item.card.phase == TaskPhase.Cancelled) {
                                    { state.fillDraft(item.card.title) }
                                } else null,
                            )
                            DeskTaskExtras(item.card, onOpenKeptPage, workspaceId = conversationId)
                        }
                        // IMP-011: lambda into the clock Text only; the
                        // row must not read state.elapsed here or it
                        // recomposes every second while a task runs.
                        is ChatItem.Work -> Column(
                            Modifier.then(
                                if ("work:" + item.taskId == chatHighlightedId) {
                                    Modifier.background(c.accentSoft.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                                } else Modifier,
                            ),
                        ) { WorkBlock(item.progress, elapsedSeconds = { state.elapsed }) }
                        is ChatItem.PendingSave -> Column(
                            Modifier.then(
                                if ("save:" + item.id == chatHighlightedId) {
                                    Modifier.background(c.accentSoft.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                                } else Modifier,
                            ),
                        ) {
                            PendingSaveCard(
                                item = item,
                                onChoose = { choice -> state.resolvePendingSave(item.id, choice) },
                            )
                        }
                        is ChatItem.PendingBranch -> Column(
                            Modifier.then(
                                if ("branch:" + item.id == chatHighlightedId) {
                                    Modifier.background(c.accentSoft.copy(alpha = 0.35f), RoundedCornerShape(16.dp))
                                } else Modifier,
                            ),
                        ) {
                            PendingBranchCard(
                                item = item,
                                onChoose = { choice -> state.resolvePendingBranch(item.id, choice) },
                            )
                        }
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
            // IMP-161: scroll-to-bottom is a floating glass surface; it
            // keeps its testTag/semantics/click and gains the live
            // backdrop blur when the studio resolved one.
            val scrollToBottom: () -> Unit = {
                scope.launch {
                    runCatching {
                        listState.animateScrollToItem(
                            state.items.lastIndex + if (state.thinking) 1 else 0,
                            10_000_000,
                        )
                    }
                }
            }
            com.example.shiina.ui.theme.GlassSurface(
                hazeState = glassBackdrop,
                shape = CircleShape, shadowElevation = 8.dp,
                onClick = scrollToBottom,
                modifier = Modifier.align(Alignment.BottomCenter)
                    // Clear the whole measured bottom chrome (docked composer
                    // + above-composer stack), not a fixed 140.dp guess: a
                    // 5-line draft + chips + pill stack taller than that hid
                    // the button behind the composer. Until the first
                    // measure lands the reserve is 0 and this is 48dp.
                    .padding(bottom = with(density) { (composerReservePx.toDp() + 12.dp) }).size(48.dp)
                    .testTag("chat/scroll-bottom")
                    .semantics { role = androidx.compose.ui.semantics.Role.Button },
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(ShiinaIcons.ChevronDown, contentDescription = "Scroll to bottom", tint = c.ink, modifier = Modifier.size(20.dp))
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
            onVoiceHistory = { (onOpenVoiceHistory ?: { onMenuAction("Voice chat history") })() },
            onVoiceSettings = { (onOpenVoiceSettings ?: { onMenuAction("Voice chat settings") })() },
            onTasksInChat = { showDeskTasks = true },
            onQueue = { showQueue = true },
            queueCount = remember(state.workerRevision, state.queuedSteers.size) { state.queueEntries().size },
            queuePaused = state.isQueuePaused(),
            onTerminal = { (onOpenTerminal ?: { onMenuAction("Terminal") })() },
            onExport = {
                (onExportConversation ?: { showExportSheet = true })()
            },
            onSearchInChat = { chatSearchOpen = true },
            // IMP-164: the header chip's count is pins that still exist in
            // this conversation; the tap jumps to the first pinned turn in
            // the current list (jump-only, so the scroll index stays valid
            // whether or not the pinned-only filter is on — the search
            // bar's toggle already covers isolating pins).
            pinnedMessageCount = remember(state.items, pinnedIds) {
                val ids = state.items.filterIsInstance<ChatItem.Msg>().map { it.msg.id }.toSet()
                pinnedIds.count { it in ids }
            },
            onPinnedClick = { jumpToPinned() },
            glassBackdrop = glassBackdrop,
            modifier = Modifier.align(Alignment.TopCenter),
        )
        if (chatSearchOpen) {
            // IMP-164: in-chat search bar with jump-between-matches. The
            // pinned chip scrolls to the first pinned message; matches are
            // counted and stepped with wrap-around, and the current match
            // is highlighted in the list below.
            Column(
                Modifier.fillMaxWidth().statusBarsPadding().padding(top = 64.dp, start = 16.dp, end = 16.dp),
            ) {
                com.example.shiina.ui.components.SearchField(
                    value = chatSearchQuery,
                    onValueChange = { chatSearchQuery = it; chatSearchIndex = -1 },
                    placeholder = "Search in chat",
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (pinnedIds.isNotEmpty()) {
                        Surface(
                            color = if (chatPinnedOnly) c.accentSoft else c.fill,
                            shape = RoundedCornerShape(16.dp),
                            modifier = Modifier.testTag("chat/pinned-filter")
                                .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                                    chatPinnedOnly = !chatPinnedOnly
                                    chatSearchIndex = -1
                                    chatHighlightedId = null
                                    if (chatPinnedOnly) jumpToPinned()
                                },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    ShiinaIcons.Pin, contentDescription = null, tint = c.accent,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    if (chatPinnedOnly) "Pinned only" else "Pinned",
                                    style = ShiinaType.Caption, color = c.ink2,
                                )
                            }
                        }
                    }
                    Text(
                        when {
                            searchMatches.isEmpty() -> "No matches"
                            ChatPins.matchPosition(searchMatches, chatSearchIndex) > 0 ->
                                "${ChatPins.matchPosition(searchMatches, chatSearchIndex)} of ${searchMatches.size}"
                            else -> "${searchMatches.size} match${if (searchMatches.size == 1) "" else "es"}"
                        },
                        style = ShiinaType.Caption, color = c.ink3,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "Prev", style = ShiinaType.Body, color = c.ink2,
                        modifier = Modifier.clickable(
                            enabled = searchMatches.isNotEmpty(),
                            role = androidx.compose.ui.semantics.Role.Button,
                        ) { jumpToPrevMatch() }.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Text(
                        "Next", style = ShiinaType.Body, color = c.ink2,
                        modifier = Modifier.clickable(
                            enabled = searchMatches.isNotEmpty(),
                            role = androidx.compose.ui.semantics.Role.Button,
                        ) { jumpToNextMatch() }.padding(horizontal = 8.dp, vertical = 6.dp),
                    )
                    Icon(
                        ShiinaIcons.Close, contentDescription = "Close search", tint = c.ink3,
                        modifier = Modifier.size(48.dp).clickable(role = androidx.compose.ui.semantics.Role.Button) {
                            chatSearchOpen = false
                            chatSearchQuery = ""
                            chatPinnedOnly = false
                            chatSearchIndex = -1
                            chatHighlightedId = null
                        },
                    )
                }
            }
        }

        // P55/P65 above-composer stacks + P71 DeskPill for the running task.
        // The pill is the persistent copy of the in-list task card, so it is
        // shown only while that card is scrolled out of view — with the card
        // visible the two boxes duplicated the same run.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onGloballyPositioned { aboveComposerPx = it.size.height },
        ) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            // IMP-188: offer the newest checkpoint of an interrupted run
            // ("Resume from step N" + a dismiss that clears the file).
            // Hidden while this conversation is working — the live task
            // owns the screen (and its own checkpoint is the live one).
            val resumable = remember(state.checkpointRevision, state.conversationId, state.working) {
                if (state.working) emptyList() else state.availableCheckpoints()
            }
            resumable.firstOrNull()?.let { cp ->
                Surface(
                    color = c.surface,
                    shape = RoundedCornerShape(14.dp),
                    shadowElevation = 6.dp,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                ) {
                    Row(
                        Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                cp.goal.take(80),
                                style = ShiinaType.Body, color = c.ink, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val age = state.checkpointAgeLabel()
                            Text(
                                listOfNotNull(
                                    if (cp.note.isNotBlank()) "${cp.resumeLabel()} · ${cp.note.take(60)}" else cp.resumeLabel(),
                                    age,
                                ).joinToString(" · "),
                                style = ShiinaType.Hint, color = c.ink3, maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        TextButton(onClick = { state.resumeCheckpoint(cp) }) {
                            Text(cp.resumeLabel(), color = c.accent)
                        }
                        IconButton(onClick = { state.dismissCheckpoint(cp) }) {
                            Icon(
                                ShiinaIcons.Close,
                                contentDescription = "Dismiss interrupted task resume",
                                tint = c.ink3,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
            state.runningTaskCard()?.let { card ->
                val cardIndex = state.items.indexOfFirst { it is ChatItem.Task && it.card.id == card.id }
                val cardVisible by remember(cardIndex) {
                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.index == cardIndex } }
                }.collectAsState(initial = false)
                if (!cardVisible) {
                    DeskPill(card, elapsedSeconds = { if (card.phase == TaskPhase.Running || card.phase == TaskPhase.NeedsYou) state.elapsed else card.elapsedSeconds }, onStop = { state.stopTask(card.id) }, onSeeProcess = { onOpenRunDetail(card.id) },
                        onTakeOver = { state.takeoverRequested = true },
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp))
                }
            }
            // Opt-in agent screen: once this task's screen has opened, offer
            // Pin screen. Tapping pins the live preview below; ignoring it
            // changes nothing — the task runs either way.
            val pinCard = state.runningTaskCard() ?: state.lastTaskCard()
            // Card evidence (screenshots/sources/kept page) counts too: the
            // latch resets when another tracked task takes over, but a finished
            // screen task's card still proves a screen existed.
            if (pinCard != null && (state.pipScreenSeen ||
                    pinCard.screenshotIds.isNotEmpty() || pinCard.sources.isNotEmpty() ||
                    pinCard.keptPage != null)
            ) {
                PinScreenPill(
                    pinned = state.pinnedTaskId == pinCard.id,
                    onClick = {
                        if (state.pinnedTaskId == pinCard.id) state.unpinScreen() else state.pinScreen(pinCard.id)
                    },
                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 8.dp),
                )
            }
            QuoteChip(state)
            EditMessageBanner(state)
            FollowUpBar(state)
            }
            DockedComposer(
                state = state,
                conversationId = conversationId,
                note = composerNote,
                onDismissNote = { composerNote = null },
                onShowPlus = { showPlus = true },
                onShowNextTurn = { showNextTurn = true },
                onShowQueue = { showQueue = true },
            )
        }

        // Agent screen (opt-in): live view of a task's screen, orange while
        // it needs the user; tap opens its run detail. Nothing auto-spawns:
        // the PiP shows only for the task the user pinned with the Pin
        // screen pill above the composer (ChatState.pinnedTaskId), and only
        // once that task's screen has actually opened (pipScreenSeen) — so
        // a command/chat task never offers it, and ignoring the pill costs
        // nothing (no capture loop runs while unpinned). The user's collapse
        // latches in pipClosed until the next task. After the turn ends a
        // pinned screen stays on the last task's card while the agent
        // display is up; the display itself is only taken down by its Power
        // button (or the idle app-close), never by turn end.
        state.runningTaskCard()?.let { card ->
            if (state.pinnedTaskId == card.id) {
                AgentPip(
                    state = state,
                    awaitingUser = state.needsAnswer,
                    collapsed = state.pipClosed,
                    onCollapsedChange = { state.pipClosed = it },
                    onOpenDetail = { onOpenRunDetail(card.id) },
                    // Collapsed: a small circle centred below the header's
                    // three-dots button (header bottom is status bar + 52dp;
                    // the button centre is 34dp from the right edge).
                    modifier = if (state.pipClosed) {
                        Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 56.dp, end = 20.dp)
                    } else {
                        Modifier.align(Alignment.TopEnd).padding(top = 76.dp, end = 10.dp)
                    },
                )
            }
        } ?: state.lastTaskCard()?.let { card ->
            if (state.pinnedTaskId == card.id) {
                AgentPip(
                    state = state,
                    awaitingUser = false,
                    collapsed = state.pipClosed,
                    onCollapsedChange = { state.pipClosed = it },
                    onOpenDetail = { onOpenRunDetail(card.id) },
                    modifier = if (state.pipClosed) {
                        Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 56.dp, end = 20.dp)
                    } else {
                        Modifier.align(Alignment.TopEnd).padding(top = 76.dp, end = 10.dp)
                    },
                )
            }
        }

        // P61 InteractiveOperationScreen takeover shell (full-screen), opened
        // from the running task's card footer via ChatState's takeover flag
        // (set by the DeskPill "Take over" affordance in DeskCards).
        if ((takeoverVisible || state.takeoverRequested) && state.runningTaskCard() != null) {
            InteractiveOperationScreen(state = state, onClose = { takeoverVisible = false; state.takeoverRequested = false })
        }

        if (showSkills) {
            // The real Skills page (the same composable Settings › Skills opens);
            // FeaturePage only needs a bound SettingsState for the pages that read it.
            val settingsState = remember(context) { SettingsState().apply { bind(context) } }
            BackHandler { showSkills = false }
            FeaturePage(
                Feature.SKILLS, settingsState,
                onBack = { showSkills = false },
                // P146 "write this down": draft a save-as-skill instruction
                // from this chat's last user message into the composer.
                onDraftFromChat = { _ ->
                    val lastUser = state.items.filterIsInstance<ChatItem.Msg>()
                        .lastOrNull { it.msg.role == Role.User }?.msg?.text.orEmpty()
                    if (lastUser.isNotBlank()) {
                        fillDraftGuarded("Write this down as a skill to reuse later: $lastUser")
                    }
                    showSkills = false
                },
            )
        }
    }

    if (showPlus) {
        // IMP-008: the clipboard-history store read runs on Dispatchers.IO
        // via produceState, keyed on the version bump every mutation makes
        // (and on the sheet opening), instead of synchronously in remember
        // on the main thread. null = still loading; the sheet renders an
        // empty history (an honest empty state, never invented entries).
        val clipboardHistory by produceState<List<String>?>(initialValue = null, clipboardHistoryVersion, showPlus) {
            value = withContext(Dispatchers.IO) { ClipboardHistory.items(context.applicationContext) }
        }
        PlusSheet(
            state = state,
            onDismiss = { showPlus = false },
            onOpenSkills = { showSkills = true },
            onCamera = { takePhoto() },
            onPhotos = { pickPhotos() },
            onToggleRecent = { toggleRecent(it) },
            onFiles = { pickFiles() },
            onGrantFolder = { grantFolderLauncher() },
            onClipboard = { pasteClipboard() },
            // IMP-192: clipboard history + quick-ask chips in the + sheet.
            clipboardHistory = clipboardHistory.orEmpty(),
            onQuickAsk = { instruction, text -> quickAskSend(instruction, text) },
            onPasteHistory = { pasteHistory(it) },
            onClearHistory = { clearClipboardHistory() },
            onRemoveHistoryEntry = { removeClipboardHistoryEntry(it) },
            onSaveClipboardToHistory = { saveClipboardToHistory(it) },
            onAskAboutAttachments = { quickAskAttachments(it) },
            onAttachClipboardImage = { attachClipboardImage(it) },
            onFillDraft = { text -> fillDraftGuarded(text) },
        )
    }
    if (showNextTurn) {
        // Modular picker: Add provider (top) → configured providers →
        // that provider's models → reasoning-effort popup on pick. Effort
        // levels resolve from the currently selected model (declared, else
        // manual for the manual protocols, none for Anthropic/Gemini
        // without a declaration); the options are the models the saved
        // providers really hold, grouped by provider, each with its
        // declared context window for the clean row label.
        // IMP-008: every store read behind this sheet (thinking levels,
        // providers + per-model windows, main model, global effort, declared
        // window) runs on Dispatchers.IO via produceState — none of it
        // resolves in remember on the main thread. ProviderStore.load
        // decrypts the sealed keys, so it was the blocking part; null =
        // still loading, and the sheet shows its honest empty states (no
        // models / no levels) until the reads land, exactly as it already
        // did for a genuinely empty store.
        val levelsState by produceState(initialValue = Pair<List<String>, Boolean>(emptyList(), false), showNextTurn, state.chatModel) {
            value = withContext(Dispatchers.IO) { thinkingLevelsFor(context.applicationContext, state.chatModel) }
        }
        val providers by produceState<List<com.example.shiina.settings.StoredProvider>?>(initialValue = null, showNextTurn) {
            value = withContext(Dispatchers.IO) { ProviderStore.load(context.applicationContext) }
        }
        val optionsState by produceState<List<ProviderOption>>(initialValue = emptyList(), showNextTurn, providers) {
            val loaded = providers.orEmpty()
            value = withContext(Dispatchers.IO) {
                loaded.filter { it.models.isNotEmpty() }.map { p ->
                    ProviderOption(
                        name = com.example.shiina.settings.FreeProvider.displayName(p.name),
                        models = p.models.map { model ->
                            ModelOption(
                                model = model,
                                provider = com.example.shiina.settings.FreeProvider.tag(p),
                                contextTokens = runCatching {
                                    com.example.shiina.settings.ProviderModelFactory.capabilitiesForModel(p, model).contextTokens
                                }.getOrDefault(0),
                            )
                        },
                    )
                }
            }
        }
        val mainModel by produceState<String?>(initialValue = null, showNextTurn) {
            value = withContext(Dispatchers.IO) { ProviderStore.loadMainModel(context.applicationContext) }
        }
        val globalEffortState by produceState<String?>(initialValue = null, showNextTurn) {
            value = withContext(Dispatchers.IO) { ThinkingChoice.globalEffort(context.applicationContext) }
        }
        val modelTokensState by produceState(initialValue = 0, showNextTurn, state.chatModel) {
            value = withContext(Dispatchers.IO) { state.contextWindowTokens() }
        }
        val (levels, fromProvider) = levelsState
        NextTurnSheet(
            state = state,
            defaultModel = mainModel,
            options = optionsState,
            thinkingLevels = levels,
            thinkingFromProvider = fromProvider,
            globalEffort = globalEffortState,
            modelTokens = modelTokensState,
            onPickModel = { model ->
                state.chatModel = model
                ChatModelChoice.save(context, conversationId, model)
            },
            onPickEffort = { effort -> state.thinkingEffort = effort },
            onPickContext = { tokens ->
                state.contextWindowOverride = tokens
                ChatContextChoice.save(context, conversationId, tokens)
            },
            onMoreModels = { onMenuAction("Models") },
            onDismiss = { showNextTurn = false },
        )
    }
    state.pendingReplaceDraft?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { state.cancelReplaceDraft() },
            containerColor = c.surface,
            title = { Text("Replace current draft?", style = ShiinaType.Title, color = c.ink) },
            text = { Text("This task will replace what you've already typed.", style = ShiinaType.Body, color = c.ink2) },
            confirmButton = {
                TextButton(onClick = { state.confirmReplaceDraft() }) { Text("Replace draft", color = c.accent) }
            },
            dismissButton = { TextButton(onClick = { state.cancelReplaceDraft() }) { Text("Cancel", color = c.ink) } },
        )
    }
    if (showUsage) {
        ConversationUsageSheet(state) { showUsage = false }
    }
    // IMP-128: Chat overflow "Export conversation" lands here when the host
    // supplied no callback — the same sheet ShiinaApp hosts, so there is no
    // second (unredacted) export path. Provider keys load on IO (Keystore
    // decrypt); until they land, shape-based redaction still applies.
    if (showExportSheet) {
        var exportSecrets by remember { mutableStateOf<List<String>>(emptyList()) }
        LaunchedEffect(context, exportSecrets.isEmpty()) {
            if (exportSecrets.isNotEmpty()) return@LaunchedEffect
            exportSecrets = withContext(Dispatchers.IO) {
                runCatching { ProviderStore.load(context) }
                    .getOrDefault(emptyList())
                    .flatMap { listOf(it.apiKey) + it.apiKeys }
                    .filter { it.isNotBlank() }
            }
        }
        ExportConversationSheet(
            messages = state.exportMessages(),
            onDismiss = { showExportSheet = false },
            secretValues = exportSecrets,
            baseName = "conversation",
        )
    }
    if (showDeskTasks) {
        DeskTasksSheet(
            tasks = state.tasksInChat(),
            onDismiss = { showDeskTasks = false },
            onOpenTask = { taskId -> showDeskTasks = false; onOpenRunDetail(taskId) },
        )
    }
    if (showQueue) {
        TaskQueueSheet(
            state = state,
            onDismiss = { showQueue = false },
            onOpenConversation = { conversationId ->
                showQueue = false
                state.openConversation(conversationId)
            },
        )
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
    onQueue: () -> Unit = { onMenuAction("Task queue") },
    queueCount: Int = 0,
    queuePaused: Boolean = false,
    onTerminal: () -> Unit = { onMenuAction("Terminal") },
    onExport: () -> Unit = { onMenuAction("Export conversation") },
    onSearchInChat: () -> Unit = {},
    // IMP-164: pinned-message header chip — shown only when this
    // conversation has pins; tapping jumps to the first pinned turn
    // (and turns on the pinned-only filter, like the search bar does).
    pinnedMessageCount: Int = 0,
    onPinnedClick: () -> Unit = {},
    // IMP-161: live Haze backdrop for the floating glass blocks; null
    // keeps the plain translucent glass surface rendering.
    glassBackdrop: dev.chrisbanes.haze.HazeState? = null,
    modifier: Modifier = Modifier,
) {
    val c = LocalShiinaColors.current
    Row(
        modifier = modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassBlock(glassBackdrop = glassBackdrop) {
            Box {
                HeaderIcon(ShiinaIcons.MenuLines, "Menu", onOpenDrawer)
                if (hasRunningOtherChats) {
                    Box(Modifier.size(7.dp).align(Alignment.TopEnd).padding(top = 2.dp).background(c.accent, CircleShape))
                }
            }
            HeaderIcon(ShiinaIcons.Pencil, "New chat", onNewChat)
        }
        Spacer(Modifier.weight(1f))
        // IMP-164: pinned-message chip (the test line's "header chip"):
        // visible only with pins; jumps to the first pinned turn.
        if (pinnedMessageCount > 0) {
            Surface(
                color = c.accentSoft, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.testTag("chat/pinned-chip")
                    .semantics { role = androidx.compose.ui.semantics.Role.Button; stateDescription = "Pinned messages" }
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { onPinnedClick() },
            ) {
                Row(
                    Modifier.height(44.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(ShiinaIcons.Pin, contentDescription = "Pinned messages", tint = c.accent, modifier = Modifier.size(14.dp))
                    Text(
                        if (pinnedMessageCount == 1) "Pinned" else "Pinned $pinnedMessageCount",
                        style = ShiinaType.Caption, color = c.accent, maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
        }
        // IMP-161: title pill as a glass surface — testTag/semantics/click
        // unchanged; only the backdrop behind it gains the live blur.
        com.example.shiina.ui.theme.GlassSurface(
            hazeState = glassBackdrop,
            shadowElevation = 6.dp,
            onClick = onTitleClick,
            modifier = Modifier.testTag("chat/title")
                .semantics { role = androidx.compose.ui.semantics.Role.Button; stateDescription = "Shiina, usage" },
        ) {
            Box(Modifier.height(44.dp).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text("Shiina", style = ShiinaType.Wordmark, color = c.ink)
            }
        }
        Spacer(Modifier.weight(1f))
        GlassBlock(glassBackdrop = glassBackdrop) {
            // Header trimmed (user request): only Terminal + More stay
            // inline; Voice history, Tasks in this chat, and Task queue
            // live in the More menu below.
            HeaderIcon(ShiinaIcons.Terminal, "Terminal") { onTerminal() }
            ChatMoreMenu(
                hasHistory = hasHistory,
                onNewChat = onNewChat,
                onVoiceHistory = onVoiceHistory,
                onTasksInChat = onTasksInChat,
                onQueue = onQueue,
                onTerminal = onTerminal,
                onVoiceSettings = onVoiceSettings,
                onExport = onExport,
                onSearchInChat = onSearchInChat,
            )
        }
    }
}

/**
 * IMP-161: a floating header block. With a live [glassBackdrop] it is a
 * [com.example.shiina.ui.theme.GlassSurface] (real backdrop blur behind
 * the translucent glass); without one it is the plain translucent glass
 * surface exactly as before.
 */
@Composable
private fun GlassBlock(
    glassBackdrop: dev.chrisbanes.haze.HazeState? = null,
    content: @Composable () -> Unit,
) {
    com.example.shiina.ui.theme.GlassSurface(
        hazeState = glassBackdrop,
        shadowElevation = 6.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) { content() }
    }
}

@Composable
private fun HeaderIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    val tag = when (label) {
        "Menu" -> "chat/menu"
        "New chat" -> "chat/new-chat"
        else -> "chat/header/${label.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "item" }}"
    }
    Box(
        modifier = Modifier.size(48.dp)
            .testTag(tag)
            // Non-merged: the icon's contentDescription ("Menu", "New chat",
            // …) must survive as its own description for uiautomator; merging
            // here collapses it into this Box and TalkBack reads only the role.
            .semantics { role = androidx.compose.ui.semantics.Role.Button }
            .clickable(role = androidx.compose.ui.semantics.Role.Button) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = c.ink, modifier = Modifier.size(22.dp))
    }
}

/**
 * Empty chat (upstream `EmptyState`): a centred two-line greeting between the header
 * and the composer, with up to three thin-outline example chips under it. There is no
 * start animation and nothing coloured on the page.
 *
 * The chips come from this phone: the curated cases whose apps are installed, else
 * generic ones whose system action finds an app. They collapse while the keyboard is
 * up (only the greeting stays above the field), and tapping one fills its words in.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmptyChat(state: ChatState, onGuideToModels: (() -> Unit)? = null) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    val hour = remember(state.conversationId) { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
    // A fresh set of examples each time an empty conversation is opened.
    val seed = remember(state.conversationId) { System.nanoTime() }
    val ideas by produceState(emptyList<Idea>(), seed) {
        value = withContext(Dispatchers.IO) { loadEmptyIdeas(context, Random(seed)) }
    }
    // The keyboard's target height drops to 0 as it starts closing, so the examples come
    // back with the closing animation instead of a beat after it.
    val keyboardStaying = WindowInsets.imeAnimationTarget.getBottom(LocalDensity.current) > 0
    val typing = state.focused && keyboardStaying
    // IMP-200: sample-prompt gallery (category chips below), dismissed keys
    // stay hidden across launches, and a no-model tap guides to model setup
    // instead of filling. Visible always (not only pre-setup) so the gallery
    // previews phone control / browsing / sandbox / scheduling after setup too.
    val tourPrefs = remember(context) { com.example.shiina.setup.OnboardingTourPrefs(context) }
    var dismissed by remember(context) { mutableStateOf(tourPrefs.dismissed) }
    val modelConfigured = remember(context) {
        runCatching { com.example.shiina.settings.ProviderStore.loadMainModel(context) != null }
            .getOrDefault(false)
    }
    val samplePrompts = com.example.shiina.setup.SamplePrompts.visible(
        modelConfigured = modelConfigured, dismissed = dismissed,
    )
    val scrollState = rememberScrollState()
    var maxSampleH by remember { mutableStateOf(0.dp) }
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 24.dp)
            .verticalScroll(scrollState),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            ChatLogic.greetingForHour(hour),
            style = EmptyGreeting,
            color = c.ink, textAlign = TextAlign.Center,
        )
        // The same sentence the empty composer shows, so the two read as one page.
        Text(
            ChatLogic.placeholder(hasHistory = false, busy = false, answered = false, hasVoice = false),
            style = EmptyGreeting,
            color = c.ink, textAlign = TextAlign.Center,
        )
        // IMP-200: sample-prompt gallery — category chips that preview what
        // Shiina can do. Tap fills the composer (never auto-sends) when a
        // model exists, else guides to model setup; the × dismisses for good.
        if (samplePrompts.isNotEmpty()) {
            Column(
                Modifier.padding(top = 26.dp)
                    .onSizeChanged { maxSampleH = maxOf(maxSampleH, it.height.dp) },
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Grouped by category so each capability reads as its own row.
                com.example.shiina.setup.SamplePrompts.byCategory(samplePrompts)
                    .forEach { (category, prompts) ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            prompts.forEach { sample ->
                                EmptyIdeaChip(
                                    Idea(sample.key, sample.title, sample.prompt, com.example.shiina.ui.theme.ShiinaIcons.Sparkles),
                                    onDismiss = {
                                        tourPrefs.dismiss(sample.key)
                                        dismissed = tourPrefs.dismissed
                                    },
                                ) {
                                    when (com.example.shiina.setup.SamplePrompts.onTap(modelConfigured)) {
                                        com.example.shiina.core.chat.SamplePrompts.TapAction.FILL_COMPOSER ->
                                            state.requestFillDraft(sample.prompt)
                                        com.example.shiina.core.chat.SamplePrompts.TapAction.GUIDE_TO_MODEL_SETUP ->
                                            onGuideToModels?.invoke()
                                    }
                                }
                            }
                        }
                        if (category == "Chat" && samplePrompts.size > 1) {
                            Text(
                                "Try a sample — tap to fill, × to dismiss.",
                                style = ShiinaType.Caption, color = c.ink3, textAlign = TextAlign.Center,
                            )
                        }
                    }
                if (com.example.shiina.setup.SamplePrompts.needsModelHint(modelConfigured)) {
                    Text(
                        "Connect a model in Settings › Models to send a sample prompt.",
                        style = ShiinaType.Caption, color = c.ink3, textAlign = TextAlign.Center,
                    )
                }
            }
        }
        AnimatedVisibility(
            visible = !typing && ideas.isNotEmpty(),
            enter = fadeIn(tween(240)) + expandVertically(tween(320)),
            exit = fadeOut(tween(160)) + shrinkVertically(tween(320)),
        ) {
            Column(
                Modifier.padding(top = 26.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ideas.forEach { idea ->
                    EmptyIdeaChip(idea) {
                        val url = idea.url
                        if (url != null) {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            }.onFailure { state.requestFillDraft(idea.prompt) }
                        } else {
                            state.requestFillDraft(idea.prompt)
                        }
                    }
                }
            }
        }
    }
}

/** The empty chat's greeting: the page's one large line, twice (upstream `EmptyGreeting`). */
private val EmptyGreeting = ShiinaType.LargeTitle.copy(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.3).sp)

/** The words on an example chip (upstream `EmptyIdeaText`). */
private val EmptyIdeaText = ShiinaType.Body.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)

/** One example: a thin-outline pill, a grey line icon on the left, one line of words that ellipsizes. */
@Composable
private fun EmptyIdeaChip(idea: Idea, onDismiss: (() -> Unit)? = null, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    val shape = RoundedCornerShape(19.dp)
    Row(
        Modifier.widthIn(max = 340.dp).heightIn(min = 38.dp).clip(shape)
            .border(1.dp, c.hair, shape)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 15.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(idea.icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = c.ink3)
        Spacer(Modifier.width(8.dp))
        Text(idea.title, style = EmptyIdeaText, color = c.ink2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onDismiss != null) {
            Spacer(Modifier.width(6.dp))
            Icon(
                ShiinaIcons.Close, contentDescription = "Dismiss ${idea.title}",
                modifier = Modifier.size(14.dp)
                    .clickable(role = androidx.compose.ui.semantics.Role.Button) { onDismiss() },
                tint = c.ink3,
            )
        }
    }
}

/** P54 DeskTasksSheet: bottom sheet of this conversation's tasks; tap -> run detail. Live rows show phase + elapsed. */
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
                    val live = card.phase == TaskPhase.Running || card.phase == TaskPhase.NeedsYou || card.phase == TaskPhase.Queued
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .then(if (card.liveRun) Modifier.clickable { onOpenTask(card.id) } else Modifier)
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(card.title, style = ShiinaType.Body, color = c.ink, maxLines = 1)
                            Text(
                                if (live) "${card.phase.label} · ${com.example.shiina.core.ChatLogic.formatClock(card.elapsedSeconds)}"
                                else card.phase.label,
                                style = ShiinaType.Hint, color = c.ink3,
                            )
                        }
                        if (card.liveRun) {
                            Icon(ShiinaIcons.ChevronRight, contentDescription = "Open task", tint = c.ink3, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

/** IMP-169: Task Queue & Priority Manager sheet. Lists every queued
 * background/channel/scheduled/follow-up/run across chats, grouped by
 * lane (capacity, next task, steer) with its position in that lane as
 * its priority. Actions: Inspect (tap, then Open chat), Reorder
 * (up/down within the lane), Promote (head of the lane), Pause or
 * Resume per entry, Pause all or Resume all, and Cancel per entry.
 * Claimed entries are already starting: shown with no actions the
 * core would refuse. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TaskQueueSheet(
    state: ChatState,
    onDismiss: () -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    // Recompose on worker queue edits (RAM jobs) and follow-up changes.
    @Suppress("UNUSED_EXPRESSION") state.workerRevision
    @Suppress("UNUSED_EXPRESSION") state.queuedSteers.size
    val serviceQueue = com.example.shiina.task.TaskService.liveGlue?.queue
        ?: com.example.shiina.task.TaskService.liveCenter?.followUps
    val serviceChanges by (serviceQueue?.changes ?: kotlinx.coroutines.flow.MutableStateFlow(emptyList<com.example.shiina.core.run.QueuedFollowUp>()))
        .collectAsState()
    val servicePaused by (serviceQueue?.pausedAll
        ?: kotlinx.coroutines.flow.MutableStateFlow(false)).collectAsState()
    val workerPaused by state.workerQueuePaused().collectAsState()
    var entries by remember { mutableStateOf(state.queueEntries()) }
    var expandedId by remember { mutableStateOf<String?>(null) }
    var confirmPause by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    fun refresh() { entries = state.queueEntries() }

    // Live refresh: any queue lane change while the sheet is open rebuilds
    // the rows, so a manager never acts on a stale snapshot.
    androidx.compose.runtime.LaunchedEffect(serviceChanges, workerPaused, servicePaused, state.queuedSteers.toList()) {
        refresh()
    }
    val anyPaused = entries.any { it.paused } || servicePaused || workerPaused

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = c.surface) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Task queue", style = ShiinaType.Title, color = c.ink, modifier = Modifier.weight(1f))
                if (anyPaused) {
                    TextButton(onClick = {
                        val n = state.resumeAllQueued()
                        refresh()
                        note = if (n > 0) "Resumed $n queued item(s)." else "Nothing held to resume."
                    }) {
                        Text("Resume all", color = c.accent)
                    }
                }
                if (entries.isNotEmpty()) {
                    TextButton(onClick = { confirmPause = true }) {
                        Text("Pause all", color = c.bad)
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "Queued work across chats, by lane. Promote puts an item first in its lane; reorder moves it one step.",
                style = ShiinaType.Caption, color = c.ink3,
            )
            Spacer(Modifier.height(12.dp))
            if (entries.isEmpty()) {
                Text("Nothing is queued right now.", style = ShiinaType.Body, color = c.ink2)
            } else {
                entries.forEach { entry ->
                    val expanded = expandedId == entry.id
                    // IMP-169: QueueEntry.position is 1-based in its lane
                    // (see ChatState.queueEntries), so the head is position 1.
                    val posHint = if (entry.laneSize > 1) " · #${entry.position} of ${entry.laneSize}" else ""
                    // IMP-169 (verify): a RAM worker job at the head of the RAM
                    // slice cannot move earlier/promote (move/promote refuse
                    // index 0 there), even when durable jobs ahead of it make
                    // its lane position > 1; steers and RAM worker jobs have
                    // no hold (ChatState.setQueuedEntryPaused returns false),
                    // so they get no Pause button instead of a dead one.
                    val ramSliceHead = entry.id.startsWith("ram:") &&
                        entry.id.substringAfterLast(':') == "0"
                    val atTop = entry.position <= 1 || ramSliceHead
                    val canPause = !entry.lane.startsWith("steer:") && !entry.id.startsWith("ram:")
                    val atBottom = entry.position >= entry.laneSize
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { expandedId = if (expanded) null else entry.id }
                            .padding(vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    entry.title,
                                    style = ShiinaType.Body, color = c.ink, maxLines = 1,
                                )
                                Text(
                                    "${entry.kind}$posHint · ${entry.detail}" +
                                        if (entry.claimed) " · starting…" else if (entry.paused) " · paused" else "",
                                    style = ShiinaType.Caption, color = c.ink3, maxLines = 1,
                                )
                            }
                            if (!entry.claimed) {
                                QueueIconButton(
                                    icon = ShiinaIcons.ChevronUp,
                                    label = "Move earlier",
                                    enabled = !atTop,
                                ) {
                                    if (state.moveQueuedEntry(entry, -1)) refresh()
                                    else note = "Could not move — it is already first in its lane."
                                }
                                QueueIconButton(
                                    icon = ShiinaIcons.ChevronDown,
                                    label = "Move later",
                                    enabled = !atBottom,
                                ) {
                                    if (state.moveQueuedEntry(entry, 1)) refresh()
                                    else note = "Could not move — it is already last in its lane."
                                }
                                if (!atTop) {
                                    TextButton(onClick = {
                                        if (state.promoteQueuedEntry(entry)) refresh()
                                        else note = "Could not promote — already first in its lane."
                                    }) {
                                        Text("Promote", color = c.accent)
                                    }
                                }
                                if (canPause) {
                                    IconButton(onClick = {
                                        val ok = if (entry.paused) state.resumeQueuedEntry(entry) else state.pauseQueuedEntry(entry)
                                        if (ok) refresh() else note = "Could not change pause — it may have just started."
                                    }) {
                                        Icon(
                                            if (entry.paused) ShiinaIcons.Play else ShiinaIcons.Pause,
                                            contentDescription = if (entry.paused) "Resume queued task" else "Pause queued task",
                                            tint = if (entry.paused) c.accent else c.ink2,
                                        )
                                    }
                                }
                                IconButton(onClick = {
                                    if (state.cancelQueuedEntry(entry)) refresh()
                                    else note = "Could not cancel — it may have just started."
                                }) {
                                    Icon(ShiinaIcons.Close, contentDescription = "Cancel queued task", tint = c.bad)
                                }
                            } else {
                                Text("Starting…", style = ShiinaType.Caption, color = c.ink3)
                            }
                        }
                        if (expanded) {
                            Spacer(Modifier.height(6.dp))
                            Text(entry.detail, style = ShiinaType.Caption, color = c.ink2)
                            Spacer(Modifier.height(6.dp))
                            TextButton(onClick = { onOpenConversation(entry.conversationId) }) {
                                Text("Open chat", color = c.accent)
                            }
                        }
                    }
                }
            }
            if (note != null) {
                Spacer(Modifier.height(8.dp))
                Text(note!!, style = ShiinaType.Caption, color = c.bad)
            }
            Spacer(Modifier.height(20.dp))
        }
    }

    if (confirmPause) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmPause = false },
            containerColor = c.surface,
            title = { Text("Pause the queue?", style = ShiinaType.Title, color = c.ink) },
            text = {
                Text(
                    "This holds every queued item — nothing new starts until you resume. Running tasks keep going, and you can resume any item here.",
                    style = ShiinaType.Body, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmPause = false
                        val n = state.pauseAllQueued()
                        refresh()
                        note = "Paused $n queued item(s)."
                    },
                ) { Text("Pause all", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { confirmPause = false }) { Text("Keep queue", color = c.ink) }
            },
        )
    }
}

@Composable
private fun QueueIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val c = LocalShiinaColors.current
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(icon, contentDescription = label, tint = if (enabled) c.ink2 else c.ink3)
    }
}

/**
 * P58: the effort levels this chat's current model offers, and whether the
 * provider declared them. Declared levels come from the provider's saved
 * model list via [ProviderModelFactory] kinds — Shiina stores no per-model
 * declared levels, so without a declaration the manual protocols
 * (OpenAI-compat / Responses) offer Shiina's manual levels and
 * Anthropic/Gemini offer none (never guessed).
 */
fun thinkingLevelsFor(context: android.content.Context, overrideModel: String?): Pair<List<String>, Boolean> {
    val resolved = ProviderModelFactory.resolve(context, overrideModel) ?: return emptyList<String>() to false
    return when (ProviderModelFactory.kindOf(resolved.provider)) {
        ProviderModelFactory.KIND_OPENAI_RESPONSES,
        ProviderModelFactory.KIND_OPENAI_COMPAT,
        ProviderModelFactory.KIND_NVIDIA_NIM,
        -> MANUAL_THINKING_LEVELS to false
        else -> emptyList<String>() to false
    }
}

private val MANUAL_THINKING_LEVELS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

/**
 * P53 ChatMoreMenu: the header ⋯ menu — new chat, voice records, tasks in
 * this chat, terminal, voice settings, export (only with history). Every row calls
 * the host; nothing here is decorative.
 */
@Composable
fun ChatMoreMenu(
    hasHistory: Boolean,
    onNewChat: () -> Unit,
    onVoiceHistory: () -> Unit,
    onTasksInChat: () -> Unit,
    onQueue: () -> Unit = {},
    onTerminal: () -> Unit,
    onVoiceSettings: () -> Unit,
    onExport: () -> Unit,
    onSearchInChat: () -> Unit = {},
) {
    val c = LocalShiinaColors.current
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        HeaderIcon(ShiinaIcons.MoreDots, "More") { menuOpen = true }
        DropdownMenu(
            expanded = menuOpen, onDismissRequest = { menuOpen = false },
            modifier = Modifier.clip(RoundedCornerShape(14.dp)),
        ) {
            ChatMoreMenuItem("New chat", ShiinaIcons.Pencil) { menuOpen = false; onNewChat() }
            ChatMoreMenuItem("Search in chat", ShiinaIcons.Search) { menuOpen = false; onSearchInChat() }
            ChatMoreMenuItem("Voice chat history", ShiinaIcons.Waveform) { menuOpen = false; onVoiceHistory() }
            ChatMoreMenuItem("Tasks in this chat", ShiinaIcons.List) { menuOpen = false; onTasksInChat() }
            ChatMoreMenuItem("Task queue", ShiinaIcons.Clock) { menuOpen = false; onQueue() }
            ChatMoreMenuItem("Terminal", ShiinaIcons.Terminal) { menuOpen = false; onTerminal() }
            ChatMoreMenuItem("Voice chat settings", ShiinaIcons.Gear) { menuOpen = false; onVoiceSettings() }
            if (hasHistory) {
                ChatMoreMenuItem("Export conversation", ShiinaIcons.Share) { menuOpen = false; onExport() }
            }
        }
    }
}

@Composable
private fun ChatMoreMenuItem(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = { Icon(icon, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp)) },
        onClick = onClick,
    )
}
