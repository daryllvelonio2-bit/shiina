package com.example.shiina.files

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.example.shiina.R
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.CharBuffer

/**
 * P139 terminal for [workspace] (a conversation id, or "p:<project>").
 *
 * IMP-173: the screen opens with one tab for [workspace]. A slim top bar
 * carries the workspace switcher (known on-disk workspaces plus a New tab
 * action), up to [TerminalTabs.MAX_TABS] concurrent PTY tabs, and a
 * Packages sheet. Tabs are separate [TerminalTabSession] instances keyed
 * by tab id: switching hides the previous tab but keeps its shell composed
 * (inactive tabs are laid out under the active one and never disposed), so
 * every open PTY keeps running and keeps its output. Closing a tab closes
 * only its shell. A host-supplied [shell] seeds the first tab only.
 *
 * Opening this screen opens a live shell automatically as soon as the
 * sandbox is Ready (no extra tap): output renders through a small VT100
 * screen model (cursor moves, CR overwrites, alternate screen), typing goes
 * straight to the shell from the terminal surface itself (an invisible
 * editor only drives the IME), and the Termux extra-keys bar writes control
 * bytes straight to it.
 * Leaving the screen closes the shell. While
 * the sandbox is not ready (or if opening fails)
 * this screen shows the completed-run log [SandboxPortImpl] records in the
 * workspace instead, with "Open shell" kept as the manual retry.
 */
@Composable
fun TerminalRoot(
    workspace: String,
    onBack: () -> Unit,
    port: SandboxPortImpl? = null,
    shell: com.example.shiina.core.cap.sandbox.SandboxShell? = null,
) {
    // IMP-173 multi-tab shell: tab state lives here; each tab's PTY session
    // is TerminalTabSession below, kept composed while inactive.
    val context = LocalContext.current
    val effectivePort = port ?: remember(context) { SandboxPortImpl(context.applicationContext) }
    var tabs by rememberSaveable(workspace, stateSaver = TerminalTabListSaver) {
        mutableStateOf(listOf(TerminalTab(id = 1, workspace = workspace)))
    }
    var activeTabId by rememberSaveable(workspace) { mutableIntStateOf(1) }
    var nextTabId by rememberSaveable(workspace) { mutableIntStateOf(2) }
    var showPackages by rememberSaveable(workspace) { mutableStateOf(false) }
    val knownWorkspaces by produceState<List<String>>(listOf(workspace), workspace, tabs) {
        value = withContext(Dispatchers.IO) {
            val known = TerminalTabs.knownWorkspaces(context)
            // The entry workspace only seeds the switcher while a tab for it
            // is still open: once its tab closes the user left it on purpose,
            // and re-adding it here made the switcher offer a workspace the
            // user just closed (and a "New tab" tap re-opened it silently).
            // finishWorkspaceTabs drops a finished workspace from that seed
            // so the switcher stays honest; keying on tabs re-runs this when
            // a tab closes.
            val seeded = TerminalTabs.finishWorkspaceTabs(workspace, tabs)
            ((if (seeded != null) listOf(seeded) else emptyList()) + known).distinct()
        }
    }
    val activeTab = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()

    fun openTab(newWorkspace: String) {
        val (nextTabs, nextActive, _) = TerminalTabs.openTab(tabs, newWorkspace, nextTabId, activeTabId)
        if (nextTabs == tabs && nextActive == activeTabId) return
        // Only a genuinely new tab consumes an id; switching to an existing
        // one (or a no-op at the cap) leaves the counter alone.
        if (nextTabs.any { it.workspace == newWorkspace } && nextTabs.size > tabs.size) nextTabId++
        tabs = nextTabs
        activeTabId = nextActive
    }

    fun closeTab(tab: TerminalTab) {
        val (remaining, nextActive) = TerminalTabs.closeTab(tabs, tab.id, activeTabId)
        if (remaining == tabs) return
        tabs = remaining
        if (nextActive != null) activeTabId = nextActive
    }

    val c = LocalShiinaColors.current
    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
        TerminalTabBar(
            tabs = tabs,
            activeTabId = activeTabId,
            knownWorkspaces = knownWorkspaces,
            onSelect = { activeTabId = it },
            onOpenWorkspace = ::openTab,
            onCloseTab = ::closeTab,
            onPackages = { showPackages = true },
            onBack = onBack,
            onNewTab = {
                if (TerminalTabs.canAdd(tabs.size)) openTab(workspace)
            },
        )
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            tabs.forEach { tab ->
                key(tab.id) {
                    val isActive = tab.id == activeTabId
                    Box(
                        modifier = Modifier.fillMaxSize()
                            .then(
                                if (isActive) Modifier
                                else Modifier.graphicsLayer(alpha = 0f)
                                    .pointerInput(tab.id) { /* hidden tab: no touches */ },
                            ),
                    ) {
                        TerminalTabSession(
                            workspace = tab.workspace,
                            effectivePort = effectivePort,
                            // A host-supplied shell only ever seeds the tab created
                            // for this screen's own workspace; after a process-death
                            // restore the first tab keeps its id, so the workspace
                            // check is what stops a restored tab borrowing it.
                            hostShell = if (tab.id == 1 && tab.workspace == workspace) shell else null,
                            active = isActive,
                        )
                    }
                }
            }
        }
    }
    if (showPackages && activeTab != null) {
        TerminalPackagesSheet(
            port = effectivePort,
            workspace = activeTab.workspace,
            onDismiss = { showPackages = false },
        )
    }
}

@Composable
private fun TerminalTabBar(
    tabs: List<TerminalTab>,
    activeTabId: Int,
    knownWorkspaces: List<String>,
    onSelect: (Int) -> Unit,
    onOpenWorkspace: (String) -> Unit,
    onCloseTab: (TerminalTab) -> Unit,
    onPackages: () -> Unit,
    onBack: () -> Unit,
    onNewTab: () -> Unit,
) {
    val c = LocalShiinaColors.current
    var switcherOpen by remember { mutableStateOf(false) }
    val active = tabs.firstOrNull { it.id == activeTabId } ?: tabs.firstOrNull()
    Column(modifier = Modifier.fillMaxWidth().background(c.surface)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp, vertical = 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier.size(36.dp).clickable(onClick = onBack),
                contentAlignment = Alignment.Center,
            ) {
                Text("‹", style = ShiinaType.Title, color = c.ink)
            }
            Spacer(Modifier.width(2.dp))
            Box(modifier = Modifier.weight(0.4f)) {
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { switcherOpen = true }
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        active?.let { TerminalTabs.tabLabel(it.workspace) } ?: "Terminal",
                        style = ShiinaType.Value, color = c.ink,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                    )
                    Text("▾", style = ShiinaType.Caption, color = c.ink3)
                }
                androidx.compose.material3.DropdownMenu(
                    expanded = switcherOpen,
                    onDismissRequest = { switcherOpen = false },
                ) {
                    knownWorkspaces.forEach { ws ->
                        val tab = tabs.firstOrNull { it.workspace == ws }
                        // A workspace whose tab is already open just switches to
                        // it; it is never opened twice. At the cap, a closed
                        // workspace stays listed but disabled (honest label)
                        // instead of looking tappable and silently doing nothing.
                        val atCap = tab == null && !TerminalTabs.canAdd(tabs.size)
                        androidx.compose.material3.DropdownMenuItem(
                            text = {
                                Text(
                                    TerminalTabs.tabLabel(ws) +
                                        if (tab != null && tab.id == activeTabId) "  •" else "",
                                )
                            },
                            enabled = !atCap,
                            onClick = {
                                switcherOpen = false
                                if (tab != null) onSelect(tab.id) else onOpenWorkspace(ws)
                            },
                        )
                    }
                }
            }
            Text(
                "Packages",
                style = ShiinaType.Label, color = c.accent,
                modifier = Modifier.clickable(onClick = onPackages)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
            Text(
                "New tab",
                style = ShiinaType.Label,
                color = if (TerminalTabs.canAdd(tabs.size)) c.accent else c.ink3,
                modifier = Modifier.clickable(enabled = TerminalTabs.canAdd(tabs.size), onClick = onNewTab)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 8.dp, vertical = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            tabs.forEach { tab ->
                val isActive = tab.id == activeTabId
                Row(
                    modifier = Modifier
                        .background(
                            if (isActive) c.accent else c.fill,
                            androidx.compose.foundation.shape.RoundedCornerShape(999.dp),
                        )
                        .clickable { onSelect(tab.id) }
                        .padding(horizontal = 10.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        TerminalTabs.tabLabel(tab.workspace),
                        style = ShiinaType.Caption.copy(color = if (isActive) c.onAccent else c.ink2),
                        maxLines = 1,
                    )
                    if (tabs.size > 1) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "×",
                            style = ShiinaType.Caption.copy(color = if (isActive) c.onAccent else c.ink3),
                            modifier = Modifier.clickable { onCloseTab(tab) }
                                .padding(horizontal = 2.dp),
                        )
                    }
                }
            }
        }
        if (!TerminalTabs.canAdd(tabs.size)) {
            Text(
                "Up to ${TerminalTabs.MAX_TABS} terminal tabs at once.",
                style = ShiinaType.Caption, color = c.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
            )
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.hair))
    }
}

/**
 * One tab's live session: the pre-existing single-shell terminal body,
 * keyed on its own workspace so tabs never share emulators, input lines or
 * input queues. Host-supplied shells ([hostShell]) seed tab 1 only.
 */
