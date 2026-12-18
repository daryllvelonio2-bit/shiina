package com.example.shiina.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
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
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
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
    val c = LocalShiinaColors.current
    val context = LocalContext.current
    // Size the shell to the visible surface: Body is 15.5sp monospace
    // (~0.62em advance), so a fixed 80-col shell soft-wrapped on a narrow
    // phone and broke every full-screen CLI's borders.
    val config = LocalConfiguration.current
    val shellCols = (((config.screenWidthDp - 24) / (15.5f * config.fontScale * 0.65f)).toInt()).coerceIn(32, 120)
    // Fallback only (replaced by the measured surface on first layout):
    // full height minus the extra-keys bar (80dp) and surface padding
    // (24dp), at Body's 22sp rendered line pitch.
    val shellRows = (((config.screenHeightDp - 104f) / (22f * config.fontScale)).toInt()).coerceIn(12, 60)
    val effectivePort = port ?: remember(context) { SandboxPortImpl(context.applicationContext) }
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
    val inputFocus = remember(workspace) { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    // P139: a host-supplied shell wins; otherwise a shell opens here
    // automatically once the runtime probe says Ready (openShell refuses
    // honestly until the launcher itself is wired — that refusal is shown,
    // not hidden, and "Open shell" stays as the retry).
    var liveShell by remember(workspace) { mutableStateOf(shell) }
    var openingShell by remember(workspace) { mutableStateOf(false) }
    val termScope = rememberCoroutineScope()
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
    val termTextStyle = ShiinaType.Body.copy(
        fontFamily = FontFamily.Monospace,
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
    val padPx = with(density) { 12.dp.toPx() }
    val measuredCols = terminalColsForWidth(surfaceWidthPx, cellWidthPx, padPx, shellCols)
    val measuredRows = terminalRowsForHeight(surfaceHeightPx, cellHeightPx, padPx, shellRows)
    LaunchedEffect(measuredCols, measuredRows, liveShell) {
        emulator.resize(measuredCols, measuredRows)
        liveShell?.resize(measuredCols, measuredRows)
    }

    fun openLiveShell() {
        if (liveShell != null || openingShell || !supported) return
        openingShell = true
        shellError = null
        termScope.launch {
            try {
                liveShell = effectivePort.openShell(workspace, measuredCols, measuredRows)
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
    LaunchedEffect(supported, workspace) {
        if (supported) openLiveShell()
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
                fun pump(endOfInput: Boolean) {
                    bytes.flip()
                    while (true) {
                        val result = decoder.decode(bytes, chars, endOfInput)
                        chars.flip()
                        val text = chars.toString()
                        chars.clear()
                        if (text.isNotEmpty()) termSnapshot = emulator.feed(text)
                        if (!result.isOverflow) break
                    }
                    bytes.compact()
                }
                while (true) {
                    val n = s.output.read(buf)
                    if (n < 0) {
                        pump(endOfInput = true)
                        break
                    }
                    bytes.put(buf, 0, n)
                    pump(endOfInput = false)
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

    // The shell belongs to this screen: closing the screen closes it, instead
    // of leaving an orphaned proot process behind.
    val currentShell by rememberUpdatedState(liveShell)
    DisposableEffect(workspace) {
        onDispose { runCatching { currentShell?.close() } }
    }

    LaunchedEffect(liveShell) {
        if (liveShell != null) {
            // Wait for the input editor to be attached, then focus it and
            // explicitly raise the IME: requestFocus alone does not show the
            // soft keyboard on Android.
            withFrameNanos { }
            runCatching { inputFocus.requestFocus() }
            keyboard?.show()
        }
    }

    fun sendInput(bytes: ByteArray) {
        if (liveShell == null || bytes.isEmpty()) return
        inputQueue.trySend(bytes)
    }

    // Tap on the surface: always focus the IME editor (typing goes to the
    // shell), and when the running app asked for mouse reporting
    // (?1000/?1002/?1003) forward the tap to it as a click at that cell —
    // TUIs like opencode/vim take their buttons and menus from mouse
    // events, and a plain shell never enables reporting, so its taps
    // send nothing. Long-press forwards as a right click.
    fun onTerminalTap(offset: Offset, button: Int) {
        runCatching { inputFocus.requestFocus() }
        keyboard?.show()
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

    // Extra-key bytes: an armed Alt ESC-prefixes that one keypress.
    fun sendExtraKey(bytes: ByteArray) {
        if (altArmed) {
            altArmed = false
            sendInput(ESC_B + bytes)
        } else {
            sendInput(bytes)
        }
    }

    fun submitLine() {
        if (liveShell == null) return
        // CR (13), not LF (10): a raw-mode TUI (opencode) reads LF as
        // Ctrl-J and puts a newline in its prompt instead of submitting,
        // while a cooked shell accepts CR too (the PTY's ICRNL maps it
        // back to NL), so CR reaches both.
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
        if (new.text.contains('\n') || new.text.contains('\r')) {
            // An IME Send can arrive as one batch ("text\n") instead of
            // per-keystroke edits: stream the part before the break first
            // (the diff sends nothing for text already sent), then submit.
            // Submitting outright dropped that batch, so the prompt on the
            // far side received the text out of order or not at all.
            val before = new.text.substringBefore('\n').substringBefore('\r')
            if (before != oldText) {
                val bytes = inputDiffBytes(oldText, before)
                if (bytes.isNotEmpty()) sendInput(bytes)
            }
            submitLine()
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
        val bytes = inputDiffBytes(oldText, new.text)
        if (bytes.isNotEmpty()) sendInput(bytes)
        inputLine = new
    }

    val termAnnotated = buildTermAnnotated(termSnapshot, ink = c.ink, surface = c.surface)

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
            // Termux-style surface: tap anywhere here to focus the input
            // editor and type straight into the shell (the shell echoes).
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Box(
                // Opaque: the glass-theme surface is translucent (0.88) and
                // lets the wallpaper wash through the cell grid.
                // Fixed size, never panned: the PTY is sized to this surface
                // (measuredCols/measuredRows) and clipToBounds pins the frame
                // to it, so neither sideways nor upwards scrolling can pull
                // the view away from a full-screen TUI's frame.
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
                                onLongPress = { offset -> onTerminalTap(offset, 2) },
                            )
                        }
                        .padding(12.dp),
                ) {
                    Text(
                        termAnnotated,
                        // No soft wrap: a wrapped line breaks the cell grid a
                        // cursor-addressed frame was drawn on (right-aligned
                        // text drops to a phantom next line). The grid is
                        // sized to fit the surface, so any overflow is
                        // clipped by the box instead of scrolling.
                        softWrap = false,
                        style = ShiinaType.Body.copy(
                            fontFamily = FontFamily.Monospace,
                            color = c.ink,
                        ),
                    )
                    shellError?.let { err ->
                        Spacer(Modifier.height(8.dp))
                        Text(err, style = ShiinaType.Caption, color = c.bad)
                    }
                }
                LaunchedEffect(termSnapshot) {
                    // A full-screen frame is pinned to the viewport; scrolling
                    // to the bottom on every repaint would hide its top.
                    // Scrollback (main screen) still follows new output.
                    if (!termSnapshot.altScreen) termScroll.scrollTo(termScroll.maxValue)
                }
                // Invisible IME editor: typing goes straight to the terminal
                // surface (the shell echoes there); this field only drives the
                // soft keyboard and hardware keys, it draws nothing.
                BasicTextField(
                    value = inputLine,
                    onValueChange = { onInputChange(it) },
                    modifier = Modifier.align(Alignment.TopStart).size(32.dp)
                        .focusRequester(inputFocus)
                        .onFocusChanged { if (it.isFocused) keyboard?.show() }
                        .onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.Backspace -> {
                                    if (inputLine.text.isEmpty()) {
                                        sendInput(byteArrayOf(127)); true
                                    } else {
                                        false
                                    }
                                }
                                Key.Enter, Key.NumPadEnter -> {
                                    submitLine(); true
                                }
                                Key.Tab -> {
                                    sendExtraKey(byteArrayOf(9)); true
                                }
                                Key.Escape -> {
                                    sendExtraKey(ESC_B); true
                                }
                                Key.DirectionUp -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'A'.code.toByte())); true
                                }
                                Key.DirectionDown -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'B'.code.toByte())); true
                                }
                                Key.DirectionLeft -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'D'.code.toByte())); true
                                }
                                Key.DirectionRight -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'C'.code.toByte())); true
                                }
                                Key.MoveHome -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'H'.code.toByte())); true
                                }
                                Key.MoveEnd -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'F'.code.toByte())); true
                                }
                                Key.PageUp -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '5'.code.toByte(), '~'.code.toByte())); true
                                }
                                Key.PageDown -> {
                                    sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '6'.code.toByte(), '~'.code.toByte())); true
                                }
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
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(onSend = { submitLine() }),
                )
            }
            // Termux extra-keys bar: two rows of equal-width rectangular
            // keys. CTRL/ALT are latches (inverted while armed); every
            // other key sends its terminal sequence immediately. The fixed
            // bottom clearance keeps the keys clear of the gesture bar:
            // the root consumes navigation-bar insets (and a virtual
            // display reports none), so navigationBarsPadding alone
            // reserves nothing there.
            Column(modifier = Modifier.fillMaxWidth().background(c.surface).padding(bottom = 20.dp)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    ExtraKey("ESC", Modifier.weight(1f)) { sendExtraKey(byteArrayOf(27)) }
                    ExtraKey("/", Modifier.weight(1f)) { sendExtraKey(byteArrayOf('/'.code.toByte())) }
                    ExtraKey("-", Modifier.weight(1f)) { sendExtraKey(byteArrayOf('-'.code.toByte())) }
                    ExtraKey("HOME", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'H'.code.toByte()))
                    }
                    ExtraKey("↑", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'A'.code.toByte()))
                    }
                    ExtraKey("END", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'F'.code.toByte()))
                    }
                    ExtraKey("PGUP", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '5'.code.toByte(), '~'.code.toByte()))
                    }
                }
                Row(modifier = Modifier.fillMaxWidth()) {
                    ExtraKey("TAB", Modifier.weight(1f)) { sendExtraKey(byteArrayOf(9)) }
                    ExtraKey("CTRL", Modifier.weight(1f), armed = ctrlArmed) { ctrlArmed = !ctrlArmed }
                    ExtraKey("ALT", Modifier.weight(1f), armed = altArmed) { altArmed = !altArmed }
                    ExtraKey("ENTER", Modifier.weight(1f)) { submitLine() }
                    ExtraKey("←", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'D'.code.toByte()))
                    }
                    ExtraKey("↓", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'B'.code.toByte()))
                    }
                    ExtraKey("→", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), 'C'.code.toByte()))
                    }
                    ExtraKey("PGDN", Modifier.weight(1f)) {
                        sendExtraKey(ESC_B + byteArrayOf('['.code.toByte(), '6'.code.toByte(), '~'.code.toByte()))
                    }
                }
            }
            }
        } else {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .background(c.surface)
                    .verticalScroll(scroll)
                    // Tap the log surface to open the shell, same as "Open shell".
                    .clickable(enabled = supported && !openingShell) { openLiveShell() }
                    .padding(12.dp),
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
                    modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 20.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (openingShell) "Opening shell…" else "No live shell is attached. Run a command from chat and its finished output appears above, or open one here.",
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

/** Immutable display snapshot: trimmed lines plus the cursor cell to highlight. */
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
) {
    val isEmpty: Boolean get() = lines.all { it.isBlank() }
}

