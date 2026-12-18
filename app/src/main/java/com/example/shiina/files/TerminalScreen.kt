package com.example.shiina.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P139 terminal for [workspace] (a conversation id, or "p:<project>").
 *
 * Opening this screen opens a live shell automatically as soon as the
 * sandbox is Ready (no extra tap): shell output renders as plain text here,
 * typing goes straight to the shell while the input bar shows the current
 * line, and the Termux extra-keys bar writes control bytes straight to it.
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
    // Live shell output as plain text (ANSI escapes stripped on append).
    // Written by the reader effect's IO thread; snapshot state is thread-safe.
    var termText by remember(workspace) { mutableStateOf("") }
    // Current typed line, shown in the visible input bar. Keystrokes are
    // streamed to the shell as they are typed (so the shell echoes them and
    // readline keys work), but this field is never reset per keystroke:
    // keeping the editor state coherent lets fast IME input through.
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

    fun openLiveShell() {
        if (liveShell != null || openingShell || !supported) return
        openingShell = true
        shellError = null
        termScope.launch {
            try {
                liveShell = effectivePort.openShell(workspace, 80, 24)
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
                val buf = ByteArray(4096)
                while (true) {
                    val n = s.output.read(buf)
                    if (n < 0) break
                    termText = (termText + cleanTerminalChunk(buf.copyOf(n).decodeToString())).takeLast(200_000)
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
        sendInput(byteArrayOf(10))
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

    // Diff each edit against the visible line: inserted text goes to the
    // shell as typed, deletions send DEL, and the editor keeps the full line
    // (it is only cleared on Enter, never reset per keystroke).
    fun onInputChange(new: TextFieldValue) {
        val oldText = inputLine.text
        if (new.text.contains('\n') || new.text.contains('\r')) {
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
        val deleted = oldText.length - prefix - suffix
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
        if (deleted > 0) sendInput(ByteArray(deleted) { 127 })
        if (inserted.isNotEmpty()) sendInput(inserted.toByteArray(Charsets.UTF_8))
        inputLine = new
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
            // Termux-style surface: tap anywhere here to focus the input
            // editor and type straight into the shell (the shell echoes).
            Column(modifier = Modifier.weight(1f).fillMaxWidth()) {
            Box(
                modifier = Modifier.weight(1f).fillMaxWidth().background(c.surface),
            ) {
                Column(
                    modifier = Modifier.fillMaxSize()
                        .verticalScroll(termScroll)
                        .clickable {
                            runCatching { inputFocus.requestFocus() }
                            keyboard?.show()
                        }
                        .padding(12.dp),
                ) {
                    Text(
                        if (termText.isEmpty()) "Shell output will appear here." else termText,
                        style = ShiinaType.Body.copy(
                            fontFamily = FontFamily.Monospace,
                            color = if (termText.isEmpty()) c.ink3 else c.ink,
                        ),
                    )
                    shellError?.let { err ->
                        Spacer(Modifier.height(8.dp))
                        Text(err, style = ShiinaType.Caption, color = c.bad)
                    }
                }
                LaunchedEffect(termText) {
                    termScroll.scrollTo(termScroll.maxValue)
                }
            }
            // Visible input bar: shows the current line and cursor while every
            // edit streams straight to the shell. SEND (or Enter) submits.
            Row(
                modifier = Modifier.fillMaxWidth().height(48.dp).background(c.fill)
                    .border(0.5.dp, c.hair)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    ">",
                    style = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace),
                    color = c.accent,
                )
                Spacer(Modifier.width(8.dp))
                BasicTextField(
                    value = inputLine,
                    onValueChange = { onInputChange(it) },
                    modifier = Modifier.weight(1f).fillMaxHeight()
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
                        color = c.ink,
                    ),
                    cursorBrush = SolidColor(c.accent),
                    singleLine = true,
                    decorationBox = { inner ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.CenterStart) {
                            if (inputLine.text.isEmpty()) {
                                Text(
                                    "Type a command...",
                                    style = ShiinaType.Body.copy(
                                        fontFamily = FontFamily.Monospace,
                                        color = c.ink3,
                                    ),
                                )
                            }
                            inner()
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.None,
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Send,
                    ),
                    keyboardActions = KeyboardActions(onSend = { submitLine() }),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "SEND",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable { submitLine() }
                        .padding(horizontal = 6.dp, vertical = 8.dp),
                )
            }
            // Termux extra-keys bar: two rows of equal-width rectangular
            // keys. CTRL/ALT are latches (inverted while armed); every
            // other key sends its terminal sequence immediately.
            Column(modifier = Modifier.fillMaxWidth().background(c.surface)) {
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
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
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

/** CSI / OSC / single-character escape sequences, stripped for plain-text display. */
private val ANSI_REGEX = Regex("\u001B\\[[0-9;?]*[ -/]*[@-~]|\u001B\\][^\u0007]*\u0007|\u001B.")

/** Shell output chunk -> display text: ANSI escapes out, CR normalised, other control bytes dropped. */
private fun cleanTerminalChunk(text: String): String {
    val noAnsi = ANSI_REGEX.replace(text, "")
    return noAnsi.replace("\r\n", "\n").replace('\r', '\n')
        .filter { it == '\n' || it == '\t' || (it >= ' ' && it != '\u007F') }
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