@Composable
private fun TerminalTabSession(
    workspace: String,
    effectivePort: SandboxPortImpl,
    hostShell: com.example.shiina.core.cap.sandbox.SandboxShell?,
    active: Boolean,
) {
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // Size the shell to the visible surface: Body is 15.5sp monospace
    // (~0.62em advance), so a fixed 80-col shell soft-wrapped on a narrow
    // phone and broke every full-screen CLI's borders.
    // IMP-087: per-tab font step for A-/A+ (0 = ShiinaType.Body default;
    // clamped -3..+4 by terminalFontScaleForStep). Drives termTextStyle
    // below, hence cellWidthPx/cellHeightPx, measuredCols/Rows, the
    // emulator resize and the PTY winsize (tput cols tracks it).
    var fontScaleStep by remember(workspace) { mutableIntStateOf(0) }
    val config = LocalConfiguration.current
    val fontScale = terminalFontScaleForStep(fontScaleStep)
    val shellCols = (((config.screenWidthDp - 24) / (15.5f * config.fontScale * fontScale * 0.65f)).toInt()).coerceIn(32, 120)
    // Fallback only (replaced by the measured surface on first layout):
    // full height minus the extra-keys bar (80dp) and surface padding
    // (24dp), at Body's 22sp rendered line pitch.
    val shellRows = (((config.screenHeightDp - 104f) / (22f * config.fontScale * fontScale)).toInt()).coerceIn(12, 60)
    // IMP-173: the port is the root's shared instance (passed in); this tab
    // never creates a second one.
    // Poll while the first-run rootfs install is still in flight (started in
    // the background at app start) so this screen flips to Ready on its own
    // instead of freezing on the snapshot taken when it was opened. Broken
    // polls too: opened before that install started, this screen would
    // otherwise keep the stale Broken snapshot after the install succeeds.
    val status by produceState(initialValue = effectivePort.status(), workspace, effectivePort) {
        while (value is com.example.shiina.core.cap.sandbox.SandboxStatus.NotInstalled ||
            value is com.example.shiina.core.cap.sandbox.SandboxStatus.Installing ||
            value is com.example.shiina.core.cap.sandbox.SandboxStatus.Broken
        ) {
            delay(1_000)
            value = effectivePort.status()
        }
    }
    val supported = status is com.example.shiina.core.cap.sandbox.SandboxStatus.Ready
    val logText by produceState("", workspace + System.identityHashCode(effectivePort)) {
        value = withContext(Dispatchers.IO) { effectivePort.terminalLog(workspace) }
    }
    var ctrlArmed by remember(workspace) { mutableStateOf(false) }
    var altArmed by remember(workspace) { mutableStateOf(false) }
    var shellError by remember(workspace) { mutableStateOf<String?>(null) }
    // Live shell output through the VT screen model. Written by the reader
    // effect's IO thread; snapshot state is thread-safe.
    // One emulator per workspace: a size change resizes it in place (below)
    // instead of recreating it blank while the shell keeps the old PTY size.
    val emulator = remember(workspace) { TerminalEmulator(shellCols, shellRows) }
    var termSnapshot by remember(workspace) { mutableStateOf(TermSnapshot(emptyList(), 0, 0)) }
    // Current typed line, held only by the invisible IME editor. Keystrokes
    // are streamed to the shell as they are typed (so the shell echoes them
    // in the terminal itself and readline keys work), but this field is
    // never reset per keystroke: keeping the editor state coherent lets
    // fast IME input through.
    var inputLine by remember(workspace) { mutableStateOf(TextFieldValue("")) }
    // The line last submitted with Enter. The soft keyboard can deliver one
    // final composing commit of it after the editor was cleared; the next
    // onInputChange drops exactly that delivery (see termStaleSubmitSuffix).
    var staleSubmitText by remember(workspace) { mutableStateOf("") }
    val inputFocus = remember(workspace) { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // P139: a host-supplied shell wins; otherwise a shell opens here
    // automatically once the runtime probe says Ready (openShell refuses
    // honestly until the launcher itself is wired — that refusal is shown,
    // not hidden, and "Open shell" stays as the retry).
    var liveShell by remember(workspace) { mutableStateOf(hostShell) }
    var openingShell by remember(workspace) { mutableStateOf(false) }
    var shellExitCode by remember(workspace) { mutableStateOf<Int?>(null) }
    // Auto-scroll follows new output only while the user is at (or near)
    // the bottom of the scrollback; scrolling up to read pauses it.
    var followOutput by remember(workspace) { mutableStateOf(true) }
    val termScope = rememberCoroutineScope()
    // IMP-017: snapshot publication is throttled to one per 16ms. The PTY
    // reader feeds the emulator without snapshotting (feedText) and calls
    // scheduleSnapFlush(); the deep copy in snapshot() runs only on the
    // leading edge or the trailing flush. snapFlushLock guards the
    // schedule: pending is set only after a feed completes and cleared
    // only before its snapshot, so a feed landing during a publish
    // re-schedules instead of being lost.
    val snapFlushLock = remember(workspace) { Any() }
    var snapFlushScheduled by remember(workspace) { mutableStateOf(false) }
    var snapPending by remember(workspace) { mutableStateOf(false) }
    var lastSnapPublishMs by remember(workspace) { mutableStateOf(0L) }
    fun scheduleSnapFlush() {
        val waitMs: Long
        synchronized(snapFlushLock) {
            if (snapFlushScheduled) return
            snapFlushScheduled = true
            waitMs = (lastSnapPublishMs + 16L - System.currentTimeMillis()).coerceAtLeast(0L)
        }
        termScope.launch(Dispatchers.IO) {
            if (waitMs > 0L) delay(waitMs)
            val doPublish = synchronized(snapFlushLock) {
                snapFlushScheduled = false
                val pending = snapPending
                snapPending = false
                pending
            }
            if (doPublish) {
                termSnapshot = emulator.snapshot()
                synchronized(snapFlushLock) { lastSnapPublishMs = System.currentTimeMillis() }
            }
        }
    }
    val scroll = rememberScrollState()
    val termScroll = rememberScrollState()
    // Ordered writer queue: one writer coroutine instead of a new Thread
    // per keystroke, so fast typing cannot reorder or interleave bytes.
    val inputQueue = remember(workspace) { Channel<ByteArray>(Channel.UNLIMITED) }

    // Measured cell size of the terminal surface: cols/rows are derived from
    // the space the surface actually gets (outer padding, fontScale and the
    // keyboard all shrink it), not from the estimates above. The emulator
    // and the PTY are both resized to the measured grid, so a TUI's frame
    // (sized by its own winsize query) lands cell-for-cell on this grid
    // instead of wrapping or clipping.
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    var surfaceWidthPx by remember(workspace) { mutableStateOf(0) }
    var surfaceHeightPx by remember(workspace) { mutableStateOf(0) }
    // Single source of truth for cell geometry: the grid is measured
    // from this style AND the surface is drawn with it (below), so a
    // frame's rows/columns land cell-for-cell. Measuring with the
    // trimmed style while drawing untrimmed (the old split) painted
    // rows taller than their measured pitch, pushing the frame's
    // bottom rows off the surface and wrapping right-aligned content.
    val termTextStyle = ShiinaType.Body.copy(
        fontSize = ShiinaType.Body.fontSize * fontScale,
        lineHeight = ShiinaType.Body.lineHeight * fontScale,
        fontFamily = TerminalMono,
        lineHeightStyle = LineHeightStyle(
            alignment = LineHeightStyle.Alignment.Center,
            trim = LineHeightStyle.Trim.Both,
        ),
    )
    val cellWidthPx = remember(textMeasurer, termTextStyle) {
        val twenty = textMeasurer.measure(AnnotatedString("M".repeat(20)), termTextStyle)
        if (twenty.size.width > 0) twenty.size.width / 20f else 0f
    }
    // Row pitch is the style's rendered line height (22sp for Body), NOT a
    // single glyph's measured height: with Trim.Both a one-line measure
    // returns the trimmed font height (~18sp), ~20% under the pitch a
    // multi-line frame actually renders at. Sizing rows from the trimmed
    // height over-counts them, so a full-screen frame's last rows —
    // opencode's prompt box — render below the surface and are clipped.
    val cellHeightPx = remember(textMeasurer, termTextStyle, density) {
        val lineHeight = termTextStyle.lineHeight
        if (lineHeight != TextUnit.Unspecified) {
            with(density) { lineHeight.toPx() }
        } else {
            val ten = textMeasurer.measure(AnnotatedString("M\n".repeat(9) + "M"), termTextStyle)
            if (ten.size.height > 0) ten.size.height / 10f else 0f
        }
    }
    val padPx = with(density) { 6.dp.toPx() }
    val measuredCols = terminalColsForWidth(surfaceWidthPx, cellWidthPx, padPx, shellCols)
    val measuredRows = terminalRowsForHeight(surfaceHeightPx, cellHeightPx, padPx, shellRows)
    LaunchedEffect(measuredCols, measuredRows, liveShell, active) {
        // Only the visible tab drives PTY winsize; hidden tabs keep their
        // last size until they are shown again.
        if (!active) return@LaunchedEffect
        emulator.resize(measuredCols, measuredRows)
        // Re-publish the resized grid so the measured frame replaces the
        // stale-size snapshot now, not on the next output chunk.
        termSnapshot = emulator.snapshot()
        liveShell?.resize(measuredCols, measuredRows)
    }

    fun openLiveShell() {
        if (liveShell != null || openingShell || !supported) return
        openingShell = true
        shellError = null
        termScope.launch {
            try {
                shellExitCode = null
                val opened = effectivePort.openShell(workspace, measuredCols, measuredRows)
                emulator.clear()
                termSnapshot = emulator.snapshot()
                inputLine = TextFieldValue("")
                followOutput = true
                liveShell = opened
            } catch (e: Exception) {
                shellError = e.message ?: e::class.simpleName
            } finally {
                openingShell = false
            }
        }
    }

    // Opening the terminal opens a shell: as soon as the sandbox is Ready
    // (including the flip from Installing/Broken while this screen is open),
    // attach one without waiting for a tap.
    // Auto-open waits for a real surface measurement: opening on the
    // configuration fallback sized the PTY/emulator from a guess, and a
    // full-screen TUI that reads its size once at startup (opencode)
    // then paints a frame for the wrong grid — short of the right edge,
    // with its last rows below the surface. The log surface below
    // reports its size through the same state, so this runs as soon as
    // either surface has been laid out; the live surface's own
    // measurement then drives the resize effect above.
    LaunchedEffect(supported, workspace, surfaceWidthPx, surfaceHeightPx, active) {
        // IMP-173: a hidden tab's shell opens when the tab is shown; until
        // then its surface has no real measurement to size the PTY by.
        if (active && supported && surfaceWidthPx > 0 && surfaceHeightPx > 0) openLiveShell()
    }

    LaunchedEffect(liveShell) {
        val s = liveShell ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                // Incremental decode: a read() chunk can split a multi-byte
                // UTF-8 char exactly in half (box/block glyphs fill TUI
                // frames), and decoding each chunk on its own turns both
                // halves into replacement chars, corrupting the frame.
                // The decoder carries an incomplete sequence over to the
                // next chunk instead.
                val decoder = Charsets.UTF_8.newDecoder()
                val buf = ByteArray(4096)
                val bytes = ByteBuffer.allocate(8192)
                val chars = CharBuffer.allocate(8192)
                // IMP-017: coalesce bursty output into one snapshot
                // publication per 16ms instead of recomposing per 4KB read
                // chunk. Feeding never snapshots (feedText); the deep copy
                // runs only in scheduleSnapFlush() (above) or the EOF
                // flush below.
                fun pump(endOfInput: Boolean) {
                    bytes.flip()
                    while (true) {
                        val result = decoder.decode(bytes, chars, endOfInput)
                        chars.flip()
                        val text = chars.toString()
                        chars.clear()
                        if (text.isNotEmpty()) {
                            // feedText never snapshots: a burst of chunks
                            // costs parsing only, no 1000-row deep copy.
                            emulator.feedText(text)
                            synchronized(snapFlushLock) { snapPending = true }
                            scheduleSnapFlush()
                            // Terminal queries (DA, cursor position, window
                            // size) are answered on the shell's input so
                            // TUIs that wait for them do not stall.
                            for (response in emulator.drainResponses()) {
                                inputQueue.trySend(response.toByteArray(Charsets.UTF_8))
                            }
                        }
                        if (!result.isOverflow) break
                    }
                    bytes.compact()
                }
                while (true) {
                    val n = s.output.read(buf)
                    if (n < 0) {
                        pump(endOfInput = true)
                        // EOF flush: publish the final grid so the last
                        // frame (and the failure-mode default) is shown,
                        // bypassing the throttle. Pending scheduled
                        // flushes then publish nothing (snapPending false).
                        synchronized(snapFlushLock) { snapPending = false }
                        termSnapshot = emulator.snapshot()
                        break
                    }
                    bytes.put(buf, 0, n)
                    pump(endOfInput = false)
                    // No per-read publish: pump() already scheduled the
                    // throttled (leading/trailing) flush above; publishing
                    // here recomposed on every 4KB chunk.
                }
            }.onFailure { shellError = it.message ?: it::class.simpleName }
        }
    }

    LaunchedEffect(liveShell) {
        val s = liveShell ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            for (bytes in inputQueue) {
                try {
                    s.input.write(bytes)
                    s.input.flush()
                } catch (e: Exception) {
                    shellError = e.message ?: e::class.simpleName
                    break
                }
            }
        }
    }

    // A shell that exits (`exit`, or its foreground app ends the PTY) is
    // detached here: without this, liveShell stayed non-null forever,
    // keystrokes queued into a dead writer, and the only recovery was
    // leaving and re-entering the screen. Detaching falls through to the
    // "Open shell" affordance below.
    LaunchedEffect(liveShell) {
        val s = liveShell ?: return@LaunchedEffect
        val code = runCatching { s.exited.await() }.getOrNull() ?: return@LaunchedEffect
        if (liveShell === s) {
            shellExitCode = code
            shellError = "Shell exited (code $code)."
            liveShell = null
            inputLine = TextFieldValue("")
            ctrlArmed = false
            altArmed = false
        }
    }

    // The shell belongs to this screen: closing the screen closes it, instead
    // of leaving an orphaned proot process behind.
    val currentShell by rememberUpdatedState(liveShell)
    DisposableEffect(workspace) {
        onDispose { runCatching { currentShell?.close() } }
    }

    LaunchedEffect(liveShell, active) {
        // IMP-173: only the visible tab may steal focus; a background tab
        // finishing its open must not grab focus. The soft keyboard is
        // deliberately NOT raised here (keyboard gate): opening/scrolling
        // the terminal never pops the IME — a double-tap on the surface
        // shows it (see onTerminalDoubleTap). Focus alone keeps hardware
        // keys routed to the invisible editor.
        if (active && liveShell != null) {
            withFrameNanos { }
            runCatching { inputFocus.requestFocus() }
        }
    }

    fun sendInput(bytes: ByteArray) {
        if (liveShell == null || bytes.isEmpty()) return
        inputQueue.trySend(bytes)
    }

    // Tap on the surface: focus the IME editor (typing goes to the shell)
    // WITHOUT raising the soft keyboard — the keyboard is gated to
    // double-tap (onTerminalDoubleTap below), so scrolling/reading and
    // single-tap mouse clicks never pop the IME. When the running app
    // asked for mouse reporting (?1000/?1002/?1003) forward the tap to it
    // as a click at that cell — TUIs like opencode/vim take their buttons
    // and menus from mouse events, and a plain shell never enables
    // reporting, so its taps send nothing. Long-press forwards as a
    // right click (also without raising the keyboard).
    fun onTerminalTap(offset: Offset, button: Int) {
        runCatching { inputFocus.requestFocus() }
        val snap = termSnapshot
        if (snap.mouseReport == 0 || liveShell == null) return
        val scrolledPx = if (snap.altScreen) 0f else termScroll.value.toFloat()
        val cell = terminalCellForTap(
            offset.x, offset.y + scrolledPx, padPx, cellWidthPx, cellHeightPx,
            measuredCols, measuredRows,
        ) ?: return
        val press = terminalMouseSequence(button, cell.first, cell.second, true, snap.sgrMouse, snap.urxvtMouse)
        val release = terminalMouseSequence(button, cell.first, cell.second, false, snap.sgrMouse, snap.urxvtMouse)
        sendInput(press + release)
    }

    // Double-tap on the surface: the one gesture that raises the virtual
    // keyboard (plus focusing the invisible editor so typed text streams
    // to the shell). Single taps/long-presses never show it.
    fun onTerminalDoubleTap() {
        runCatching { inputFocus.requestFocus() }
        keyboard?.show()
    }

    // Extra-key bytes: an armed Alt ESC-prefixes that one keypress.
    fun sendExtraKey(bytes: ByteArray) {
        if (altArmed) {
            altArmed = false
            sendInput(ESC_B + bytes)
        } else {
            sendInput(bytes)
        }
    }

    // Cursor keys go straight to the shell, bypassing the invisible editor;
    // mirror the same motion in the editor's selection so its positional
    // diff (insert here, DEL there) stays in step with the shell cursor
    // instead of scrambling the prompt after an arrow/Home/End key.
    fun moveEditorCursorTo(pos: Int) {
        val t = inputLine.text
        inputLine = TextFieldValue(t, TextRange(pos.coerceIn(0, t.length)))
    }

    fun sendCursorKey(kind: Char) {
        sendExtraKey(terminalCursorKey(kind, termSnapshot.appCursorKeys))
        when (kind) {
            'D' -> moveEditorCursorTo(inputLine.selection.min - 1)
            'C' -> moveEditorCursorTo(inputLine.selection.max + 1)
            'H' -> moveEditorCursorTo(0)
            // Up/Down recall history and Home/End land at a line end; the
            // shell-side cursor position is what the editor must assume.
            else -> moveEditorCursorTo(inputLine.text.length)
        }
    }

    // IMP-087: Copy puts the visible grid text on the system clipboard
    // (snapshot().lines already trimmed per row; blank interior rows kept,
    // trailing blank rows dropped). Paste reads the clipboard text and
    // streams it to the shell at the current cursor: bracketed-paste wrap
    // when the app asked for it, else verbatim with CR per newline (same
    // normalisation submit/multiline IME uses). The invisible editor is
    // NOT fed, so a later cursor move cannot resurrect pasted text as a
    // stale diff; ctrl/alt latches are consumed by the paste.
    fun copyTerminalText() {
        val text = terminalCopyText(termSnapshot.lines)
        if (text.isEmpty()) return
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        cm.setPrimaryClip(ClipData.newPlainText("Shiina terminal", text))
    }

    fun pasteTerminalText() {
        if (liveShell == null) return
        val text = terminalClipboardText(context) ?: return
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        if (normalized.isEmpty()) return
        if (termSnapshot.bracketedPaste) {
            sendInput(terminalPasteSequence(normalized.removeSuffix("\n"), enabled = true))
            if (normalized.endsWith("\n")) sendInput(byteArrayOf(13))
        } else {
            val parts = normalized.removeSuffix("\n").split('\n')
            parts.forEachIndexed { idx, part ->
                if (part.isNotEmpty()) sendInput(part.toByteArray(Charsets.UTF_8))
                if (idx < parts.lastIndex || normalized.endsWith("\n")) sendInput(byteArrayOf(13))
            }
        }
        ctrlArmed = false
        altArmed = false
    }

    fun submitLine() {
        if (liveShell == null) return
        // CR (13), not LF (10): a raw-mode TUI (opencode) reads LF as
        // Ctrl-J and puts a newline in its prompt instead of submitting,
        // while a cooked shell accepts CR too (the PTY's ICRNL maps it
        // back to NL), so CR reaches both.
        staleSubmitText = inputLine.text
        sendInput(byteArrayOf(13))
        ctrlArmed = false
        altArmed = false
        inputLine = TextFieldValue("")
    }

    // Ctrl is a latch: the next typed character is sent as its control byte
    // (Ctrl+C = 0x03). Alt is a latch: the next typed character (or extra
    // key) is ESC-prefixed. Latches disarm after that one character.
    fun sendLatched(ch: Char) {
        val hadCtrl = ctrlArmed
        val out = mutableListOf<Byte>()
        if (altArmed) out.add(ESC_B[0])
        if (hadCtrl) out.add(ctrlByte(ch)) else out.addAll(ch.toString().toByteArray(Charsets.UTF_8).toList())
        altArmed = false
        ctrlArmed = false
        sendInput(out.toByteArray())
    }

    // Diff each edit against the invisible editor's line: inserted text goes to the
    // shell as typed, deletions send DEL, and the editor keeps the full line
    // (it is only cleared on Enter, never reset per keystroke).
    fun onInputChange(new: TextFieldValue) {
        val oldText = inputLine.text
        val staleSuffix = termStaleSubmitSuffix(staleSubmitText, oldText, new.text)
        if (staleSuffix != null) {
            // The IME re-delivered the line just submitted: it is already in
            // the shell, so send nothing (or only what was typed on top of it).
            staleSubmitText = ""
            inputLine = TextFieldValue("")
            if (staleSuffix.isNotEmpty()) {
                onInputChange(TextFieldValue(staleSuffix, TextRange(staleSuffix.length)))
            }
            return
        }
        // Any other delivery means the IME did not re-send the submitted
        // line: the marker is consumed so it can never drop later typing.
        if (new.text != oldText) staleSubmitText = ""
        if (new.text.contains('\n') || new.text.contains('\r')) {
            // An IME Send/paste can arrive as one batch ("text\n", or a
            // whole multi-line paste) instead of per-keystroke edits.
            // Stream every line in order with a CR at each break: taking
            // only the part before the first break truncated every later
            // line. When the app enabled bracketed paste (?2004), wrap
            // the batch in paste markers so a raw-mode editor receives
            // it as one paste (newlines literal) instead of submitting
            // per line; a trailing break still submits after the paste.
            val normalized = new.text.replace("\r\n", "\n").replace('\r', '\n')
            val inserted = termInsertedText(oldText, normalized)
            if (termSnapshot.bracketedPaste && inserted.contains('\n')) {
                val endsWithBreak = inserted.endsWith("\n")
                sendInput(terminalPasteSequence(inserted.removeSuffix("\n"), enabled = true))
                if (endsWithBreak) sendInput(byteArrayOf(13))
                inputLine = TextFieldValue("")
                ctrlArmed = false
                altArmed = false
                return
            }
            val endsWithBreak = inserted.endsWith("\n")
            val parts = inserted.removeSuffix("\n").split('\n')
            parts.forEachIndexed { idx, part ->
                if (part.isNotEmpty()) sendInput(part.toByteArray(Charsets.UTF_8))
                if (idx < parts.lastIndex || endsWithBreak) sendInput(byteArrayOf(13))
            }
            inputLine = if (endsWithBreak || parts.isEmpty()) {
                TextFieldValue("")
            } else {
                val rest = parts.last()
                TextFieldValue(rest, TextRange(rest.length))
            }
            if (endsWithBreak) {
                ctrlArmed = false
                altArmed = false
            }
            return
        }
        if (new.text == oldText) {
            inputLine = new
            return
        }
        var prefix = 0
        while (prefix < minOf(oldText.length, new.text.length) && oldText[prefix] == new.text[prefix]) prefix++
        var suffix = 0
        while (suffix < oldText.length - prefix && suffix < new.text.length - prefix &&
            oldText[oldText.lastIndex - suffix] == new.text[new.text.lastIndex - suffix]
        ) suffix++
        val inserted = new.text.substring(prefix, new.text.length - suffix)
        if (inserted.isNotEmpty() && (ctrlArmed || altArmed)) {
            val hadCtrl = ctrlArmed
            sendLatched(inserted.first())
            val rest = inserted.drop(1)
            if (rest.isNotEmpty()) sendInput(rest.toByteArray(Charsets.UTF_8))
            val left = if (hadCtrl) "" else oldText + rest
            inputLine = TextFieldValue(left, TextRange(left.length))
            return
        }
        // One combined write: separate DEL/insert writes could interleave
        // with an extra-key tap between them and scramble the prompt text.
        // IMP-087: cursor-aware diff - after a left-arrow/HOME the shell
        // cursor sits mid-line, so a plain prefix/suffix diff (DELs from
        // the end + text at the end) corrupts the line. inputDiffBytes
        // anchors at the old editor cursor instead (see its doc).
        // inputLine below still mirrors the editor verbatim, so the next
        // edit anchors at the new cursor.
        val bytes = inputDiffBytes(oldText, new.text, inputLine.selection.min)
        if (bytes.isNotEmpty()) sendInput(bytes)
        inputLine = new
    }

    // IMP-017: memoize the annotated grid; a recomposition that does not
    // change the snapshot (or theme ink/surface) reuses the parsed spans.
    val termAnnotated = remember(termSnapshot, c.ink, c.surface) {
        buildTermAnnotated(termSnapshot, ink = c.ink, surface = c.surface)
    }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).navigationBarsPadding().imePadding(),
    ) {
        // No header (Termux-style): the terminal surface fills the screen
        // edge to edge; exit with the system back button.
        if (!supported) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(
                    when (val s = status) {
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Unsupported -> "Not supported on this device."
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Installing -> "Setting up the Linux environment…"
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Broken -> "Linux environment needs attention."
                        else -> "Linux environment is not ready yet."
                    },
                    style = ShiinaType.Body, color = c.ink,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    when (val s = status) {
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Unsupported -> s.reason
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Broken -> s.reason
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Installing ->
                            "${s.step} (${s.percent}%) — this screen updates on its own when it is ready."
                        else -> "It installs in the background on first use; this screen updates when it is ready."
                    },
                    style = ShiinaType.Caption, color = c.ink2,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Finished sandbox runs for this conversation are listed below.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
        }
        if (liveShell != null) {
            // IMP-087 compact bar: A-/A+ rescale termTextStyle (hence
            // measuredCols/Rows + PTY winsize), Copy/Paste use the system
            // clipboard, Exit detaches this tab's shell (the "Open shell"
            // row below is the re-open path). Workspace switching already
            // lives in TerminalTabBar above; the back arrow there is the
            // screen exit, this Exit only ends the shell.
            Row(
                modifier = Modifier.fillMaxWidth().background(c.surface)
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "A-",
                    style = ShiinaType.Label.copy(color = if (fontScaleStep > TERMINAL_FONT_STEP_MIN) c.accent else c.ink3),
                    modifier = Modifier.clickable(enabled = fontScaleStep > TERMINAL_FONT_STEP_MIN) {
                        fontScaleStep = (fontScaleStep - 1).coerceIn(TERMINAL_FONT_STEP_MIN, TERMINAL_FONT_STEP_MAX)
                    }.padding(horizontal = 10.dp, vertical = 6.dp),
                    maxLines = 1,
                )
                Text(
                    "A+",
                    style = ShiinaType.Label.copy(color = if (fontScaleStep < TERMINAL_FONT_STEP_MAX) c.accent else c.ink3),
                    modifier = Modifier.clickable(enabled = fontScaleStep < TERMINAL_FONT_STEP_MAX) {
                        fontScaleStep = (fontScaleStep + 1).coerceIn(TERMINAL_FONT_STEP_MIN, TERMINAL_FONT_STEP_MAX)
                    }.padding(horizontal = 10.dp, vertical = 6.dp),
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                Text(
                    "Copy",
                    style = ShiinaType.Label.copy(color = c.accent),
                    modifier = Modifier.clickable { copyTerminalText() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    maxLines = 1,
                )
                Text(
                    "Paste",
                    style = ShiinaType.Label.copy(color = c.accent),
                    modifier = Modifier.clickable { pasteTerminalText() }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    maxLines = 1,
                )
                Text(
                    "Exit",
                    style = ShiinaType.Label.copy(color = c.accent),
                    modifier = Modifier.clickable {
                        runCatching { liveShell?.close() }
                        liveShell = null
                        inputLine = TextFieldValue("")
                        ctrlArmed = false
                        altArmed = false
                    }.padding(horizontal = 10.dp, vertical = 6.dp),
                    maxLines = 1,
                )
            }
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.hair))
            // Termux-style surface: tap anywhere here to focus the input
            // editor and type straight into the shell (the shell echoes).
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Box(
                // Opaque: the glass-theme surface is translucent (0.88) and
                // lets the wallpaper wash through the cell grid.
                // Frame sized to the PTY grid (measuredCols/measuredRows)
                // and clipToBounds pins it to this surface, so neither
                // sideways nor upwards scrolling can pull the view away
                // from a full-screen TUI's frame.
                modifier = Modifier.weight(1f).fillMaxWidth().background(c.surface.copy(alpha = 1f))
                    .clipToBounds()
                    .onSizeChanged { surfaceWidthPx = it.width; surfaceHeightPx = it.height },
            ) {
                Column(
                    modifier = Modifier.fillMaxSize()
                        // Alt-screen frames are pinned to the viewport (their
                        // height is exactly the PTY rows); main-screen
                        // scrollback keeps vertical scrolling. There is no
                        // horizontal scrolling on either screen.
                        .then(
                            if (termSnapshot.altScreen) Modifier
                            else Modifier.verticalScroll(termScroll),
                        )
                        .pointerInput(
                            termSnapshot.mouseReport, termSnapshot.sgrMouse,
                            termSnapshot.urxvtMouse, measuredCols, measuredRows,
                            cellWidthPx, cellHeightPx, padPx,
                        ) {
                            detectTapGestures(
                                onTap = { offset -> onTerminalTap(offset, 0) },
                                onDoubleTap = { onTerminalDoubleTap() },
                                onLongPress = { offset -> onTerminalTap(offset, 2) },
                            )
                        }
                        .padding(6.dp)
                        // Alt-screen frames are pinned: the column's minimum
                        // height is the full PTY grid height, so the clip box
                        // below shows all of it. (A shorter minimum sized the
                        // column to the surface, and its last rows — a TUI's
                        // status line — were aligned by Text's first-baseline
                        // layout, falling below the clip bottom.)
                        .then(
                            if (termSnapshot.altScreen) {
                                Modifier.heightIn(
                                    min = with(density) {
                                        (measuredRows * cellHeightPx + padPx * 2).toDp()
                                    },
                                )
                            } else Modifier,
                        ),
                ) {
                    Text(
                        termAnnotated,
                        // No soft wrap: a wrapped line breaks the cell grid a
                        // cursor-addressed frame was drawn on (right-aligned
                        // text drops to a phantom next line). The grid is
                        // sized to fit the surface, so any overflow is
                        // clipped by the box instead of scrolling.
                        softWrap = false,
                        // Drawn with the exact style the grid was
                        // measured with (termTextStyle, above): any
                        // difference in line-height handling between
                        // measure and draw shifts every row below the
                        // first and breaks cursor-addressed frames.
                        style = termTextStyle.copy(color = c.ink),
                    )
                    shellError?.let { err ->
                        Spacer(Modifier.height(8.dp))
                        Text(err, style = ShiinaType.Caption, color = c.bad)
                    }
                }
                LaunchedEffect(termSnapshot) {
                    // A full-screen frame is pinned to the viewport; scrolling
                    // to the bottom on every repaint would hide its top.
                    // Scrollback (main screen) follows new output only while
                    // the user is at the bottom (see followOutput below):
                    // jumping on every chunk fought a user scrolling up to
                    // read earlier output.
                    if (!termSnapshot.altScreen && followOutput) {
                        termScroll.scrollTo(termScroll.maxValue)
                    }
                }
                LaunchedEffect(termScroll.maxValue) {
                    if (!termSnapshot.altScreen && followOutput) {
                        termScroll.scrollTo(termScroll.maxValue)
                    }
                }
                LaunchedEffect(termScroll) {
                    snapshotFlow { termScroll.value }
                        .collect { value ->
                            if (termScroll.isScrollInProgress) {
                                followOutput = value >= termScroll.maxValue - 2
                            }
                        }
                }
                // Invisible IME editor: typing goes straight to the terminal
                // surface (the shell echoes there); this field only drives the
                // soft keyboard and hardware keys, it draws nothing.
                BasicTextField(
                    value = inputLine,
                    onValueChange = { onInputChange(it) },
                    modifier = Modifier.align(Alignment.TopStart).size(32.dp)
                        .focusRequester(inputFocus)
                        // No auto-show on focus: the keyboard gate raises
                        // the IME only on surface double-tap (above).
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            // Physical Ctrl+letter (hardware keyboards):
                            // send the control byte instead of letting the
                            // letter reach the editor as plain text.
                            val androidKeyCode = event.nativeKeyEvent.keyCode
                            if (event.nativeKeyEvent.isCtrlPressed &&
                                androidKeyCode in android.view.KeyEvent.KEYCODE_A..android.view.KeyEvent.KEYCODE_Z
                            ) {
                                val letter = ('A'.code + androidKeyCode - android.view.KeyEvent.KEYCODE_A).toChar()
                                val bytes = mutableListOf<Byte>()
                                if (altArmed) bytes.add(27)
                                bytes.add(ctrlByte(letter))
                                altArmed = false
                                ctrlArmed = false
                                sendInput(bytes.toByteArray())
                                if (letter == 'C' || letter == 'U') inputLine = TextFieldValue("")
                                return@onPreviewKeyEvent true
                            }
                            when (event.key) {
                                Key.Backspace -> {
                                    if (inputLine.text.isEmpty()) {
                                        sendInput(byteArrayOf(127)); true
                                    } else {
                                        false
                                    }
                                }
                                Key.Delete -> {
                                    sendExtraKey(byteArrayOf(27, '['.code.toByte(), '3'.code.toByte(), '~'.code.toByte()))
                                    val sel = inputLine.selection
                                    if (sel.collapsed && sel.start < inputLine.text.length) {
                                        val t = inputLine.text.removeRange(sel.start, sel.start + 1)
                                        inputLine = TextFieldValue(t, TextRange(sel.start))
                                    }
                                    true
                                }
                                Key.Enter, Key.NumPadEnter -> {
                                    submitLine(); true
                                }
                                Key.Tab -> {
                                    sendExtraKey(byteArrayOf(9))
                                    moveEditorCursorTo(inputLine.text.length)
                                    true
                                }
                                Key.Escape -> {
                                    sendExtraKey(ESC_B); true
                                }
                                Key.DirectionUp -> { sendCursorKey('A'); true }
                                Key.DirectionDown -> { sendCursorKey('B'); true }
                                Key.DirectionLeft -> { sendCursorKey('D'); true }
                                Key.DirectionRight -> { sendCursorKey('C'); true }
                                Key.MoveHome -> { sendCursorKey('H'); true }
                                Key.MoveEnd -> { sendCursorKey('F'); true }
                                Key.PageUp -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '5'.code.toByte(), '~'.code.toByte()))
                                    moveEditorCursorTo(inputLine.text.length)
                                    true
                                }
                                Key.PageDown -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '6'.code.toByte(), '~'.code.toByte()))
                                    moveEditorCursorTo(inputLine.text.length)
                                    true
                                }
                                Key.F1 -> { sendExtraKey(terminalFunctionKeySequence(1)); true }
                                Key.F2 -> { sendExtraKey(terminalFunctionKeySequence(2)); true }
                                Key.F3 -> { sendExtraKey(terminalFunctionKeySequence(3)); true }
                                Key.F4 -> { sendExtraKey(terminalFunctionKeySequence(4)); true }
                                Key.F5 -> { sendExtraKey(terminalFunctionKeySequence(5)); true }
                                Key.F6 -> { sendExtraKey(terminalFunctionKeySequence(6)); true }
                                Key.F7 -> { sendExtraKey(terminalFunctionKeySequence(7)); true }
                                Key.F8 -> { sendExtraKey(terminalFunctionKeySequence(8)); true }
                                Key.F9 -> { sendExtraKey(terminalFunctionKeySequence(9)); true }
                                Key.F10 -> { sendExtraKey(terminalFunctionKeySequence(10)); true }
                                Key.F11 -> { sendExtraKey(terminalFunctionKeySequence(11)); true }
                                Key.F12 -> { sendExtraKey(terminalFunctionKeySequence(12)); true }
                                else -> false
                            }
                        },
                    textStyle = ShiinaType.Body.copy(
                        fontFamily = FontFamily.Monospace,
                        color = Color.Transparent,
                    ),
                    cursorBrush = SolidColor(Color.Transparent),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        keyboardType = KeyboardType.Text,
                        // Shell commands and paths must reach the shell
                        // verbatim; autocorrect rewrites them in transit.
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(onSend = { submitLine() }),
                )
            }
            // IMP-087: balanced 2x8 (was 7 vs 8; \|/~/Ctrl+C added, / and - dropped - both on the IME keyboard).
            // Termux extra-keys bar: two rows of equal-width rectangular
            // keys. CTRL/ALT are latches (inverted while armed); every
            // other key sends its terminal sequence immediately. The fixed
            // bottom clearance keeps the keys clear of the gesture bar:
            // the session root already applies navigationBarsPadding +
            // imePadding, so the bar sits directly above the gesture
            // area / keyboard with no fixed clearance band.
            Column(modifier = Modifier.fillMaxWidth().background(c.surface)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    ExtraKey("ESC", Modifier.weight(1f)) { sendExtraKey(byteArrayOf(27)) }
                    ExtraKey("|", Modifier.weight(1f)) { sendExtraKey(byteArrayOf('|'.code.toByte())) }
                    ExtraKey("~", Modifier.weight(1f)) { sendExtraKey(byteArrayOf('~'.code.toByte())) }
                    ExtraKey("HOME", Modifier.weight(1f)) { sendCursorKey('H') }
                    ExtraKey("↑", Modifier.weight(1f)) { sendCursorKey('A') }
                    ExtraKey("END", Modifier.weight(1f)) { sendCursorKey('F') }
                    ExtraKey("PGUP", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '5'.code.toByte(), '~'.code.toByte()))
                        moveEditorCursorTo(inputLine.text.length)
                    }
                    ExtraKey("TAB", Modifier.weight(1f)) { sendExtraKey(byteArrayOf(9)) }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    ExtraKey("CTRL", Modifier.weight(1f), armed = ctrlArmed) { ctrlArmed = !ctrlArmed }
                    ExtraKey("ALT", Modifier.weight(1f), armed = altArmed) { altArmed = !altArmed }
                    ExtraKey("ENTER", Modifier.weight(1f)) { submitLine() }
                    ExtraKey("Ctrl+C", Modifier.weight(1f)) {
                        sendInput(byteArrayOf(3))
                        inputLine = TextFieldValue("")
                        ctrlArmed = false
                        altArmed = false
                    }
                    ExtraKey("←", Modifier.weight(1f)) { sendCursorKey('D') }
                    ExtraKey("↓", Modifier.weight(1f)) { sendCursorKey('B') }
                    ExtraKey("→", Modifier.weight(1f)) { sendCursorKey('C') }
                    ExtraKey("PGDN", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '6'.code.toByte(), '~'.code.toByte()))
                        moveEditorCursorTo(inputLine.text.length)
                    }
                }
            }
            }
        } else {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .background(c.surface)
                    .onSizeChanged { surfaceWidthPx = it.width; surfaceHeightPx = it.height }
                    .verticalScroll(scroll)
                    // Tap the log surface to open the shell, same as "Open shell".
                    .clickable(enabled = supported && !openingShell) { openLiveShell() }
                    .padding(6.dp),
            ) {
                if (logText.isEmpty()) {
                    Text(
                        "No output yet.",
                        style = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace, color = c.ink3),
                    )
                } else {
                    Text(
                        logText,
                        style = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace, color = c.ink),
                    )
                }
                shellError?.let { err ->
                    Spacer(Modifier.height(8.dp))
                    Text(err, style = ShiinaType.Caption, color = c.bad)
                }
            }
            LaunchedEffect(logText) {
                scroll.scrollTo(scroll.maxValue)
            }
            if (supported) {
                Row(
                    // Same height as the live terminal's extra-keys bar, so
                    // the pre-shell log surface measures as tall as the
                    // live surface and the shell opens at the live grid.
                    modifier = Modifier.heightIn(min = TERM_BOTTOM_BAR_HEIGHT).fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        when {
                            openingShell -> "Opening shell…"
                            shellExitCode != null -> "Shell exited (code $shellExitCode). Open a new shell here; finished runs from chat still appear above."
                            else -> "No live shell is attached. Run a command from chat and its finished output appears above, or open one here."
                        },
                        style = ShiinaType.Caption, color = c.ink2,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "Open shell",
                        style = ShiinaType.Label, color = c.accent,
                        modifier = Modifier.clickable(enabled = !openingShell) { openLiveShell() }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

private val ESC_B = byteArrayOf(27)

/**
 * Terminal monospace font. The platform's [FontFamily.Monospace] (Droid Sans
 * Mono) carries no box-drawing (U+2500–257F), block-element (U+2580–259F),
 * arrow or shape glyphs, so every full-screen TUI — opencode's entire frame
 * of ─│┌┐ borders — fell back to a proportional font: glyph advances no
 * longer matched the measured cell, shifting text and leaving gaps at the
 * sides, and glyphs missing from the fallbacks drew as empty tofu boxes.
 * Bundled JetBrains Mono (SIL OFL 1.1, see res/raw/jetbrainsmono_ofl.txt)
 * covers all of these ranges at one fixed advance, so the drawn rows land
 * cell-for-cell on the measured grid.
 */
private val TerminalMono = FontFamily(
    Font(R.font.jetbrainsmono_regular, FontWeight.Normal, FontStyle.Normal),
    Font(R.font.jetbrainsmono_bold, FontWeight.Bold),
    Font(R.font.jetbrainsmono_italic, FontWeight.Normal, FontStyle.Italic),
    Font(R.font.jetbrainsmono_bolditalic, FontWeight.Bold, FontStyle.Italic),
)

/**
 * Height of the terminal's bottom bar: two 40dp extra-key rows plus 20dp
 * clearance. The pre-shell log branch gives its bottom row this same
 * height, so the surface measured before the shell opens is exactly as
 * tall as the live surface it then fills. With the shorter log bar the
 * shell opened ~2 rows taller than the live surface, and a full-screen
 * TUI's last rows (opencode's status line) painted below the surface
 * and clipped — the grid the shell opens at must be the live grid.
 */
private val TERM_BOTTOM_BAR_HEIGHT = 100.dp

/** Per-cell rendition from SGR: ARGB colours (null = theme default) plus text attributes. */
internal data class TermCellStyle(
    val fg: Int? = null,
    val bg: Int? = null,
    val bold: Boolean = false,
    val dim: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val blink: Boolean = false,
    val reverse: Boolean = false,
    val strike: Boolean = false,
    val invisible: Boolean = false,
)

/**
 * One terminal cell. [ch] is the text to draw ("" for the second half of a
 * wide char, which occupies a column but draws nothing itself; combining
 * marks are folded into the base cell's [ch]). [width] is 2 for a wide
 * char's first cell, 0 for its continuation, else 1.
 */
internal data class TermCell(
    val ch: String,
    val style: TermCellStyle = TermCellStyle(),
    val width: Int = 1,
)

private val ANSI_NORMAL = intArrayOf(
    0xFF000000.toInt(), 0xFFAA0000.toInt(), 0xFF00AA00.toInt(), 0xFFAA5500.toInt(),
    0xFF0000AA.toInt(), 0xFFAA00AA.toInt(), 0xFF00AAAA.toInt(), 0xFFAAAAAA.toInt(),
)
private val ANSI_BRIGHT = intArrayOf(
    0xFF555555.toInt(), 0xFFFF5555.toInt(), 0xFF55FF55.toInt(), 0xFFFFFF55.toInt(),
    0xFF5555FF.toInt(), 0xFFFF55FF.toInt(), 0xFF55FFFF.toInt(), 0xFFFFFFFF.toInt(),
)

private fun argb(r: Int, g: Int, b: Int): Int =
    0xFF000000.toInt() or ((r.coerceIn(0, 255)) shl 16) or ((g.coerceIn(0, 255)) shl 8) or b.coerceIn(0, 255)

/** xterm 16-colour palette entry (normal or bright) as ARGB. */
internal fun ansi16Color(index: Int, bright: Boolean): Int {
    val i = index.coerceIn(0, 7)
    return if (bright) ANSI_BRIGHT[i] else ANSI_NORMAL[i]
}

/** xterm 256-colour palette entry (16 base + 6x6x6 cube + 24 greys) as ARGB. */
internal fun ansi256Color(index: Int): Int {
    val i = index.coerceIn(0, 255)
    return when {
        i < 8 -> ANSI_NORMAL[i]
        i < 16 -> ANSI_BRIGHT[i - 8]
        i < 232 -> {
            val levels = intArrayOf(0, 95, 135, 175, 215, 255)
            val n = i - 16
            argb(levels[n / 36], levels[(n / 6) % 6], levels[n % 6])
        }
        else -> {
            val v = 8 + 10 * (i - 232)
            argb(v, v, v)
        }
    }
}

/** Display width of a code point: 0 combining/zero-width, 2 wide (CJK, emoji), else 1. */
internal fun terminalCharWidth(cp: Int): Int {
    if (cp == 0 || cp < 32 || cp in 0x7F..0x9F) return 0
    val combining = cp in 0x0300..0x036F || cp in 0x0483..0x0489 || cp in 0x0591..0x05BD ||
        cp in 0x0610..0x061A || cp in 0x064B..0x065F || cp == 0x0670 || cp in 0x06D6..0x06ED ||
        cp == 0x0711 || cp in 0x0730..0x074A || cp in 0x07A6..0x07B0 || cp in 0x07EB..0x07F3 ||
        cp in 0x0816..0x082D || cp in 0x0859..0x085B || cp in 0x08D4..0x0902 ||
        cp in 0x093A..0x0957 || cp in 0x0962..0x0963 || cp in 0x1AB0..0x1AFF ||
        cp in 0x1DC0..0x1DFF || cp in 0x20D0..0x20FF || cp in 0xFE00..0xFE0F ||
        cp in 0xFE20..0xFE2F || cp in 0x200B..0x200F || cp in 0x202A..0x202E ||
        cp in 0x2060..0x2064
    if (combining) return 0
    val wide = cp in 0x1100..0x115F || cp in 0x2329..0x232A || cp in 0x2E80..0x303E ||
        cp in 0x3041..0x33FF || cp in 0x3400..0x4DBF || cp in 0x4E00..0x9FFF ||
        cp in 0xA000..0xA4CF || cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF ||
        cp in 0xFE10..0xFE19 || cp in 0xFE30..0xFE6F || cp in 0xFF00..0xFF60 ||
        cp in 0xFFE0..0xFFE6 || cp in 0x1F300..0x1F64F || cp in 0x1F680..0x1F6FF ||
        cp in 0x1F900..0x1F9FF || cp in 0x1FA70..0x1FAFF || cp in 0x20000..0x2FFFD ||
        cp in 0x30000..0x3FFFD
    return if (wide) 2 else 1
}

/** Bytes for a cursor key ([kind] in A/B/C/D/H/F), honouring application-cursor mode (?1). */
internal fun terminalCursorKey(kind: Char, appCursorKeys: Boolean): ByteArray {
    val seq = when {
        appCursorKeys -> when (kind) {
            'A' -> "\u001BOA"
            'B' -> "\u001BOB"
            'C' -> "\u001BOC"
            'D' -> "\u001BOD"
            'H' -> "\u001BOH"
            'F' -> "\u001BOF"
            else -> "\u001B[A"
        }
        else -> "\u001B[" + kind
    }
    return seq.toByteArray(Charsets.UTF_8)
}

/** Bytes for function key [n] (1..12) in xterm encoding. */
internal fun terminalFunctionKeySequence(n: Int): ByteArray = when (n) {
    1 -> "\u001BOP"
    2 -> "\u001BOQ"
    3 -> "\u001BOR"
    4 -> "\u001BOS"
    5 -> "\u001B[15~"
    6 -> "\u001B[17~"
    7 -> "\u001B[18~"
    8 -> "\u001B[19~"
    9 -> "\u001B[20~"
    10 -> "\u001B[21~"
    11 -> "\u001B[23~"
    12 -> "\u001B[24~"
    else -> ""
}.toByteArray(Charsets.UTF_8)

/** [text] wrapped in bracketed-paste markers when [enabled], else verbatim. */
internal fun terminalPasteSequence(text: String, enabled: Boolean): ByteArray {
    if (!enabled) return text.toByteArray(Charsets.UTF_8)
    val safe = text.replace("\u001B[201~", "")
    return ("\u001B[200~$safe\u001B[201~").toByteArray(Charsets.UTF_8)
}

/**
 * Extra text an IME delivery [newText] carries on top of the line just
 * submitted as [submitted], when the delivery is the stale re-commit of that
 * line ([submitted], or [submitted] + a newline, or [submitted] + more
 * typing). Null when the delivery is unrelated, or when nothing was
 * submitted: then it must be streamed to the shell as normal input.
 */
internal fun termStaleSubmitSuffix(submitted: String, oldText: String, newText: String): String? {
    if (submitted.isEmpty() || oldText.isNotEmpty()) return null
    val base = newText.removeSuffix("\n").removeSuffix("\r")
    if (!base.startsWith(submitted)) return null
    return base.substring(submitted.length)
}

/** Text inserted going from editor content [oldText] to [newText] (prefix/suffix diff). */
internal fun termInsertedText(oldText: String, newText: String): String {
    var prefix = 0
    while (prefix < minOf(oldText.length, newText.length) && oldText[prefix] == newText[prefix]) prefix++
    var suffix = 0
    while (suffix < oldText.length - prefix && suffix < newText.length - prefix &&
        oldText[oldText.lastIndex - suffix] == newText[newText.lastIndex - suffix]
    ) suffix++
    return if (prefix + suffix >= newText.length) "" else newText.substring(prefix, newText.length - suffix)
}

/** Immutable display snapshot: trimmed lines, per-cell styles, plus the cursor cell to highlight. */
internal data class TermSnapshot(
    val lines: List<String>,
    val cursorRow: Int,
    val cursorCol: Int,
    val altScreen: Boolean = false,
    /** Mouse reporting the app requested: 0 off, 1 (?1000), 2 (?1002), 3 (?1003). */
    val mouseReport: Int = 0,
    /** SGR mouse encoding (?1006) instead of the legacy byte encoding. */
    val sgrMouse: Boolean = false,
    /** URXVT mouse encoding (?1015); only used when SGR is off. */
    val urxvtMouse: Boolean = false,
    /** Per-cell text/styles aligned with [lines]; empty for a hand-built snapshot. */
    val cells: List<List<TermCell>> = emptyList(),
    /** Cursor visibility (?25); hidden cursors (vim, TUIs) draw no block. */
    val cursorVisible: Boolean = true,
    /** Application cursor keys (?1): arrows/Home/End encode as ESC O x. */
    val appCursorKeys: Boolean = false,
    /** Bracketed paste (?2004): pasted batches are wrapped in paste markers. */
    val bracketedPaste: Boolean = false,
) {
    val isEmpty: Boolean get() = lines.all { it.isBlank() }
}

/** Snapshot -> annotated text with SGR colours/attributes and the terminal cursor drawn inverted. */
private fun buildTermAnnotated(snap: TermSnapshot, ink: Color, surface: Color): AnnotatedString =
    buildAnnotatedString {
        fun styleFor(cell: TermCell, isCursor: Boolean): SpanStyle {
            val fgBase = cell.style.fg?.let { Color(it) } ?: ink
            val bgBase = cell.style.bg?.let { Color(it) } ?: surface
            var fg = if (cell.style.reverse) bgBase else fgBase
            var bg = if (cell.style.reverse) fgBase else bgBase
            if (cell.style.invisible) fg = bg
            if (cell.style.dim) fg = fg.copy(alpha = fg.alpha * 0.55f)
            var hasBg = cell.style.bg != null || cell.style.reverse
            if (isCursor) {
                val tmp = fg
                fg = bg
                bg = tmp
                hasBg = true
            }
            var decoration = TextDecoration.None
            if (cell.style.underline) decoration += TextDecoration.Underline
            if (cell.style.strike) decoration += TextDecoration.LineThrough
            return SpanStyle(
                color = fg,
                background = if (hasBg) bg else Color.Unspecified,
                fontWeight = if (cell.style.bold) FontWeight.Bold else FontWeight.Normal,
                fontStyle = if (cell.style.italic) FontStyle.Italic else FontStyle.Normal,
                textDecoration = decoration,
            )
        }
        if (snap.cells.isEmpty()) {
            // Hand-built snapshot (no cells): plain text plus the cursor cell.
            snap.lines.forEachIndexed { row, line ->
                if (row > 0) append('\n')
                if (snap.cursorVisible && row == snap.cursorRow) {
                    val col = snap.cursorCol.coerceIn(0, line.length)
                    append(line.substring(0, col))
                    withStyle(SpanStyle(background = ink, color = surface)) {
                        append(if (col < line.length) line[col].toString() else " ")
                    }
                    if (col < line.length) append(line.substring(col + 1))
                } else {
                    append(line)
                }
            }
            return@buildAnnotatedString
        }
        snap.lines.forEachIndexed { row, _ ->
            if (row > 0) append('\n')
            val rowCells = snap.cells.getOrElse(row) { emptyList() }
            var cursorIndex = if (snap.cursorVisible && row == snap.cursorRow) snap.cursorCol else -1
            if (cursorIndex > 0 && cursorIndex < rowCells.size && rowCells[cursorIndex].width == 0) {
                cursorIndex--
            }
            var runText = StringBuilder()
            var runStyle: SpanStyle? = null
            fun flushRun() {
                val s = runStyle
                if (s != null && runText.isNotEmpty()) {
                    withStyle(s) { append(runText.toString()) }
                    runText = StringBuilder()
                }
            }
            rowCells.forEachIndexed { idx, cell ->
                val style = styleFor(cell, idx == cursorIndex)
                if (runStyle != null && style != runStyle) flushRun()
                runStyle = style
                runText.append(cell.ch)
            }
            flushRun()
            if (snap.cursorVisible && row == snap.cursorRow && snap.cursorCol >= rowCells.size) {
                val gap = (snap.cursorCol - rowCells.size).coerceAtLeast(0)
                if (gap > 0) append(" ".repeat(gap))
                withStyle(SpanStyle(background = ink, color = surface)) { append(" ") }
            }
        }
    }

/**
 * VT100/xterm screen model for the live shell.
 *
 * Plain-text rendering (strip escapes, CR -> newline) mangles every
 * full-screen CLI: CR overwrites, cursor-addressed frames and
 * alternate-screen TUIs (opencode, vim, progress bars) collapse into
 * concatenated garbage. This model keeps a per-cell grid with a cursor,
 * handles the common CSI moves/erase/insert/delete ops, SGR colours and
 * attributes (16/256/RGB, bold/dim/italic/underline/blink/reverse/strike/
 * invisible, colon and semicolon extended forms), scroll regions
 * (DECSTBM), insert mode, autowrap (?7), cursor visibility (?25),
 * application cursor keys (?1), bracketed paste (?2004), wide and
 * combining characters, OSC/DCS strings, the DEC graphics charset and
 * the alternate screen (?1049/?47). Terminal queries (primary/secondary
 * DA, cursor position, window size in cells) are queued in
 * [pendingResponses] for the reader to write back to the shell. Parser
 * state persists across chunks, so escape sequences split over reads
 * still parse.
 */
internal class TerminalEmulator(private var cols: Int, private var rows: Int) {
    private var lines = mutableListOf(mutableListOf<TermCell>())
    private var mainLines: MutableList<MutableList<TermCell>>? = null
    private var mainCursorRow = 0
    private var mainCursorCol = 0
    private var altScreen = false
    // Requested mouse reporting (?1000/?1002/?1003 + ?1006/?1015 encodings).
    // Only tracked so surface taps can be forwarded as mouse events to apps
    // that asked for them; the sequences themselves are built by
    // terminalMouseSequence, never parsed here.
    private var mouseReport = 0
    private var sgrMouse = false
    private var urxvtMouse = false
    private var cursorRow = 0
    private var cursorCol = 0
    private var savedRow = 0
    private var savedCol = 0
    private var savedStyle = TermCellStyle()
    private var savedDecGraphics = false
    private var savedPendingWrap = false
    private var decGraphics = false
    private var currentStyle = TermCellStyle()
    private var cursorVisible = true
    private var autoWrap = true
    private var insertMode = false
    private var appCursorKeys = false
    private var bracketedPaste = false
    private var scrollTop = 0
    private var scrollBottom = (rows - 1).coerceAtLeast(0)
    private var regionSet = false
    private var lastPrintedCodePoint = -1
    private var lastPrintedText = ""
    private val pendingResponses = mutableListOf<String>()
    // DECAWM deferred wrap: set after writing the last column; the cursor
    // stays in that cell until the next printable char actually wraps.
    private var pendingWrap = false

    private enum class Parse { Normal, Esc, Csi, Osc, OscEsc, Str, StrEsc, Charset }

    private var parse = Parse.Normal
    private val csiParams = StringBuilder()

    @Synchronized
    fun feed(text: String): TermSnapshot {
        feedText(text)
        return snapshot()
    }

    /**
     * Parse [text] into the grid without snapshotting. The reader loop
     * feeds per decode step and must not pay the full-grid deep copy in
     * [snapshot] per chunk (IMP-017); tests and one-shot callers use
     * [feed], which adds the snapshot back.
     */
    @Synchronized
    fun feedText(text: String) {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                stepCodePoint(text.codePointAt(i))
                i += 2
            } else {
                step(ch)
                i++
            }
        }
    }

    /** Responses to terminal queries seen since the last drain, in order. */
    @Synchronized
    fun drainResponses(): List<String> {
        val out = pendingResponses.toList()
        pendingResponses.clear()
        return out
    }

    /** Blank the screen and rendition (a fresh shell attaches to a clean grid). */
    @Synchronized
    fun clear() {
        reset()
    }

    /**
     * Resize the grid in place. Main-screen scrollback survives; a
     * full-screen TUI repaints itself in the new size when the PTY resize
     * delivers SIGWINCH, so its buffer is trimmed/padded to the new height.
     */
    @Synchronized
    fun resize(newCols: Int, newRows: Int) {
        if (newCols == cols && newRows == rows) return
        pendingWrap = false
        cols = newCols.coerceAtLeast(1)
        rows = newRows.coerceAtLeast(1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
        if (!regionSet) {
            scrollTop = 0
            scrollBottom = rows - 1
        } else {
            scrollTop = scrollTop.coerceIn(0, rows - 1)
            scrollBottom = scrollBottom.coerceIn(scrollTop, rows - 1)
        }
        if (altScreen) {
            cursorRow = cursorRow.coerceIn(0, rows - 1)
            while (lines.size > rows) lines.removeAt(lines.lastIndex)
            while (lines.size < rows) lines.add(newRow())
        }
    }

    @Synchronized
    fun snapshot(): TermSnapshot {
        if (lines.isEmpty()) lines.add(newRow())
        val renderedCells = lines.map { row ->
            // Trailing default blanks are trimmed (a prompt line's tail is
            // not part of the text), but a blank carrying a background or
            // any attribute is content (status lines, progress bars).
            val end = row.indexOfLast { cell ->
                cell.ch.isNotEmpty() && !(cell.width == 1 && cell.ch == " " && cell.style == TermCellStyle())
            } + 1
            row.subList(0, end.coerceIn(0, row.size)).toList()
        }.toMutableList()
        val renderedLines = renderedCells.map { row -> row.joinToString("") { it.ch } }.toMutableList()
        while (renderedLines.size <= cursorRow) {
            renderedLines.add("")
            renderedCells.add(emptyList())
        }
        var end = renderedLines.size
        fun defaultBlankRow(r: Int): Boolean =
            renderedCells[r].all { it.width == 1 && it.ch == " " && it.style == TermCellStyle() }
        while (end > cursorRow + 1 && defaultBlankRow(end - 1)) end--
        return TermSnapshot(
            renderedLines.subList(0, end).toList(),
            cursorRow,
            cursorCol.coerceIn(0, cols - 1),
            altScreen,
            mouseReport,
            sgrMouse,
            urxvtMouse,
            renderedCells.subList(0, end).toList(),
            cursorVisible,
            appCursorKeys,
            bracketedPaste,
        )
    }

    private fun newRow(): MutableList<TermCell> = mutableListOf()

    private fun erasedStyle(): TermCellStyle {
        val bg = if (currentStyle.reverse) currentStyle.fg ?: currentStyle.bg else currentStyle.bg
        return if (bg != null) TermCellStyle(bg = bg) else TermCellStyle()
    }

    private fun blankCell(): TermCell = TermCell(" ", erasedStyle(), 1)

    private fun step(ch: Char) {
        when (parse) {
            Parse.Normal -> normal(ch)
            Parse.Esc -> esc(ch)
            Parse.Csi -> {
                if (ch in '@'..'~') {
                    csi(ch)
                    parse = Parse.Normal
                } else {
                    csiParams.append(ch)
                }
            }
            Parse.Osc -> when (ch) {
                '\u0007' -> parse = Parse.Normal
                '\u001B' -> parse = Parse.OscEsc
                else -> Unit
            }
            Parse.OscEsc, Parse.StrEsc -> parse = Parse.Normal
            Parse.Str -> if (ch == '\u001B') parse = Parse.StrEsc
            Parse.Charset -> {
                decGraphics = ch == '0'
                parse = Parse.Normal
            }
        }
    }

    private fun stepCodePoint(cp: Int) {
        if (parse != Parse.Normal) return
        if (cp < 128) {
            normal(cp.toChar())
        } else {
            putCodePoint(cp, String(Character.toChars(cp)))
        }
    }

    private fun normal(ch: Char) {
        when {
            ch == '\u001B' -> parse = Parse.Esc
            ch == '\r' -> {
                cursorCol = 0
                pendingWrap = false
            }
            ch == '\n' || ch == '\u000B' || ch == '\u000C' -> lineFeed()
            ch == '\u0008' -> {
                cursorCol = maxOf(0, cursorCol - 1)
                pendingWrap = false
            }
            ch == '\t' -> {
                pendingWrap = false
                cursorCol = minOf(cols - 1, ((cursorCol / 8) + 1) * 8)
            }
            ch < ' ' || ch == '\u007F' -> Unit
            else -> putChar(if (decGraphics) decGraphicsChar(ch) else ch)
        }
    }

    private fun esc(ch: Char) {
        // An escape sequence cancels a deferred wrap: the next printable
        // char is placed by the sequence's cursor result, not by wrapping.
        pendingWrap = false
        when (ch) {
            '[' -> {
                csiParams.clear()
                parse = Parse.Csi
            }
            ']' -> parse = Parse.Osc
            '(', ')', '*', '+' -> parse = Parse.Charset
            'P', 'X', '^', '_' -> parse = Parse.Str
            'c' -> {
                reset()
                parse = Parse.Normal
            }
            'M' -> {
                reverseIndex()
                parse = Parse.Normal
            }
            'D' -> {
                lineFeed()
                parse = Parse.Normal
            }
            'E' -> {
                cursorCol = 0
                lineFeed()
                parse = Parse.Normal
            }
            '7' -> {
                saveCursor()
                parse = Parse.Normal
            }
            '8' -> {
                restoreCursor()
                parse = Parse.Normal
            }
            else -> parse = Parse.Normal
        }
    }

    private fun csi(final: Char) {
        val raw = csiParams.toString()
        val isPrivate = raw.firstOrNull() == '?'
        val publicRaw = raw.trimStart('?', '>', '=', '!')
        val parts = publicRaw.split(';').map { part ->
            part.filter { it.isDigit() }.toIntOrNull() ?: 0
        }
        fun p(index: Int, def: Int): Int {
            val v = parts.getOrNull(index) ?: 0
            return if (v <= 0) def else v
        }
        // Cursor-addressing sequences cancel a deferred wrap (they place the
        // cursor explicitly); SGR/erase leave it armed so the next printable
        // char still wraps from the last column.
        if (final in "ABCDEFfGHdearsu`Z") pendingWrap = false
        when (final) {
            'A' -> cursorRow = maxOf(0, cursorRow - p(0, 1))
            'B', 'e' -> cursorRow += p(0, 1)
            'C', 'a' -> cursorCol = minOf(cols, cursorCol + p(0, 1))
            'D' -> cursorCol = maxOf(0, cursorCol - p(0, 1))
            'E' -> {
                cursorRow += p(0, 1)
                cursorCol = 0
            }
            'F' -> {
                cursorRow = maxOf(0, cursorRow - p(0, 1))
                cursorCol = 0
            }
            'G', '`' -> cursorCol = (p(0, 1) - 1).coerceIn(0, cols - 1)
            'H', 'f' -> {
                cursorRow = (p(0, 1) - 1).coerceAtLeast(0)
                cursorCol = (p(1, 1) - 1).coerceIn(0, cols - 1)
            }
            'd' -> cursorRow = (p(0, 1) - 1).coerceAtLeast(0)
            'J' -> eraseDisplay(p(0, 0))
            'K' -> eraseLine(p(0, 0))
            'X' -> eraseChars(p(0, 1))
            'P' -> deleteChars(p(0, 1))
            '@' -> insertBlanks(p(0, 1))
            'L' -> insertLines(p(0, 1))
            'M' -> deleteLines(p(0, 1))
            'S' -> scrollUp(p(0, 1))
            'T' -> if (parts.size <= 1) scrollDown(p(0, 1))
            'b' -> repeatLast(p(0, 1))
            'r' -> if (!isPrivate) setScrollRegion(parts, publicRaw.isNotBlank())
            's' -> saveCursor()
            'u' -> restoreCursor()
            'h' -> modes(parts, isPrivate, enable = true)
            'l' -> modes(parts, isPrivate, enable = false)
            'm' -> if (!isPrivate) applySgr(raw)
            'c' -> pendingResponses.add(
                if (raw.startsWith(">")) "\u001B[>0;277;0c" else "\u001B[?62;22c"
            )
            'n' -> when (p(0, 0)) {
                5 -> pendingResponses.add("\u001B[0n")
                6 -> pendingResponses.add("\u001B[${cursorRow + 1};${cursorCol + 1}R")
                else -> Unit
            }
            't' -> if (parts.firstOrNull() == 14 || parts.firstOrNull() == 18) {
                pendingResponses.add("\u001B[8;$rows;${cols}t")
            }
            'Z' -> repeat(p(0, 1)) {
                cursorCol = if (cursorCol <= 0) 0 else (((cursorCol - 1) / 8) * 8)
            }
            else -> Unit
        }
        if (altScreen) cursorRow = cursorRow.coerceIn(0, rows - 1)
        ensureRow(cursorRow)
    }

    private fun modes(parts: List<Int>, isPrivate: Boolean, enable: Boolean) {
        if (!isPrivate) {
            // Insert mode (IRM, CSI 4h/l) is the one non-private mode tracked.
            if (parts.contains(4)) insertMode = enable
            return
        }
        if (parts.any { it == 1049 || it == 47 || it == 1047 }) setAltScreen(enable)
        // Mouse reporting: 1000 click, 1002 button-event, 1003 any-event;
        // 1006 SGR and 1015 URXVT select the encoding. Each mode is its own
        // bit (apps enable encoding and tracking in either order), and
        // taps are only forwarded while a tracking level is on.
        for (mode in parts) {
            when (mode) {
                1048 -> if (enable) saveCursor() else restoreCursor()
                1000 -> mouseReport = if (enable) 1 else if (mouseReport == 1) 0 else mouseReport
                1002 -> mouseReport = if (enable) 2 else if (mouseReport == 2) 0 else mouseReport
                1003 -> mouseReport = if (enable) 3 else if (mouseReport == 3) 0 else mouseReport
                1006 -> sgrMouse = enable
                1015 -> urxvtMouse = enable
                25 -> cursorVisible = enable
                7 -> {
                    autoWrap = enable
                    if (!enable) pendingWrap = false
                }
                1 -> appCursorKeys = enable
                2004 -> bracketedPaste = enable
            }
        }
    }

    private fun applySgrCode(code: Int) {
        val st = currentStyle
        currentStyle = when (code) {
            0 -> TermCellStyle()
            1 -> st.copy(bold = true)
            2 -> st.copy(dim = true)
            3 -> st.copy(italic = true)
            4 -> st.copy(underline = true)
            5, 6 -> st.copy(blink = true)
            7 -> st.copy(reverse = true)
            8 -> st.copy(invisible = true)
            9 -> st.copy(strike = true)
            21 -> st.copy(bold = false)
            22 -> st.copy(bold = false, dim = false)
            23 -> st.copy(italic = false)
            24 -> st.copy(underline = false)
            25 -> st.copy(blink = false)
            27 -> st.copy(reverse = false)
            28 -> st.copy(invisible = false)
            29 -> st.copy(strike = false)
            in 30..37 -> st.copy(fg = ansi16Color(code - 30, bright = false))
            39 -> st.copy(fg = null)
            in 40..47 -> st.copy(bg = ansi16Color(code - 40, bright = false))
            49 -> st.copy(bg = null)
            in 90..97 -> st.copy(fg = ansi16Color(code - 90, bright = true))
            in 100..107 -> st.copy(bg = ansi16Color(code - 100, bright = true))
            else -> st
        }
    }

    private fun extendedSgrColor(mode: Int, values: List<Int>): Int? = when (mode) {
        5 -> values.firstOrNull()?.let { ansi256Color(it) }
        2 -> if (values.size >= 3) argb(values[0], values[1], values[2]) else null
        else -> null
    }

    private fun applyExtended(fg: Boolean?, color: Int?) {
        if (color == null) return
        currentStyle = when (fg) {
            true -> currentStyle.copy(fg = color)
            false -> currentStyle.copy(bg = color)
            null -> currentStyle // underline colour (58): accepted, not rendered
        }
    }

    private fun applySgr(raw: String) {
        if (raw.isEmpty()) {
            currentStyle = TermCellStyle()
            return
        }
        val tokens = raw.split(';')
        var i = 0
        while (i < tokens.size) {
            val token = tokens[i].trim()
            if (token.contains(':')) {
                val sub = token.split(':').map { it.toIntOrNull() ?: 0 }
                when (sub.firstOrNull() ?: 0) {
                    38, 48, 58 -> {
                        val mode = sub.getOrNull(1) ?: 0
                        val values = when {
                            mode == 2 && sub.size >= 6 -> sub.drop(3)
                            mode == 2 -> sub.drop(2)
                            else -> sub.drop(2)
                        }
                        applyExtended(
                            fg = when (sub[0]) {
                                38 -> true
                                48 -> false
                                else -> null
                            },
                            color = extendedSgrColor(mode, values),
                        )
                    }
                    4 -> currentStyle = currentStyle.copy(underline = true)
                    else -> applySgrCode(sub.firstOrNull() ?: 0)
                }
                i++
                continue
            }
            val code = token.toIntOrNull() ?: 0
            when (code) {
                38, 48, 58 -> {
                    val mode = tokens.getOrNull(i + 1)?.trim()?.filter { it.isDigit() }?.toIntOrNull()
                    val nums = tokens.drop(i + 2).take(3).map { it.trim().filter { c -> c.isDigit() }.toIntOrNull() ?: 0 }
                    applyExtended(
                        fg = when (code) {
                            38 -> true
                            48 -> false
                            else -> null
                        },
                        color = if (mode != null) extendedSgrColor(mode, nums) else null,
                    )
                    i += when (mode) {
                        5 -> 3
                        2 -> 5
                        else -> 1
                    }
                    continue
                }
                else -> applySgrCode(code)
            }
            i++
        }
    }

    private fun putChar(ch: Char) {
        putCodePoint(ch.code, ch.toString())
    }

    private fun putCodePoint(cp: Int, text: String) {
        val width = terminalCharWidth(cp)
        if (width == 0) {
            appendCombining(text)
            return
        }
        // Deferred wrap: a full-width TUI line ends exactly at the last
        // column; wrapping eagerly here made the following CR/LF or cursor
        // move start one line too low, shifting the rest of the frame and
        // splicing prompt text into neighbouring lines. Wrap only when the
        // next printable char actually arrives. With autowrap off there is
        // no wrap: the next char overwrites the last cell.
        if (pendingWrap) {
            pendingWrap = false
            if (autoWrap) {
                cursorCol = 0
                lineFeed()
            } else {
                cursorCol = cols - 1
            }
        }
        if (cursorCol >= cols) {
            cursorCol = 0
            lineFeed()
        }
        // A wide char that cannot straddle the right edge wraps whole
        // (autowrap) or is dropped to a blank (no autowrap).
        if (width == 2 && cursorCol >= cols - 1) {
            if (autoWrap) {
                setCellAt(cursorCol, blankCell())
                cursorCol = 0
                lineFeed()
            } else {
                setCellAt(cursorCol, blankCell())
                cursorCol = cols - 1
                return
            }
        }
        ensureRow(cursorRow)
        if (insertMode) insertShift(width)
        setCellAt(cursorCol, TermCell(text, currentStyle, width))
        if (width == 2) setCellAt(cursorCol + 1, TermCell("", currentStyle, 0))
        lastPrintedCodePoint = cp
        lastPrintedText = text
        val next = cursorCol + width
        if (next >= cols) {
            if (autoWrap) pendingWrap = true
            cursorCol = cols - 1
        } else {
            cursorCol = next
        }
    }

    private fun appendCombining(text: String) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        var idx = if (pendingWrap) cursorCol else cursorCol - 1
        if (idx >= line.size) idx = line.lastIndex
        while (idx >= 0 && line[idx].width == 0) idx--
        if (idx >= 0 && idx < line.size) {
            val base = line[idx]
            if (base.ch.isNotBlank()) line[idx] = base.copy(ch = base.ch + text)
        }
    }

    private fun repeatLast(count: Int) {
        if (lastPrintedCodePoint < 0) return
        repeat(count.coerceIn(0, 1000)) { putCodePoint(lastPrintedCodePoint, lastPrintedText) }
    }

    private fun setCellAt(col: Int, cell: TermCell) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        while (line.size <= col) line.add(blankCell())
        // Overwriting either half of a wide char blanks the other half, so
        // no orphan continuation or stale wide glyph survives.
        val existing = line[col]
        if (existing.width == 2 && col + 1 < line.size && line[col + 1].width == 0) {
            line[col + 1] = blankCell()
        }
        if (existing.width == 0 && col > 0 && line[col - 1].width == 2) {
            line[col - 1] = blankCell()
        }
        line[col] = cell
    }

    private fun insertShift(width: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        while (line.size < cursorCol) line.add(blankCell())
        repeat(width) { line.add(cursorCol, blankCell()) }
        fixWidePairs(line)
        while (line.size > cols) line.removeAt(line.lastIndex)
        if (line.isNotEmpty() && line.lastIndex == cols - 1 && line[line.lastIndex].width == 2) {
            line[line.lastIndex] = blankCell()
        }
    }

    private fun fixWidePairs(line: MutableList<TermCell>) {
        val fixed = mutableListOf<TermCell>()
        var i = 0
        while (i < line.size) {
            val cell = line[i]
            when {
                cell.width == 0 -> {
                    fixed.add(blankCell())
                    i++
                }
                cell.width == 2 -> {
                    fixed.add(cell)
                    if (i + 1 < line.size && line[i + 1].width == 0 && line[i + 1].ch.isEmpty()) {
                        fixed.add(line[i + 1])
                        i += 2
                    } else {
                        fixed.add(TermCell("", cell.style, 0))
                        i++
                    }
                }
                else -> {
                    fixed.add(cell)
                    i++
                }
            }
        }
        line.clear()
        line.addAll(fixed)
    }

    private fun blankRange(line: MutableList<TermCell>, from: Int, toInclusive: Int) {
        var f = from.coerceAtLeast(0)
        var t = toInclusive.coerceAtMost(line.lastIndex)
        if (line.isEmpty() || f > t) return
        if (f > 0 && line[f].width == 0) f--
        if (t < line.lastIndex && line[t].width == 2) t++
        for (idx in f..t) line[idx] = blankCell()
    }

    private fun setScrollRegion(parts: List<Int>, hasParams: Boolean) {
        if (!hasParams) {
            resetScrollRegion()
            return
        }
        fun part(index: Int, def: Int): Int {
            val v = parts.getOrNull(index) ?: 0
            return if (v <= 0) def else v
        }
        val top = part(0, 1)
        val bottom = part(1, rows)
        if (top < bottom && top in 1..rows && bottom in 1..rows) {
            scrollTop = top - 1
            scrollBottom = bottom - 1
            regionSet = true
            cursorRow = scrollTop
            cursorCol = 0
        } else {
            resetScrollRegion()
        }
        ensureRow(cursorRow)
    }

    private fun resetScrollRegion() {
        scrollTop = 0
        scrollBottom = (rows - 1).coerceAtLeast(0)
        regionSet = false
    }

    private fun scrollUpRegion(count: Int) {
        if (scrollBottom < scrollTop) return
        ensureRow(scrollBottom)
        repeat(count.coerceAtLeast(0)) {
            if (lines.size > scrollTop) lines.removeAt(scrollTop)
            lines.add(scrollBottom.coerceAtMost(lines.size), newRow())
        }
    }

    private fun scrollDownRegion(count: Int) {
        if (scrollBottom < scrollTop) return
        ensureRow(scrollBottom)
        repeat(count.coerceAtLeast(0)) {
            if (lines.size > scrollBottom) lines.removeAt(scrollBottom)
            lines.add(scrollTop.coerceAtMost(lines.size), newRow())
        }
    }

    private fun lineFeed() {
        pendingWrap = false
        if (cursorCol >= cols) cursorCol = cols - 1
        if (regionSet && cursorRow == scrollBottom) {
            scrollUpRegion(1)
        } else if (altScreen && cursorRow >= rows - 1) {
            lines.removeAt(0)
            lines.add(newRow())
        } else {
            cursorRow++
            ensureRow(cursorRow)
        }
    }

    private fun reverseIndex() {
        if (regionSet && cursorRow == scrollTop) {
            scrollDownRegion(1)
        } else if (altScreen && cursorRow == 0) {
            lines.add(0, newRow())
            lines.removeAt(lines.lastIndex)
        } else {
            cursorRow = maxOf(0, cursorRow - 1)
        }
    }

    private fun ensureRow(row: Int) {
        while (lines.size <= row) lines.add(newRow())
        if (altScreen) {
            while (lines.size < rows) lines.add(newRow())
        } else if (lines.size > 1000) {
            val excess = lines.size - 1000
            repeat(excess) { lines.removeAt(0) }
            cursorRow = maxOf(0, cursorRow - excess)
            if (regionSet) {
                scrollTop = maxOf(0, scrollTop - excess)
                scrollBottom = maxOf(scrollTop, scrollBottom - excess)
            }
        }
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseLine(0)
                for (r in cursorRow + 1 until lines.size) {
                    val row = lines[r]
                    for (i in row.indices) row[i] = blankCell()
                }
            }
            1 -> {
                for (r in 0 until cursorRow) {
                    val row = lines[r]
                    for (i in row.indices) row[i] = blankCell()
                }
                eraseLine(1)
            }
            2 -> {
                // ED 2 clears the display but does not move the cursor
                // (TUIs home the cursor themselves when they want it home;
                // moving it here corrupts the next frame). Erased cells
                // keep the current background (bce) instead of vanishing.
                for (row in lines) for (i in row.indices) row[i] = blankCell()
            }
            else -> Unit // ED 3: scrollback only; the visible screen is unchanged
        }
    }

    private fun clearAll() {
        lines = mutableListOf(newRow())
        if (altScreen) while (lines.size < rows) lines.add(newRow())
        cursorRow = 0
        cursorCol = 0
    }

    private fun eraseLine(mode: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        when (mode) {
            0 -> blankRange(line, cursorCol, line.lastIndex)
            1 -> blankRange(line, 0, minOf(cursorCol, line.lastIndex))
            else -> blankRange(line, 0, line.lastIndex)
        }
    }

    private fun eraseChars(count: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        while (line.size < cursorCol + count) line.add(blankCell())
        blankRange(line, cursorCol, cursorCol + count - 1)
    }

    private fun deleteChars(count: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        var remaining = count.coerceAtLeast(0)
        while (remaining > 0 && cursorCol < line.size) {
            line.removeAt(cursorCol)
            remaining--
        }
        fixWidePairs(line)
    }

    private fun insertBlanks(count: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        while (line.size < cursorCol) line.add(blankCell())
        repeat(count.coerceAtLeast(0)) { line.add(cursorCol, blankCell()) }
        fixWidePairs(line)
    }

    private fun insertLines(count: Int) {
        ensureRow(cursorRow)
        if ((altScreen || regionSet) && cursorRow in scrollTop..scrollBottom) {
            repeat(count.coerceAtLeast(0)) {
                lines.add(cursorRow, newRow())
                // The former bottom row shifted one past scrollBottom.
                lines.removeAt((scrollBottom + 1).coerceAtMost(lines.lastIndex))
            }
        } else {
            repeat(count.coerceAtLeast(0)) { lines.add(cursorRow, newRow()) }
            if (altScreen) while (lines.size > rows) lines.removeAt(lines.lastIndex)
        }
    }

    private fun deleteLines(count: Int) {
        ensureRow(cursorRow)
        if ((altScreen || regionSet) && cursorRow in scrollTop..scrollBottom) {
            repeat(count.coerceAtLeast(0)) {
                if (cursorRow < lines.size) lines.removeAt(cursorRow)
                lines.add(scrollBottom.coerceAtMost(lines.size), newRow())
            }
        } else {
            repeat(count.coerceAtLeast(0)) {
                if (cursorRow < lines.size) lines.removeAt(cursorRow)
                if (altScreen) lines.add(newRow())
            }
        }
    }

    private fun scrollUp(count: Int) {
        if (altScreen || regionSet) {
            scrollUpRegion(count)
        } else {
            repeat(count.coerceAtLeast(0)) {
                if (lines.isNotEmpty()) lines.removeAt(0)
                lines.add(newRow())
            }
        }
        ensureRow(cursorRow)
    }

    private fun scrollDown(count: Int) {
        if (altScreen || regionSet) {
            scrollDownRegion(count)
        } else {
            repeat(count.coerceAtLeast(0)) {
                lines.add(0, newRow())
                if (altScreen) lines.removeAt(lines.lastIndex)
            }
        }
        cursorRow += count.coerceAtLeast(0)
        if (regionSet) cursorRow = cursorRow.coerceIn(0, scrollBottom)
        else if (altScreen) cursorRow = cursorRow.coerceIn(0, rows - 1)
        ensureRow(cursorRow)
    }

    private fun saveCursor() {
        savedRow = cursorRow
        savedCol = cursorCol
        savedStyle = currentStyle
        savedDecGraphics = decGraphics
        savedPendingWrap = pendingWrap
    }

    private fun restoreCursor() {
        cursorRow = savedRow
        cursorCol = savedCol
        currentStyle = savedStyle
        decGraphics = savedDecGraphics
        pendingWrap = savedPendingWrap
        ensureRow(cursorRow)
    }

    private fun setAltScreen(on: Boolean) {
        if (on == altScreen) return
        pendingWrap = false
        if (on) {
            mainLines = lines
            mainCursorRow = cursorRow
            mainCursorCol = cursorCol
            altScreen = true
            lines = MutableList(rows) { newRow() }
            cursorRow = 0
            cursorCol = 0
        } else {
            altScreen = false
            val saved = mainLines
            if (saved != null) {
                lines = saved
                cursorRow = mainCursorRow
                cursorCol = mainCursorCol
                mainLines = null
            }
        }
    }

    private fun reset() {
        lines = mutableListOf(newRow())
        mainLines = null
        altScreen = false
        cursorRow = 0
        cursorCol = 0
        savedRow = 0
        savedCol = 0
        savedStyle = TermCellStyle()
        savedDecGraphics = false
        savedPendingWrap = false
        decGraphics = false
        pendingWrap = false
        mouseReport = 0
        sgrMouse = false
        urxvtMouse = false
        currentStyle = TermCellStyle()
        cursorVisible = true
        autoWrap = true
        insertMode = false
        appCursorKeys = false
        bracketedPaste = false
        resetScrollRegion()
        lastPrintedCodePoint = -1
        lastPrintedText = ""
        pendingResponses.clear()
    }

    private fun decGraphicsChar(ch: Char): Char = when (ch) {
        'j' -> '┘'
        'k' -> '┐'
        'l' -> '┌'
        'm' -> '└'
        'n' -> '┼'
        'q' -> '─'
        't' -> '├'
        'u' -> '┤'
        'v' -> '┴'
        'w' -> '┬'
        'x' -> '│'
        'a' -> '▒'
        else -> ch
    }
}


