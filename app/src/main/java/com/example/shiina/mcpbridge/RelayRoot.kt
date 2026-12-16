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
import com.example.shiina.core.remote.RelayClient
import com.example.shiina.core.remote.RelayGateway
import com.example.shiina.core.remote.RelayPairing
import com.example.shiina.core.remote.RelayState
import com.example.shiina.remoteapp.RemoteHostHolder
import com.example.shiina.remoteapp.RemoteHostStart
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
 * Start/stop: ShiinaApp holds the one [RemoteHostHolder] over the live
 * ChatState (auto-start attempt at composition) and mounts it here as
 * [remoteHost]; the Local server card then shows real status with
 * Start/Stop.
 *
 * Pairing + forwarding (host wiring): the Pair button calls core
 * `RelayGateway.pair(code)` with the gateway origin + code typed here
 * and seals the returned device token via [RelayStore.save] (the
 * pair-token field stays a saved-config view, not a pairing input).
 * While this page is composed and a holder is mounted, a core
 * [RelayClient] forwards relay requests into `remoteHost.handle(...)`
 * and stops on dispose; its real [RelayState] shows in Status. Without
 * a mounted holder the client never starts and both cards say so.
 */
@Composable
fun RelayRoot(onBack: () -> Unit, remoteHost: RemoteHostHolder? = null) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var config by remember(context) { mutableStateOf(RelayStore.load(context)) }
    var gateway by remember(context) { mutableStateOf(config.gatewayUrl) }
    var deviceName by remember(context) { mutableStateOf(config.deviceName) }
    var token by remember(context) { mutableStateOf(config.pairToken.orEmpty()) }
    var probing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var hostTick by remember { mutableStateOf(0) }
    var hostBusy by remember { mutableStateOf(false) }
    var pairCode by remember { mutableStateOf("") }
    var pairingBusy by remember { mutableStateOf(false) }
    var relayState by remember { mutableStateOf(RelayState.Off) }
    // One forwarding client per mounted holder; it lives with this
    // composition and stops on dispose (see the effects below).
    val relayClient = remember(remoteHost, scope) {
        remoteHost?.let { holder -> RelayClient(scope, handle = { req -> holder.handle(req) }) }
    }
    androidx.compose.runtime.LaunchedEffect(relayClient, config.gatewayUrl, config.pairToken) {
        val client = relayClient ?: return@LaunchedEffect
        val savedToken = config.pairToken?.takeIf { it.isNotBlank() }
        if (savedToken == null || config.gatewayUrl.isBlank()) {
            client.stop()
        } else {
            runCatching { client.start(RelayPairing(config.gatewayUrl, savedToken)) }
                .onFailure {
                    message = "Relay connection could not start: ${it.message ?: it.javaClass.simpleName}"
                }
        }
    }
    androidx.compose.runtime.LaunchedEffect(relayClient) {
        relayClient?.state?.collect { relayState = it }
    }
    DisposableEffect(relayClient) {
        onDispose { relayClient?.stop() }
    }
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
                RelayField("Pairing code", pairCode, "Code shown by the gateway") { pairCode = it }
                Text(
                    "Pairing calls the gateway with this code (core RelayGateway.pair) and seals " +
                        "the returned device token on this phone (SecretEnvelope + AndroidKeyStore). " +
                        "The pair-token field above is the saved config view; the code is never stored.",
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
                        if (pairingBusy) "Pairing…" else "Pair",
                        {
                            if (pairingBusy) return@ShiinaButton
                            val code = pairCode.trim()
                            val origin = gateway.trim()
                            if (origin.isBlank() || code.length !in 8..64) {
                                message = "Enter the gateway URL and a pairing code (8–64 characters)."
                                return@ShiinaButton
                            }
                            pairingBusy = true
                            scope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    runCatching {
                                        RelayGateway(RelayGateway.parse(origin), RelayGateway.http())
                                            .pair(code)
                                    }
                                }
                                pairingBusy = false
                                outcome.fold(
                                    onSuccess = { paired ->
                                        val next = RelayConfig(
                                            gatewayUrl = paired.gateway,
                                            deviceName = deviceName.trim(),
                                            pairToken = paired.deviceToken,
                                            lastProbeAtMs = config.lastProbeAtMs,
                                            lastProbeResult = config.lastProbeResult,
                                        )
                                        if (RelayStore.save(context, next)) {
                                            config = RelayStore.load(context)
                                            gateway = config.gatewayUrl
                                            deviceName = config.deviceName
                                            token = config.pairToken.orEmpty()
                                            pairCode = ""
                                            message = "Paired with the gateway; the relay connection is starting."
                                        } else {
                                            message = "Paired, but the device token could not be sealed — nothing was saved. Pair again."
                                        }
                                    },
                                    onFailure = { e ->
                                        if (e is kotlinx.coroutines.CancellationException) throw e
                                        message = when (e) {
                                            is RelayGateway.Failure -> when {
                                                e.unauthorized -> "The gateway rejected that pairing code."
                                                e.rateLimited -> "The gateway rate-limited pairing; wait, then retry."
                                                else -> "Pairing failed: the gateway request failed."
                                            }
                                            is IllegalArgumentException ->
                                                "Pairing failed: ${e.message ?: "bad gateway URL or code"}"
                                            else -> "Pairing failed: ${e.message ?: e.javaClass.simpleName}"
                                        }
                                    },
                                )
                            }
                        },
                        large = false,
                        enabled = !pairingBusy && gateway.isNotBlank() && pairCode.trim().length in 8..64,
                        modifier = Modifier.weight(1f),
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row {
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
                "Relay connection",
                value = when {
                    relayClient == null -> "No server holder mounted"
                    config.pairToken.isNullOrBlank() -> "Not paired"
                    else -> when (relayState) {
                        RelayState.Off -> "Off"
                        RelayState.Connecting -> "Connecting"
                        RelayState.Online -> "Online"
                        RelayState.Offline -> "Offline (reconnecting)"
                        RelayState.Unauthorized -> "Unauthorized — pair again"
                        RelayState.Incompatible -> "Incompatible gateway"
                    }
                },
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
            if (remoteHost == null) {
                Text(
                    "No server holder was passed to this page, so nothing is " +
                        "started or stopped from here. The host (ShiinaApp) holds " +
                        "the one RemoteHostHolder over the live chat; when it " +
                        "mounts it here, Start/Stop and live status appear below.",
                    style = ShiinaType.Body, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
            } else {
                @Suppress("UNUSED_EXPRESSION") hostTick
                ListRow(
                    "Server",
                    value = if (remoteHost.running) "Running" else "Stopped",
                    first = true, chevron = false,
                )
                ListRow(
                    "Bound port",
                    value = if (remoteHost.running) remoteHost.boundPort.toString() else "—",
                    chevron = false,
                )
                ListRow(
                    "Recent clients (10 min)",
                    value = remoteHost.activity.recentClients.toString(),
                    chevron = false,
                )
                ListRow(
                    "Last request",
                    value = remoteHost.activity.lastRequestAtMs?.let { formatRelayTime(it) } ?: "None yet",
                    chevron = false,
                )
                Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                    Row {
                        ShiinaButton(
                            "Start server",
                            {
                                if (hostBusy) return@ShiinaButton
                                hostBusy = true
                                scope.launch {
                                    val result = withContext(Dispatchers.IO) { remoteHost.start() }
                                    message = when (result) {
                                        is RemoteHostStart.Started ->
                                            "Server started on port ${result.port}."
                                        is RemoteHostStart.AlreadyRunning ->
                                            "Server already running on port ${result.port}."
                                        is RemoteHostStart.Refused ->
                                            "Not started: ${result.message}"
                                        is RemoteHostStart.BindFailed ->
                                            "Bind failed: ${result.message}"
                                    }
                                    hostTick++
                                    hostBusy = false
                                }
                            },
                            large = false, enabled = !hostBusy && !remoteHost.running,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        ShiinaButton(
                            "Stop server",
                            {
                                if (hostBusy) return@ShiinaButton
                                hostBusy = true
                                scope.launch {
                                    withContext(Dispatchers.IO) { remoteHost.stop() }
                                    message = "Server stopped."
                                    hostTick++
                                    hostBusy = false
                                }
                            },
                            large = false, enabled = !hostBusy && remoteHost.running,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            }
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
