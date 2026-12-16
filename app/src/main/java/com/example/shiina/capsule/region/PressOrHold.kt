package com.example.shiina.capsule.region

import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.hypot
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Tap and long-press are separate (camera button, radial "Ask this screen"): when the long-press timeout fires, vibrate immediately and call [onLongPress],releasing afterwards no longer counts as a tap;
 * Sliding beyond the touch threshold before the timeout counts as neither (see [CameraPress]). All of these touches are consumed here and do not pass through to the app below.
 * [onClick], [onLongPress] Captured only on the first composition; the caller passes a lambda that reads rememberUpdatedState.
 */
internal fun Modifier.pressOrHold(view: View, onClick: () -> Unit, onLongPress: () -> Unit): Modifier = pointerInput(Unit) {
    val slop = viewConfiguration.touchSlop
    val timeout = viewConfiguration.longPressTimeoutMillis
    coroutineScope {
        val scope = this
        awaitEachGesture {
            val down = awaitFirstDown()
            val press = CameraPress(slop)
            press.down()
            val job = scope.launch {
                delay(timeout)
                if (press.longPress()) {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    onLongPress()
                }
            }
            down.consume()
            try {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    val dist = hypot(
                        (change.position.x - down.position.x).toDouble(),
                        (change.position.y - down.position.y).toDouble(),
                    ).toFloat()
                    press.move(dist)
                    if (!change.pressed) {
                        val release = press.up()
                        job.cancel()
                        if (release == CameraPress.Release.Click) onClick()
                        break
                    }
                }
            } finally {
                job.cancel()
            }
        }
    }
}
