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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.launch

/**
 * Shiina's own phone screen, live in the agent screen: the frames the apps on
 * it produce, with taps mapped straight back onto that display. Everything the
 * agent opens on its screen shows up here and nowhere on the user's screen.
 *
 * The panel is a view of the process-wide host: it starts the screen on first
 * use (or on the button), keeps showing it while the app runs, and says plainly
 * when there is no helper to make one.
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

    GroupLabel("Shiina's screen")
    GroupCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (running) "Running here, away from your own screen" else "Not started",
                    style = ShiinaType.Caption,
                    color = if (running) c.ink2 else c.ink3,
                )
                if (running) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            "Back",
                            style = ShiinaType.Label,
                            color = c.ink,
                            modifier = Modifier.padding(vertical = 6.dp).pointerInput(displayId) {
                                detectTapGestures { scope.launch { host.key(KeyEvent.KEYCODE_BACK) } }
                            },
                        )
                        Text(
                            "Home",
                            style = ShiinaType.Label,
                            color = c.ink,
                            modifier = Modifier.padding(vertical = 6.dp).pointerInput(displayId) {
                                detectTapGestures { scope.launch { host.key(KeyEvent.KEYCODE_HOME) } }
                            },
                        )
                        Text(
                            "Turn off",
                            style = ShiinaType.Label,
                            color = c.ink3,
                            modifier = Modifier.padding(vertical = 6.dp).pointerInput(displayId) {
                                detectTapGestures { scope.launch { host.stop() } }
                            },
                        )
                    }
                }
            }

            val bitmap = remember(frame) { frame?.let { BitmapFactory.decodeByteArray(it, 0, it.size) } }
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "Shiina's screen",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .aspectRatio(host.width.toFloat() / host.height)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.fill)
                        .pointerInput(displayId) {
                            detectTapGestures { at ->
                                val x = (at.x * host.width / size.width).toInt()
                                val y = (at.y * host.height / size.height).toInt()
                                scope.launch { host.tap(x, y) }
                            }
                        },
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp)
                        .aspectRatio(host.width.toFloat() / host.height)
                        .clip(RoundedCornerShape(14.dp))
                        .background(c.fill),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        when {
                            running -> "Waiting for the first frame"
                            error == VirtualDisplayHost.NO_HELPER -> "Connect the phone helper and Shiina gets its own screen"
                            error == VirtualDisplayHost.CREATE_FAILED -> "The helper could not make a screen this time"
                            else -> "Turn it on to let Shiina work without holding your phone"
                        },
                        style = ShiinaType.Caption,
                        color = c.ink3,
                        modifier = Modifier.padding(horizontal = 20.dp),
                    )
                }
            }

            if (!running) {
                ShiinaButton(
                    text = "Turn on Shiina's screen",
                    large = false,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    onClick = { scope.launch { host.ensureDisplay() } },
                )
            }
        }
    }
}