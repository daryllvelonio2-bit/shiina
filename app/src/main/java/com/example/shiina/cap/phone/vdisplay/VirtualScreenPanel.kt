package com.example.shiina.cap.phone.vdisplay

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.Settings
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.diagnostics.AgentScreenLog
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ShiinaIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Shiina's own screen in the agent screen: the live frame fills the card,
 * taps map straight back onto that display, and controls stay tucked inside a
 * single transparent 3-dot icon button (no button background fill).
 *
 * IMP-181 takeover gestures: tap, swipe/drag (host.stroke through the
 * drag path — interpolated points, time-spaced) and long-press
 * (host.press, 600 ms) all act on the virtual display, plus a compact
 * text bar that types into the focused field (host.text). The drag
 * gesture trades off against window dragging in the floating viewer,
 * whose own drag-to-move stays: there, a swipe is a quick flick that
 * does not move the window far (see FloatingAgentScreen).
 *
 * Surface follow: while the agent's last surface is a kept browser page
 * ([BrowserStore.keptPage]), the panel shows that page instead of whatever
 * app a previous task may have left on the virtual display.
 */
private const val LONG_PRESS_MS = 600L
private const val DRAG_STEP_MS = 50L
private const val MAX_DRAG_POINTS = 64

@Composable
fun VirtualScreenPanel(onSurfaceFrame: ((ByteArray?) -> Unit)? = null) {
    val context = LocalContext.current
    val host = remember(context) { VirtualDisplayHost.of(context) }
    val displayId by host.displayId.collectAsState()
    val liveBitmap by host.previewBitmap.collectAsState()
    val frame by host.frames.collectAsState()
    val error by host.error.collectAsState()
    val floatingShowing by FloatingAgentScreen.showing.collectAsState()
    val scope = rememberCoroutineScope()
    val c = LocalShiinaColors.current
    val running = displayId > 0

    DisposableEffect(host) {
        host.attachViewer()
        onDispose { host.detachViewer() }
    }

    // Kept browser page wins over a leftover app on the virtual display.
    val kept by remember(context) { com.example.shiina.browser.BrowserStore.of(context).keptPage }.collectAsState()
    val keptActive = kept != null && System.currentTimeMillis() < kept!!.expiresAtMs
    var browserFrame by remember { mutableStateOf<ByteArray?>(null) }
    LaunchedEffect(keptActive, kept?.tabId) {
        browserFrame = if (keptActive) {
            runCatching { com.example.shiina.browser.BrowserStore.of(context).webPort.screenshotPng() }.getOrNull()
        } else null
        onSurfaceFrame?.invoke(browserFrame)
        AgentScreenLog.record(
            "panel_surface",
            if (keptActive) "kept_browser_page host=${kept?.host} frame=${browserFrame != null}"
            else "virtual_display id=$displayId frame=${frame != null}",
        )
    }

    // Zero-PNG-roundtrip path for virtual display; off-main-thread decode fallback for browser frames.
    val fallbackBytes = if (keptActive) browserFrame else if (liveBitmap == null) frame else null
    val decodedFallback by produceState<android.graphics.Bitmap?>(initialValue = null, fallbackBytes) {
        value = fallbackBytes?.let { bytes ->
            withContext(Dispatchers.Default) {
                runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            }
        }
    }
    val bitmap = if (keptActive) decodedFallback else (liveBitmap ?: decodedFallback)

    var menuExpanded by remember { mutableStateOf(false) }
    // IMP-181: compact takeover text bar (types into the focused field on
    // the virtual display via host.text; empty text never sends).
    var takeoverText by remember { mutableStateOf("") }
    var textNote by remember { mutableStateOf<String?>(null) }
    // IMP-181 drag buffer: points captured during one drag, sent as one stroke.
    val dragPoints = remember { mutableStateListOf<androidx.compose.ui.geometry.Offset>() }
    var dragStart by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }

    GroupCard {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(host.width.toFloat() / host.height)
                    .clip(RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp))
                    .background(c.fill),
            ) {
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = if (keptActive) "Kept browser page" else "Shiina's screen",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(host.width.toFloat() / host.height)
                            .then(
                                if (keptActive) Modifier
                                else Modifier.pointerInput(displayId) {
                                    // IMP-181 takeover: tap = quick tap,
                                    // long-press = host.press(600ms),
                                    // drag = one interpolated stroke.
                                    detectTapGestures(
                                        onTap = { at ->
                                            val x = (at.x * host.width / size.width).toInt().coerceIn(0, host.width - 1)
                                            val y = (at.y * host.height / size.height).toInt().coerceIn(0, host.height - 1)
                                            scope.launch { host.tap(x, y) }
                                        },
                                        onLongPress = { at ->
                                            val x = (at.x * host.width / size.width).toInt().coerceIn(0, host.width - 1)
                                            val y = (at.y * host.height / size.height).toInt().coerceIn(0, host.height - 1)
                                            scope.launch { host.press(x, y, LONG_PRESS_MS) }
                                        },
                                    )
                                },
                            )
                            .then(
                                if (keptActive) Modifier
                                else Modifier.pointerInput(displayId) {
                                    detectDragGestures(
                                        onDragStart = { start ->
                                            dragStart = start
                                            dragPoints.clear()
                                            dragPoints += start
                                        },
                                        onDragEnd = {
                                            val points = dragPoints.toList()
                                            dragPoints.clear()
                                            if (points.size >= 2) {
                                                val xs = IntArray(points.size) { idx ->
                                                    (points[idx].x * host.width / size.width).toInt().coerceIn(0, host.width - 1)
                                                }
                                                val ys = IntArray(points.size) { idx ->
                                                    (points[idx].y * host.height / size.height).toInt().coerceIn(0, host.height - 1)
                                                }
                                                val times = LongArray(points.size) { idx ->
                                                    (idx * DRAG_STEP_MS).toLong()
                                                }
                                                scope.launch { host.stroke(xs, ys, times) }
                                            }
                                        },
                                        onDragCancel = { dragPoints.clear() },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            dragPoints += change.position
                                            if (dragPoints.size > MAX_DRAG_POINTS) {
                                                dragPoints.removeAt(0)
                                            }
                                        },
                                    )
                                },
                            ),
                    )
                }
                if (running && !keptActive) {
                    Box(
                        Modifier
                            .align(Alignment.TopEnd)
                            .padding(4.dp),
                    ) {
                        IconButton(
                            onClick = { menuExpanded = true },
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = Color.Transparent,
                                contentColor = c.ink,
                            ),
                        ) {
                            Icon(
                                imageVector = ShiinaIcons.MoreDots,
                                contentDescription = "Agent screen options",
                                tint = c.ink,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (floatingShowing) "Close pop-out" else "Pop out") },
                                onClick = {
                                    menuExpanded = false
                                    if (floatingShowing) {
                                        FloatingAgentScreen.hide()
                                    } else if (!FloatingAgentScreen.show(context)) {
                                        runCatching {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                    Uri.parse("package:${context.packageName}"),
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Back") },
                                onClick = {
                                    menuExpanded = false
                                    scope.launch { host.key(KeyEvent.KEYCODE_BACK) }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Home") },
                                onClick = {
                                    menuExpanded = false
                                    scope.launch { host.home() }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Turn off") },
                                onClick = {
                                    menuExpanded = false
                                    FloatingAgentScreen.hide()
                                    scope.launch { host.stop() }
                                },
                            )
                        }
                    }
                }
            }

            if (running && !keptActive) {
                // IMP-181 takeover keyboard: tap into a field on the virtual
                // display first, then send text here. Nothing is guessed;
                // an undelivered result is reported, never retried blindly.
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.foundation.text.BasicTextField(
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                        value = takeoverText,
                        onValueChange = { takeoverText = it },
                        modifier = Modifier.weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(c.fill)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        textStyle = ShiinaType.Body.copy(color = c.ink),
                        singleLine = true,
                    )
                    Spacer(Modifier.width(8.dp))
                    ShiinaButton(
                        text = "Type",
                        large = false,
                        onClick = {
                            if (takeoverText.isBlank()) {
                                textNote = "Type something first \u2014 nothing was sent."
                                return@ShiinaButton
                            }
                            val text = takeoverText
                            scope.launch {
                                // Resolve the focused task first: the helper
                                // types only into a real task and package,
                                // so a blank target is refused here instead
                                // of silently failing inside the helper.
                                val task = withContext(Dispatchers.IO) { host.topTask() }
                                val pkg = withContext(Dispatchers.IO) { host.topPackage() }.orEmpty()
                                if (task <= 0 || pkg.isEmpty()) {
                                    textNote = "Nothing is open on Shiina's screen to type into \u2014 open an app and tap its field first."
                                    return@launch
                                }
                                // injectAsciiText codes: UNDELIVERED(0) not
                                // sent, FULL(1) delivered, PARTIAL(2) part
                                // delivered, ERROR(3) helper failure.
                                val code = withContext(Dispatchers.IO) { host.text(text, task, pkg) }
                                textNote = when (code) {
                                    VirtualDisplayHost.TEXT_FULL -> {
                                        takeoverText = ""
                                        "Text typed on Shiina's screen."
                                    }
                                    VirtualDisplayHost.TEXT_PARTIAL -> "Only part of the text was typed."
                                    VirtualDisplayHost.TEXT_UNDELIVERED -> "Text could not be typed on Shiina's screen \u2014 tap the field first."
                                    else -> "Text could not be typed on Shiina's screen."
                                }
                            }
                        },
                    )
                }
                if (textNote != null) {
                    Text(textNote ?: "", style = ShiinaType.Caption, color = c.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
                }
            }

            if (!running) {
                ShiinaButton(
                    text = "Turn on Shiina's screen",
                    large = false,
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    onClick = { scope.launch { host.ensureDisplay() } },
                )
                if (error != null) {
                    Text(
                        if (error == VirtualDisplayHost.NO_HELPER) {
                            "The phone helper is not connected, so Shiina's screen cannot be created. Connect it in Settings > Phone control (or run the USB start script), then try again."
                        } else {
                            "The helper is connected but could not create Shiina's screen. Try again in a moment."
                        },
                        style = ShiinaType.Caption, color = c.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
