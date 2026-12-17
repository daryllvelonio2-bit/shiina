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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P139 terminal for [workspace] (the OPEN conversation's id, or "p:<project>").
 *
 * Plain Compose text — there is no xterm asset in this app. Core's SandboxPort
 * has no streaming-output API and its SandboxShell (stdin/stdout + resize)
 * defaults to unsupported, so until a real launcher exists this screen shows
 * the completed-run log [SandboxPortImpl] records in the workspace, and says
 * "Not supported on this device" from the real runtime probe. The extra-keys
 * row is only offered when a live shell session is actually supplied.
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
    // instead of freezing on the snapshot taken when it was opened.
    val status by produceState(initialValue = effectivePort.status(), workspace, effectivePort) {
        while (value is com.example.shiina.core.cap.sandbox.SandboxStatus.NotInstalled ||
            value is com.example.shiina.core.cap.sandbox.SandboxStatus.Installing
        ) {
            delay(1_000)
            value = effectivePort.status()
        }
    }
    val supported = status is com.example.shiina.core.cap.sandbox.SandboxStatus.Ready
    val logText by produceState("", workspace + System.identityHashCode(effectivePort)) {
        value = withContext(Dispatchers.IO) { effectivePort.terminalLog(workspace) }
    }
    var typed by remember(workspace) { mutableStateOf("") }
    var liveOutput by remember(workspace) { mutableStateOf("") }
    var shellError by remember(workspace) { mutableStateOf<String?>(null) }
    // P139: a host-supplied shell wins; otherwise the user can attach one
    // here when the runtime probe says Ready (openShell refuses honestly
    // until the launcher itself is wired — that refusal is shown, not hidden).
    var liveShell by remember(workspace) { mutableStateOf(shell) }
    var openingShell by remember(workspace) { mutableStateOf(false) }
    val termScope = androidx.compose.runtime.rememberCoroutineScope()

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
    val scroll = rememberScrollState()

    LaunchedEffect(liveShell) {
        val s = liveShell ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                val buf = ByteArray(4096)
                while (true) {
                    val n = s.output.read(buf)
                    if (n < 0) break
                    val chunk = buf.decodeToString(0, n)
                    liveOutput += chunk
                }
            }.onFailure { shellError = it.message ?: it::class.simpleName }
        }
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

    fun sendCtrlCombination() {
        if (typed.isEmpty()) {
            sendInput(byteArrayOf(3))
        } else {
            sendInput(byteArrayOf(ctrlByte(typed.first())))
            typed = typed.drop(1)
        }
    }

    Column(modifier = Modifier.fillMaxSize().background(c.bg)) {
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
                    "Plain text terminal (no xterm). Finished sandbox runs for this conversation are listed below.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
        }
        val shown = buildString {
            if (liveOutput.isNotEmpty()) append(liveOutput)
            if (logText.isNotEmpty()) append(logText)
        }
        Column(
            modifier = Modifier.weight(1f).fillMaxWidth()
                .background(c.surface)
                .verticalScroll(scroll)
                .padding(12.dp),
        ) {
            if (shown.isEmpty()) {
                Text(
                    "No output yet.",
                    style = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace, color = c.ink3),
                )
            } else {
                Text(
                    shown,
                    style = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace, color = c.ink),
                )
            }
            shellError?.let { err ->
                Spacer(Modifier.height(8.dp))
                Text(err, style = ShiinaType.Caption, color = c.bad)
            }
        }
        if (supported && liveShell == null) {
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
        if (liveShell != null) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .background(c.surface)
                    .border(1.dp, c.hair)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                ExtraKey("Ctrl") { sendCtrlCombination() }
                ExtraKey("C") { sendInput(byteArrayOf(3)) }
                ExtraKey("Esc") { sendInput(byteArrayOf(27)) }
                ExtraKey("↑") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'A'.code.toByte())) }
                ExtraKey("↓") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'B'.code.toByte())) }
                ExtraKey("←") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'D'.code.toByte())) }
                ExtraKey("→") { sendInput(ESC_B + byteArrayOf('['.code.toByte(), 'C'.code.toByte())) }
            }
            Row(
                modifier = Modifier.fillMaxWidth().background(c.surface)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$ ", style = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace, color = c.accent))
                Spacer(Modifier.width(6.dp))
                BasicTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    textStyle = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace, color = c.ink),
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (typed.isEmpty()) {
                            Text(
                                "Type a command",
                                style = ShiinaType.Body.copy(fontFamily = FontFamily.Monospace, color = c.ink3),
                            )
                        }
                        inner()
                    },
                )
                Text(
                    "Run",
                    style = ShiinaType.Label, color = c.accent,
                    modifier = Modifier.clickable {
                        sendInput((typed + "\n").toByteArray(Charsets.UTF_8))
                        typed = ""
                    }.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
        LaunchedEffect(shown) {
            scroll.scrollTo(scroll.maxValue)
        }
    }
}

private val ESC_B = byteArrayOf(27)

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
