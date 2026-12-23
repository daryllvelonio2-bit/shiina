package com.example.shiina.cap.phone.setup

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.cap.phone.PhoneServices
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * IMP-196 one-tap reconnect banner. Mounted at the top of chat/setup hosts
 * via ShiinaRoot. Reads the live engine status + Shizuku state; Retry calls
 * the existing engine.retry()/need() path (no re-entering setup). When the
 * helper is running or never paired, nothing is shown.
 */
@Composable
fun ReconnectBanner() {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val services = remember(context) { runCatching { PhoneServices.of(context) }.getOrNull() } ?: return
    val status by services.shellControl.status.collectAsState()
    val shizuku by services.shellManager.shizuku.state.collectAsState()
    val banner = ReconnectWatchdog.banner(status, shizuku)
    if (!banner.show) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp)).background(c.fill)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(banner.text, style = ShiinaType.Caption, color = c.ink2, modifier = Modifier.weight(1f))
        if (banner.canRetry) {
            Spacer(Modifier.width(8.dp))
            Text(
                "Retry", style = ShiinaType.Label, color = c.accent,
                modifier = Modifier.clickable {
                    scope.launch(Dispatchers.IO) {
                        withContext(Dispatchers.IO) {
                            runCatching {
                                services.shellManager.refreshShizuku()
                                services.shellManager.need()
                            }
                            runCatching { services.shellControl.retry() }
                        }
                    }
                }.padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}