/** One Termux-style extra key: equal-width rectangle, hairline border, centred label; armed latches render inverted. */
@Composable
private fun ExtraKey(label: String, modifier: Modifier = Modifier, armed: Boolean = false, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Box(
        modifier = modifier.height(36.dp)
            .background(if (armed) c.ink else c.fill)
            .border(0.5.dp, c.hair)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = ShiinaType.Label.copy(color = if (armed) c.surface else c.ink2),
            maxLines = 1,
        )
    }
}

/**
 * 1-based terminal cell under a surface tap at ([offsetX], [offsetY]) px
 * (already including any scroll offset the caller added), given the
 * surface padding and measured cell size. Clamped into the grid; null
 * until the surface/cells have been measured.
 */
internal fun terminalCellForTap(
    offsetX: Float,
    offsetY: Float,
    padPx: Float,
    cellWidthPx: Float,
    cellHeightPx: Float,
    cols: Int,
    rows: Int,
): Pair<Int, Int>? {
    if (cellWidthPx <= 0f || cellHeightPx <= 0f || cols <= 0 || rows <= 0) return null
    val col = (((offsetX - padPx) / cellWidthPx).toInt()).coerceIn(0, cols - 1) + 1
    val row = (((offsetY - padPx) / cellHeightPx).toInt()).coerceIn(0, rows - 1) + 1
    return col to row
}

