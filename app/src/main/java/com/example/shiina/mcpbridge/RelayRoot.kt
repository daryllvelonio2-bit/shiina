package com.example.shiina.mcpbridge

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P205: relay/companion config CRUD + real reachability probe.
 *
 * Start/stop verdict (REPORT, evidence): core `RemoteHost` binds a plain
 * `java.net.ServerSocket` via `MiniHttpServer` (HttpServer.kt — zero android.*
 * imports, constructor takes `tasks: RemoteTasks`, token supplier, port), so
 * the socket itself IS bindable from app code. But `RemoteHost` cannot be
 * constructed usefully app-side today: it requires a `RemoteTasks`
 * implementation, and grep finds none in `:app` (only the core interface,
 * `RemoteTaskService`, and `McpTaskTools` consumers). Wiring start/stop here
 * would mean inventing that task service (ChatLoopRunner-backed) inside this
 * package — host work, deliberately not done. So no start/stop buttons are
 * shown; instead the page states the missing piece and the probe is the only
 * live action. `RelayClient.start(RelayPairing)` has the same dependency
 * (it forwards gateway requests into a `handle: (HttpRequest) -> HttpResponse`
 * that the host must supply from RemoteHost.handle).
 */
@Composable
fun RelayRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var config by remember(context) { mutableStateOf(RelayStore.load(context)) }
    var gateway by remember(context) { mutableStateOf(config.gatewayUrl) }
    var deviceName by remember(context) { mutableStateOf(config.deviceName) }
    var token by remember(context) { mutableStateOf(config.pairToken.orEmpty()) }
    var probing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // Refresh saved state only; never clobber an unsaved edit (esp. the token field).
                config = RelayStore.load(context)
                if (gateway.isBlank()) gateway = config.gatewayUrl
                if (deviceName.isBlank()) deviceName = config.deviceName
                if (token.isBlank()) token = config.pairToken.orEmpty()
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    PlainPage(title = "Relay", onBack = onBack) {
        GroupLabel("Gateway")
        GroupCard {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                RelayField("Gateway URL", gateway, "https://relay.example.com") { gateway = it }
                RelayField("Device name", deviceName, "This phone") { deviceName = it }
                RelayField("Pair token (sealed)", token, "Paste the device token", password = true) {
                    token = it
                }
                Text(
                    "The token is sealed on this phone (SecretEnvelope + AndroidKeyStore). " +
                        "Pairing itself runs through core RelayGateway.pair(code) once the host wires it — " +
                        "this page never fakes a pairing.",
                    style = ShiinaType.Hint, color = c.ink3,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Spacer(Modifier.height(10.dp))
                Row {
                    ShiinaButton(
                        "Save",
                        {
                            val next = RelayConfig(
                                gatewayUrl = gateway.trim(),
                                deviceName = deviceName.trim(),
                                pairToken = token.trim().takeIf { it.isNotBlank() },
                                lastProbeAtMs = config.lastProbeAtMs,
                                lastProbeResult = config.lastProbeResult,
                            )
                            val ok = RelayStore.save(context, next)
                            config = if (ok) next else config
                            message = if (ok) "Saved relay config." else "Could not seal the token; nothing was written."
                        },
                        large = false,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    ShiinaButton(
                        if (probing) "Probing…" else "Probe gateway",
                        {
                            if (probing) return@ShiinaButton
                            probing = true
                            message = null
                            val url = gateway.trim()
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { RelayProbe.probe(url) }
                                val at = System.currentTimeMillis()
                                withContext(Dispatchers.IO) {
                                    RelayStore.recordProbe(context, at, result)
                                }
                                config = RelayStore.load(context)
                                probing = false
                                message = result
                            }
                        },
                        large = false,
                        enabled = !probing,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (message != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(message!!, style = ShiinaType.Caption, color = c.ink2)
                }
            }
        }

        GroupLabel("Status")
        GroupCard {
            ListRow(
                "Gateway",
                value = gateway.ifBlank { "Not configured" },
                chevron = false, first = true,
            )
            ListRow(
                "Device name",
                value = deviceName.ifBlank { "—" },
                chevron = false,
            )
            ListRow(
                "Pair token",
                value = if (token.isBlank()) "Not saved" else "Saved (sealed)",
                chevron = false,
            )
            ListRow(
                "Last probe",
                value = config.lastProbeAtMs?.let { formatRelayTime(it) } ?: "Not probed",
                chevron = false,
            )
            if (!config.lastProbeResult.isNullOrBlank()) {
                Text(
                    config.lastProbeResult!!, style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }

        GroupLabel("Local server")
        GroupCard {
            Text(
                "No server is started from this page. Core RemoteHost can bind a plain socket, " +
                    "but it needs a RemoteTasks implementation (the host's ChatLoopRunner-backed task " +
                    "service) that does not exist in the app yet — so start/stop buttons would be fake. " +
                    "The probe above is the only live action here.",
                style = ShiinaType.Body, color = c.ink3,
                modifier = Modifier.padding(16.dp),
            )
        }

        FooterNote("Probe is a real HTTP GET to the gateway origin; the result code or error is shown verbatim.")
    }
}

private fun formatRelayTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
private fun RelayField(
    label: String,
    value: String,
    placeholder: String,
    password: Boolean = false,
    onChange: (String) -> Unit,
) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = true,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            visualTransformation = if (password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                .background(c.fill, RoundedCornerShape(10.dp))
                .padding(horizontal = 10.dp, vertical = 10.dp),
            decorationBox = { inner ->
                if (value.isEmpty()) {
                    Text(placeholder, style = ShiinaType.Body, color = c.ink3)
                }
                inner()
            },
        )
    }
}