/** Snapshot -> annotated text with the terminal cursor drawn as an inverted cell. */
private fun buildTermAnnotated(snap: TermSnapshot, ink: Color, surface: Color): AnnotatedString =
    buildAnnotatedString {
        snap.lines.forEachIndexed { row, line ->
            if (row > 0) append('\n')
            if (row == snap.cursorRow) {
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
    }

/**
 * Minimal VT100/xterm screen model for the live shell.
 *
 * Plain-text rendering (strip escapes, CR -> newline) mangles every
 * full-screen CLI: CR overwrites, cursor-addressed frames and
 * alternate-screen TUIs (opencode, vim, progress bars) collapse into
 * concatenated garbage. This model keeps a line buffer with a cursor,
 * handles the common CSI moves/erase/insert/delete ops, SGR (dropped:
 * single-colour display), OSC/DCS strings, the DEC graphics charset and
 * the alternate screen (?1049/?47). Parser state persists across chunks,
 * so escape sequences split over reads still parse.
 */
internal class TerminalEmulator(private var cols: Int, private var rows: Int) {
    private var lines = mutableListOf(StringBuilder())
    private var mainLines: MutableList<StringBuilder>? = null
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
    private var decGraphics = false
    // DECAWM deferred wrap: set after writing the last column; the cursor
    // stays in that cell until the next printable char actually wraps.
    private var pendingWrap = false

    private enum class Parse { Normal, Esc, Csi, Osc, OscEsc, Str, StrEsc, Charset }

    private var parse = Parse.Normal
    private val csiParams = StringBuilder()

    // feed() runs on the reader's IO thread while resize() runs on the main
    // thread (surface measuring); locking the grid keeps a resize from
    // landing mid-frame and splicing two frames together.
    @Synchronized
    fun feed(text: String): TermSnapshot {
        for (ch in text) step(ch)
        return snapshot()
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
        if (altScreen) {
            cursorRow = cursorRow.coerceIn(0, rows - 1)
            while (lines.size > rows) lines.removeAt(lines.lastIndex)
            while (lines.size < rows) lines.add(StringBuilder())
        }
    }

    @Synchronized
    fun snapshot(): TermSnapshot {
        val out = lines.map { it.toString().trimEnd() }.toMutableList()
        while (out.size <= cursorRow) out.add("")
        var end = out.size
        while (end > cursorRow + 1 && out[end - 1].isEmpty()) end--
        return TermSnapshot(
            out.subList(0, end).toList(),
            cursorRow,
            cursorCol.coerceIn(0, cols - 1),
            altScreen,
            mouseReport,
            sgrMouse,
            urxvtMouse,
        )
    }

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
        val parts = raw.trimStart('?', '>', '=', '!').split(';').map { part ->
            part.filter { it.isDigit() }.toIntOrNull() ?: 0
        }
        fun p(index: Int, def: Int): Int {
            val v = parts.getOrNull(index) ?: 0
            return if (v <= 0) def else v
        }
        // Cursor-addressing sequences cancel a deferred wrap (they place the
        // cursor explicitly); SGR/erase leave it armed so the next printable
        // char still wraps from the last column.
        if (final in "ABCDEFfGHdsu`") pendingWrap = false
        when (final) {
            'A' -> cursorRow = maxOf(0, cursorRow - p(0, 1))
            'B' -> cursorRow += p(0, 1)
            'C' -> cursorCol = minOf(cols, cursorCol + p(0, 1))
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
            'T' -> scrollDown(p(0, 1))
            's' -> saveCursor()
            'u' -> restoreCursor()
            'h' -> modes(parts, isPrivate, enable = true)
            'l' -> modes(parts, isPrivate, enable = false)
            else -> Unit // SGR 'm' and everything else: single-colour display
        }
        if (altScreen) cursorRow = cursorRow.coerceIn(0, rows - 1)
        ensureRow(cursorRow)
    }

    private fun modes(parts: List<Int>, isPrivate: Boolean, enable: Boolean) {
        if (!isPrivate) return
        if (parts.any { it == 1049 || it == 47 || it == 1047 }) setAltScreen(enable)
        // Mouse reporting: 1000 click, 1002 button-event, 1003 any-event;
        // 1006 SGR and 1015 URXVT select the encoding. Each mode is its own
        // bit (apps enable encoding and tracking in either order), and
        // taps are only forwarded while a tracking level is on.
        for (mode in parts) {
            when (mode) {
                1000 -> mouseReport = if (enable) 1 else if (mouseReport == 1) 0 else mouseReport
                1002 -> mouseReport = if (enable) 2 else if (mouseReport == 2) 0 else mouseReport
                1003 -> mouseReport = if (enable) 3 else if (mouseReport == 3) 0 else mouseReport
                1006 -> sgrMouse = enable
                1015 -> urxvtMouse = enable
            }
        }
    }

    private fun putChar(ch: Char) {
        // Deferred wrap: a full-width TUI line ends exactly at the last
        // column; wrapping eagerly here made the following CR/LF or cursor
        // move start one line too low, shifting the rest of the frame and
        // splicing prompt text into neighbouring lines. Wrap only when the
        // next printable char actually arrives.
        if (pendingWrap) {
            pendingWrap = false
            cursorCol = 0
            lineFeed()
        }
        if (cursorCol >= cols) {
            cursorCol = 0
            lineFeed()
        }
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        while (line.length < cursorCol) line.append(' ')
        if (line.length == cursorCol) line.append(ch) else line[cursorCol] = ch
        if (cursorCol >= cols - 1) pendingWrap = true else cursorCol++
    }

    private fun lineFeed() {
        pendingWrap = false
        if (cursorCol >= cols) cursorCol = cols - 1
        if (altScreen && cursorRow >= rows - 1) {
            lines.removeAt(0)
            lines.add(StringBuilder())
        } else {
            cursorRow++
            ensureRow(cursorRow)
        }
    }

    private fun reverseIndex() {
        if (altScreen && cursorRow == 0) {
            lines.add(0, StringBuilder())
            lines.removeAt(lines.lastIndex)
        } else {
            cursorRow = maxOf(0, cursorRow - 1)
        }
    }

    private fun ensureRow(row: Int) {
        while (lines.size <= row) lines.add(StringBuilder())
        if (altScreen) {
            while (lines.size < rows) lines.add(StringBuilder())
        } else if (lines.size > 1000) {
            val excess = lines.size - 1000
            repeat(excess) { lines.removeAt(0) }
            cursorRow = maxOf(0, cursorRow - excess)
        }
    }

    private fun eraseDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseLine(0)
                for (r in cursorRow + 1 until lines.size) lines[r].clear()
            }
            1 -> {
                for (r in 0 until cursorRow) lines[r].clear()
                eraseLine(1)
            }
            2 -> {
                // ED 2 clears the display but does not move the cursor
                // (TUIs home the cursor themselves when they want it home;
                // moving it here corrupts the next frame).
                for (line in lines) line.clear()
            }
            else -> Unit // ED 3: scrollback only; the visible screen is unchanged
        }
    }

    private fun clearAll() {
        lines = mutableListOf(StringBuilder())
        if (altScreen) while (lines.size < rows) lines.add(StringBuilder())
        cursorRow = 0
        cursorCol = 0
    }

    private fun eraseLine(mode: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        when (mode) {
            0 -> if (cursorCol < line.length) line.deleteRange(cursorCol, line.length)
            1 -> {
                val upto = minOf(cursorCol, line.length - 1)
                for (i in 0..upto) line[i] = ' '
            }
            else -> line.clear()
        }
    }

    private fun eraseChars(count: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        while (line.length < cursorCol + count) line.append(' ')
        for (i in cursorCol until cursorCol + count) line[i] = ' '
    }

    private fun deleteChars(count: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        if (cursorCol < line.length) {
            line.deleteRange(cursorCol, minOf(line.length, cursorCol + count))
        }
    }

    private fun insertBlanks(count: Int) {
        ensureRow(cursorRow)
        val line = lines[cursorRow]
        while (line.length < cursorCol) line.append(' ')
        repeat(count) { line.insert(cursorCol, ' ') }
    }

    private fun insertLines(count: Int) {
        ensureRow(cursorRow)
        repeat(count) { lines.add(cursorRow, StringBuilder()) }
        if (altScreen) while (lines.size > rows) lines.removeAt(lines.lastIndex)
    }

    private fun deleteLines(count: Int) {
        ensureRow(cursorRow)
        repeat(count) {
            if (cursorRow < lines.size) lines.removeAt(cursorRow)
            if (altScreen) lines.add(StringBuilder())
        }
    }

    private fun scrollUp(count: Int) {
        repeat(count) {
            if (lines.isNotEmpty()) lines.removeAt(0)
            lines.add(StringBuilder())
        }
        ensureRow(cursorRow)
    }

    private fun scrollDown(count: Int) {
        repeat(count) {
            lines.add(0, StringBuilder())
            if (altScreen) lines.removeAt(lines.lastIndex)
        }
        cursorRow += count
        if (altScreen) cursorRow = cursorRow.coerceIn(0, rows - 1)
        ensureRow(cursorRow)
    }

    private fun saveCursor() {
        savedRow = cursorRow
        savedCol = cursorCol
    }

    private fun restoreCursor() {
        cursorRow = savedRow
        cursorCol = savedCol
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
            lines = MutableList(rows) { StringBuilder() }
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
        lines = mutableListOf(StringBuilder())
        mainLines = null
        altScreen = false
        cursorRow = 0
        cursorCol = 0
        savedRow = 0
        savedCol = 0
        decGraphics = false
        pendingWrap = false
        mouseReport = 0
        sgrMouse = false
        urxvtMouse = false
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
        modifier = modifier.height(40.dp)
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
        (((surfaceWidthPx - padPx * 2) / cellWidthPx).toInt() - 1).coerceIn(32, 200)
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
        (((surfaceHeightPx - padPx * 2) / cellHeightPx).toInt() - 1).coerceIn(8, 200)
    } else {
        fallback
    }

/**
 * Bytes to stream for an editor change [oldText] -> [newText]: one DEL (127)
 * per deleted char, then the inserted text as UTF-8. Pure prefix/suffix diff;
 * the shell-side cursor is at the end of its line, matching the editor's.
 */
internal fun inputDiffBytes(oldText: String, newText: String): ByteArray {
    if (oldText == newText) return ByteArray(0)
    var prefix = 0
    while (prefix < minOf(oldText.length, newText.length) && oldText[prefix] == newText[prefix]) prefix++
    var suffix = 0
    while (suffix < oldText.length - prefix && suffix < newText.length - prefix &&
        oldText[oldText.lastIndex - suffix] == newText[newText.lastIndex - suffix]
    ) suffix++
    val deleted = oldText.length - prefix - suffix
    val inserted = newText.substring(prefix, newText.length - suffix)
    val insertedBytes = inserted.toByteArray(Charsets.UTF_8)
    if (deleted == 0) return insertedBytes
    val out = ByteArray(deleted + insertedBytes.size)
    for (i in 0 until deleted) out[i] = 127
    insertedBytes.copyInto(out, deleted)
    return out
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