/**
 * Mouse-event bytes for a tap at 1-based ([col], [row]): [button] 0 left,
 * 1 middle, 2 right. SGR (?1006) ends the press with M and the release
 * with m; URXVT (?1015) uses button 3 for releases; legacy encoding
 * carries button/coords as bytes offset by 32 (clamped to its 223 range).
 */
internal fun terminalMouseSequence(
    button: Int,
    col: Int,
    row: Int,
    pressed: Boolean,
    sgr: Boolean,
    urxvt: Boolean,
): ByteArray {
    val c = col.coerceAtLeast(1)
    val r = row.coerceAtLeast(1)
    return when {
        sgr -> "\u001B[<$button;$c;$r${if (pressed) "M" else "m"}".toByteArray(Charsets.UTF_8)
        urxvt -> "\u001B[${if (pressed) button else 3};$c;${r}M".toByteArray(Charsets.UTF_8)
        else -> byteArrayOf(
            27, '['.code.toByte(), 'M'.code.toByte(),
            ((if (pressed) button else 3) + 32).coerceIn(32, 255).toByte(),
            (c + 32).coerceIn(32, 255).toByte(),
            (r + 32).coerceIn(32, 255).toByte(),
        )
    }
}

/**
 * Grid columns that fit a surface of [surfaceWidthPx] with [padPx] padding
 * on both sides at [cellWidthPx] per cell, minus one spare column (cell
 * sizes round down, so an exact fit overflows by a few pixels and clips
 * the right edge). [fallback] is used before the surface is measured.
 */
