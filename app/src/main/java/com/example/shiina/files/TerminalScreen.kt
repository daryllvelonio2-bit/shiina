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
import androidx.compose.ui.viewinterop.AndroidView
import android.annotation.SuppressLint
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlin.math.roundToInt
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
 * A live shell renders in a WebView running the vendored xterm.js
 * (`assets/terminal/`): output bytes are fed in as base64, keyboard input
 * comes back base64 through the `AndroidTerminal` JavascriptInterface along
 * with resize events for the PTY size, and the extra-keys row writes control
 * bytes straight to the shell. With no live shell this screen shows the
 * completed-run log [SandboxPortImpl] records in the workspace instead.
 */
@SuppressLint("JavascriptInterface")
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
    var webView by remember(workspace) { mutableStateOf<WebView?>(null) }
    var pageReady by remember(workspace) { mutableStateOf(false) }
    // Shell output (base64 chunks) waiting for the xterm page to be ready;
    // written by the reader effect's IO thread, drained on the UI thread.
    val outQueue = remember(workspace) { java.util.Collections.synchronizedList(mutableListOf<String>()) }

    fun flushTermOutput() {
        val wv = webView ?: return
        val chunks = synchronized(outQueue) { val c = outQueue.toList(); outQueue.clear(); c }
        if (chunks.isEmpty()) return
        wv.post { chunks.forEach { b64 -> wv.evaluateJavascript("window.__writeB64('$b64')", null) } }
    }

    fun queueTermOutput(bytes: ByteArray) {
        outQueue.add(Base64.encodeToString(bytes, Base64.NO_WRAP))
        if (pageReady) flushTermOutput()
    }
    // P139: a host-supplied shell wins; otherwise the user can attach one
    // here when the runtime probe says Ready (openShell refuses honestly
    // until the launcher itself is wired — that refusal is shown, not hidden).
    var liveShell by remember(workspace) { mutableStateOf(shell) }
    var openingShell by remember(workspace) { mutableStateOf(false) }
    val termScope = androidx.compose.runtime.rememberCoroutineScope()
    val scroll = rememberScrollState()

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
    LaunchedEffect(liveShell) {
        val s = liveShell ?: return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                val buf = ByteArray(4096)
                while (true) {
                    val n = s.output.read(buf)
                    if (n < 0) break
                    queueTermOutput(buf.copyOf(n))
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

    // Ctrl is a latch now: arm it, and the next character from the xterm
    // keyboard is sent as its control byte (see the JavascriptInterface).
    fun sendCtrlCombination() {
        ctrlArmed = !ctrlArmed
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
                    "Finished sandbox runs for this conversation are listed below.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
        }
        if (liveShell != null) {
            AndroidView(
                modifier = Modifier.weight(1f).fillMaxWidth().background(c.surface),
                factory = { ctx ->
                    WebView(ctx).apply {
                        webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String?) {
                                pageReady = true
                                view.evaluateJavascript(
                                    "window.__setTheme({background:'${hexColor(c.surface)}',foreground:'${hexColor(c.ink)}',cursor:'${hexColor(c.accent)}'})",
                                    null,
                                )
                                flushTermOutput()
                                view.requestFocus()
                            }
                        }
                        settings.javaScriptEnabled = true
                        setBackgroundColor(android.graphics.Color.parseColor(hexColor(c.surface)))
                        addJavascriptInterface(object {
                            @JavascriptInterface
                            fun onInput(b64: String) {
                                val bytes = try {
                                    Base64.decode(b64, Base64.NO_WRAP)
                                } catch (e: Exception) {
                                    return
                                }
                                if (ctrlArmed && bytes.isNotEmpty()) {
                                    ctrlArmed = false
                                    sendInput(byteArrayOf(ctrlByte(bytes[0].toInt().toChar())) + bytes.copyOfRange(1, bytes.size))
                                } else {
                                    sendInput(bytes)
                                }
                            }

                            @JavascriptInterface
                            fun onResize(cols: Int, rows: Int) {
                                liveShell?.resize(cols, rows)
                            }

                            @JavascriptInterface
                            fun onReady() = Unit
                        }, "AndroidTerminal")
                        webView = this
                        loadUrl("file:///android_asset/terminal/index.html")
                    }
                },
                onRelease = { it.destroy() },
            )
            shellError?.let { err ->
                Text(
                    err, style = ShiinaType.Caption, color = c.bad,
                    modifier = Modifier.fillMaxWidth().background(c.surface).padding(horizontal = 12.dp, vertical = 4.dp),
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

private fun hexColor(color: androidx.compose.ui.graphics.Color): String =
    "#%02X%02X%02X".format((color.red * 255).roundToInt(), (color.green * 255).roundToInt(), (color.blue * 255).roundToInt())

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
