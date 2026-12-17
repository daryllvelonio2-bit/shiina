package com.example.shiina.cap.phone.vdisplay

import android.graphics.BitmapFactory
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.launch

/**
 * Shiina's own screen in the agent screen: the live frame fills the card,
 * taps map straight back onto that display, and the only controls are the
 * back/home/power icons. Everything the agent opens here shows up here and
 * nowhere on the user's screen. The panel is a view of the process-wide
 * host: it starts the screen on demand and says nothing when there is no
 * frame yet, beyond offering to turn the screen on.
 */
@Composable
fun VirtualScreenPanel() {
    val context = LocalContext.current
    val host = remember(context) { VirtualDisplayHost.of(context) }
    val displayId by host.displayId.collectAsState()
    val frame by host.frames.collectAsState()
    val error by host.error.collectAsState()
    val scope = rememberCoroutineScope()
    val c = LocalShiinaColors.current
    val running = displayId > 0

    GroupCard {
        Column {
            val bitmap = remember(frame) { frame?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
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
                        contentDescription = "Shiina's screen",
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(host.width.toFloat() / host.height)
                            .pointerInput(displayId) {
                                detectTapGestures { at ->
                                    val x = (at.x * host.width / size.width).toInt().coerceIn(0, host.width - 1)
                                    val y = (at.y * host.height / size.height).toInt().coerceIn(0, host.height - 1)
                                    scope.launch { host.tap(x, y) }
                                }
                            },
                    )
                }
                if (running) {
                    Row(
                        Modifier.align(Alignment.TopEnd).padding(6.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(onClick = { scope.launch { host.key(KeyEvent.KEYCODE_BACK) } }) {
                            Icon(ShiinaIcons.ChevronLeft, contentDescription = "Back", tint = c.ink, modifier = Modifier.size(22.dp))
                        }
                        IconButton(onClick = { scope.launch { host.key(KeyEvent.KEYCODE_HOME) } }) {
                            Icon(ShiinaIcons.Home, contentDescription = "Home", tint = c.ink, modifier = Modifier.size(22.dp))
                        }
                        IconButton(onClick = { scope.launch { host.stop() } }) {
                            Icon(ShiinaIcons.Power, contentDescription = "Turn off", tint = c.ink3, modifier = Modifier.size(20.dp))
                        }
                    }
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