internal fun terminalColsForWidth(surfaceWidthPx: Int, cellWidthPx: Float, padPx: Float, fallback: Int): Int =
    if (surfaceWidthPx > 0 && cellWidthPx > 0f) {
        ((surfaceWidthPx - padPx * 2) / cellWidthPx).toInt().coerceIn(32, 200)
    } else {
        fallback
    }

/**
 * Grid rows that fit a surface of [surfaceHeightPx]: see
 * [terminalColsForWidth]. [cellHeightPx] must be the rendered line pitch,
 * or the frame's last rows render below the surface and are clipped.
 */
internal fun terminalRowsForHeight(surfaceHeightPx: Int, cellHeightPx: Float, padPx: Float, fallback: Int): Int =
    if (surfaceHeightPx > 0 && cellHeightPx > 0f) {
        ((surfaceHeightPx - padPx * 2) / cellHeightPx).toInt().coerceIn(8, 200)
    } else {
        fallback
    }

// IMP-087 font steps: 0 is ShiinaType.Body; each step multiplies the
// font size (and line height) by 1.125 (~12.5%), clamped to -3..+4 so
// cells stay measurable and cols/rows stay sane on narrow phones.
internal const val TERMINAL_FONT_STEP_MIN = -3
internal const val TERMINAL_FONT_STEP_MAX = 4

