package com.example.shiina.files

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P139 terminal for [workspace] (a conversation id, or "p:<project>").
 *
 * Opening this screen opens a live shell automatically as soon as the
 * sandbox is Ready (no extra tap): shell output renders as plain text here,
 * the input line at the bottom writes the typed line to the shell, and the
 * extra-keys row writes control bytes straight to it. Leaving the screen
 * closes the shell. While the sandbox is not ready (or if opening fails)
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
    var shellError by remember(workspace) { mutableStateOf<String?>(null) }
    // Live shell output as plain text (ANSI escapes stripped on append).
    // Written by the reader effect's IO thread; snapshot state is thread-safe.
    var termText by remember(workspace) { mutableStateOf("") }
    var inputText by remember(workspace) { mutableStateOf("") }
    val inputFocus = remember(workspace) { FocusRequester() }
    // P139: a host-supplied shell wins; otherwise a shell opens here
    // automatically once the runtime probe says Ready (openShell refuses
    // honestly until the launcher itself is wired — that refusal is shown,
    // not hidden, and "Open shell" stays as the retry).
    var liveShell by remember(workspace) { mutableStateOf(shell) }
    var openingShell by remember(workspace) { mutableStateOf(false) }
    val termScope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    val termScroll = rememberScrollState()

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

    // The shell belongs to this screen: closing the screen closes it, instead
    // of leaving an orphaned proot process behind.
    val currentShell by rememberUpdatedState(liveShell)
    DisposableEffect(workspace) {
        onDispose { runCatching { currentShell?.close() } }
    }

    LaunchedEffect(liveShell) {
        if (liveShell != null) runCatching { inputFocus.requestFocus() }
    }

    fun sendInput(bytes: ByteArray) {
        val s = liveShell ?: return
        Thread {
            runCatching {
                s.input.write(bytes)
                s.input.flush()
            }.onFailure { shellError = it.message ?: it::class.simpleName }
        }.start()
    }

    fun submitInput() {
        if (inputText.isEmpty()) return
        val bytes = if (ctrlArmed) {
            ctrlArmed = false
            byteArrayOf(ctrlByte(inputText[0])) + inputText.substring(1).toByteArray(Charsets.UTF_8)
        } else {
            inputText.toByteArray(Charsets.UTF_8)
        }
        sendInput(bytes + byteArrayOf('\n'.code.toByte()))
        inputText = ""
    }

    // Ctrl is a latch: arm it, and the next submitted line's first character
    // is sent as its control byte instead.
    fun sendCtrlCombination() {
        ctrlArmed = !ctrlArmed
    }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg).navigationBarsPadding().imePadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.size(40.dp).clickable(onClick = onBack), contentAlignment = Alignment.Center) {
                Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(22.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                Text("Terminal", style = ShiinaType.Title, color = c.ink)
                Text(
                    when (val s = status) {
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Ready ->
                            if (s.network) "Linux sandbox · network on" else "Linux sandbox · network off"
                        is com.example.shiina.core.cap.sandbox.SandboxStatus.Unsupported ->
                            "Not supported on this device"
                        else -> "Linux sandbox not ready"
                    },
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
        }
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(c.hair))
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
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth()
                    .background(c.surface)
                    .verticalScroll(termScroll)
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
            Row(
                modifier = Modifier.fillMaxWidth()
                    .background(c.surface)
                    .border(1.dp, c.hair)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = inputText,
                    onValueChange = { inputText = it },
                    modifier = Modifier.weight(1f).focusRequester(inputFocus),
                    placeholder = { Text("Type a command", style = ShiinaType.Caption) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitInput() }),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    "Run",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable { submitInput() }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth()
                    .background(c.surface)
                    .border(1.dp, c.hair)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                ExtraKey(if (ctrlArmed) "Ctrl ✓" else "Ctrl") { sendCtrlCombination() }
                ExtraKey("C") { sendInput(byteArrayOf(3)) }
                ExtraKey("Esc") { sendInput(byteArrayOf(27)) }
                ExtraKey("Tab") { sendInput(byteArrayOf(9)) }
                ExtraKey("↑") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'A'.code.toByte())) }
                ExtraKey("↓") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'B'.code.toByte())) }
                ExtraKey("←") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'D'.code.toByte())) }
                ExtraKey("→") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'C'.code.toByte())) }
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

@Composable
private fun ExtraKey(label: String, onClick: () -> Unit) {
    val c = LocalShiinaColors.current
    Text(
        label,
        style = ShiinaType.Label.copy(color = c.ink2),
        modifier = Modifier
            .background(c.fill, RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
    Spacer(Modifier.width(6.dp))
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
