package com.example.shiina.cap.phone.setup

import android.view.Gravity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.shiina.a11y.OverlayPlacement
import com.example.shiina.a11y.ScreenAccessibility
import com.example.shiina.a11y.OverlayWindow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaTheme
import com.example.shiina.ui.theme.ShiinaType
import kotlin.math.roundToInt

/** The setup hint follows the user-started navigation and never handles touches. */
internal class PhoneSetupProgress(service: ScreenAccessibility) {
    private val waiting = mutableStateOf(false)
    private val host = service.overlays()
    private val bottom = host.area().insetBottom + (12 * service.resources.displayMetrics.density).roundToInt()
    private val window: OverlayWindow? = host.open(OverlayPlacement(Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, y = bottom), touchable = false) {
        ShiinaTheme {
            val colors = LocalShiinaColors.current
            Surface(
                shape = androidx.compose.foundation.shape.RoundedCornerShape(50),
                color = colors.surface,
                border = BorderStroke(1.dp, colors.hair),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!waiting.value) {
                        CircularProgressIndicator(Modifier.size(14.dp), color = colors.accent, strokeWidth = 2.dp)
                    }
                    Text(
                        if (waiting.value) "Confirm the Android prompt" else "Shiina is working…",
                        color = colors.ink,
                        style = ShiinaType.Label,
                    )
                }
            }
        }
    }

    fun waitingForConfirmation(value: Boolean) { waiting.value = value }

    fun close() { window?.close() }
}