/** Font multiplier for a clamped [step] (see [TERMINAL_FONT_STEP_MIN]). */
internal fun terminalFontScaleForStep(step: Int): Float {
    var scale = 1f
    val n = step.coerceIn(TERMINAL_FONT_STEP_MIN, TERMINAL_FONT_STEP_MAX)
    if (n > 0) repeat(n) { scale *= 1.125f } else repeat(-n) { scale /= 1.125f }
    return scale
}

/**
 * Clipboard text for Copy: the snapshot's trimmed lines joined with
 * newlines (trailing blank rows dropped, interior blanks kept). Empty
 * when the grid is blank - the caller writes nothing then.
 */
internal fun terminalCopyText(lines: List<String>): String {
    var end = lines.size
    while (end > 0 && lines[end - 1].isBlank()) end--
    if (end == 0) return ""
    return lines.subList(0, end).joinToString("\n")
}

/** Live clipboard text for Paste, or null when empty/unreadable (no paste then). */
internal fun terminalClipboardText(context: Context): String? {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
    val clip = cm.primaryClip ?: return null
    if (clip.itemCount == 0) return null
    val item = clip.getItemAt(0) ?: return null
    val text = runCatching { item.coerceToText(context)?.toString() }.getOrNull()
    return text?.takeIf { it.isNotEmpty() }
}

/**
 * Bytes to stream for an editor change [oldText] -> [newText], where the
 * shell cursor sits at [cursorPos] in [oldText] (the editor selection
 * before the change, mirrored by sendCursorKey): the changed span is
 * deleted and the inserted text typed at the edit position.
 *
 * IMP-087 mid-line fix: a pure prefix/suffix diff assumes the shell
 * cursor at the end of its line (DELs from the end + append). After a
 * left-arrow/HOME the cursor sits mid-line, so that assumption
 * scrambles the prompt. Two cases, by where the span sits vs cursor:
 *  - span ends at/before the cursor (append, backspace-at-end, replace
 *    ending at the cursor): walk left to the span end if needed, DEL
 *    (127) the span, type the insert - the legacy stream, byte-identical
 *    for the end-of-line cases the unit tests pin.
 *  - span starts after the cursor or straddles it (insert/delete/
 *    replace ahead of a mid-line cursor): walk to the span start
 *    (ESC[D / ESC[C), forward-delete the span (ESC[3~, the Delete-key
 *    sequence this file already sends), type the insert. The suffix
 *    after the span shifts under the insert untouched - no re-type,
 *    and the shell cursor lands right after the insert, matching the
 *    editor cursor. (DEL+retype-suffix cannot work here: DEL deletes
 *    before the cursor, so the stale suffix copy is unreachable.)
 */
internal fun inputDiffBytes(oldText: String, newText: String, cursorPos: Int = oldText.length): ByteArray {
    if (oldText == newText) return ByteArray(0)
    val cursor = cursorPos.coerceIn(0, oldText.length)
    var prefix = 0
    while (prefix < minOf(oldText.length, newText.length) && oldText[prefix] == newText[prefix]) prefix++
    var suffix = 0
    while (suffix < oldText.length - prefix && suffix < newText.length - prefix &&
        oldText[oldText.lastIndex - suffix] == newText[newText.lastIndex - suffix]
    ) suffix++
    val deleted = oldText.length - prefix - suffix
    val inserted = newText.substring(prefix, newText.length - suffix)
    val insertedBytes = inserted.toByteArray(Charsets.UTF_8)
    val spanEnd = prefix + deleted
    if (cursor >= spanEnd) {
        if (deleted == 0 && cursor == spanEnd) return insertedBytes
        val out = mutableListOf<Byte>()
        repeat(cursor - spanEnd) { out.add(27); out.add('['.code.toByte()); out.add('D'.code.toByte()) }
        repeat(deleted) { out.add(127) }
        out.addAll(insertedBytes.toList())
        return out.toByteArray()
    }
    val out = mutableListOf<Byte>()
    if (cursor > prefix) {
        repeat(cursor - prefix) { out.add(27); out.add('['.code.toByte()); out.add('D'.code.toByte()) }
    } else if (cursor < prefix) {
        repeat(prefix - cursor) { out.add(27); out.add('['.code.toByte()); out.add('C'.code.toByte()) }
    }
    repeat(deleted) {
        out.add(27); out.add('['.code.toByte()); out.add('3'.code.toByte()); out.add('~'.code.toByte())
    }
    out.addAll(insertedBytes.toList())
    return out.toByteArray()
}

/** Ctrl+letter -> control byte (Ctrl+C = 0x03, Ctrl+[ = Esc, Ctrl+? = DEL). */
private fun ctrlByte(first: Char): Byte {
    val code = when {
        first.isLetter() -> (first.uppercaseChar().code - 'A'.code + 1)
        first == '[' -> 27
        first == '\\' -> 28
        first == ']' -> 29
        first == '^' -> 30
        first == '_' -> 31
        first == '?' -> 127
        else -> 3
    }
    return code.toByte()
}
