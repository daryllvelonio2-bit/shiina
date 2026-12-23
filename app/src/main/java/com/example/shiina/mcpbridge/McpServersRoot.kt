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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P200–P203: MCP servers list + add/edit/delete.
 *
 * Status comes only from real probes ([McpProbe] → core `HttpMcpEndpoint.connect`
 * / `LegacySseMcpEndpoint.connect`, full initialize + tools/list handshake) and
 * from the persisted `lastProbeAtMs`/`lastProbeResult` written by those probes.
 * Nothing here claims a server is connected to chat: enabled servers connect
 * per run via [McpConnections] into `ChatLoopRunner`'s `mcpServers`, which is
 * ChatLoopRunner-owned wiring outside this page.
 *
 * Presets: core exposes `McpCatalog`/`McpPreset`/`McpCatalogParser` but ships
 * no bundled catalog list in `:app` (no assets/catalog file; `McpCatalog.Empty`
 * is the only in-repo constant found). So the preset section is an honest empty
 * state — if a catalog JSON is ever bundled, parse it with
 * `McpCatalogParser.parseLenient` and resolve with `McpPresetResolver`.
 *
 * OAuth: core `McpOAuth` (discover/register/authorizeUrl/exchange/refresh)
 * needs a browser + local redirect callback, which this page deliberately does
 * not fake. What is stored is the token ref shape core defines
 * (`McpOAuthTokens.accessToken`/`expiresAtMs`), sealed via SecretEnvelope —
 * see the "Paste OAuth access token" field in the editor. No fake browser flow.
 */
@Composable
fun McpServersRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var resumeTick by remember { mutableStateOf(0) }
    val owner = LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val servers by produceState<List<McpServerConfig>?>(null, resumeTick) {
        value = withContext(Dispatchers.IO) {
            runCatching { McpServerStore.load(context) }.getOrDefault(emptyList())
        }
    }
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    var creating by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<McpServerConfig?>(null) }
    var probingId by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

    fun reload() { resumeTick++ }

    fun runProbe(server: McpServerConfig) {
        if (probingId != null) return
        probingId = server.id
        message = null
        scope.launch {
            val outcome = McpProbe.probe(server)
            val at = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                runCatching { McpServerStore.recordProbe(context, server.id, at, outcome.detail) }
            }
            probingId = null
            message = outcome.detail
            reload()
        }
    }

    PlainPage(title = "MCP servers", onBack = onBack) {
        GroupCard {
            ListRow(
                title = if (creating) "Close new server" else "+ Add MCP server",
                subtitle = "Streamable HTTP or legacy SSE endpoint. Header values are sealed on this phone.",
                icon = com.example.shiina.ui.theme.ShiinaIcons.Plus,
                first = true, chevron = false,
                onClick = { creating = !creating; editing = null },
            )
        }
        if (creating) {
            McpServerEditor(
                initial = null,
                onCancel = { creating = false },
                onSave = { draft ->
                    val ok = withContext(Dispatchers.IO) { McpServerStore.upsert(context, draft) }
                    creating = false
                    message = if (ok) "Saved ${draft.name}." else "Could not seal a secret value; nothing was written."
                    reload()
                },
            )
        }

        GroupLabel("Servers")
        GroupCard {
            val list = servers
            when {
                list == null -> Text(
                    "Loading…", style = ShiinaType.Body, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
                list.isEmpty() -> Text(
                    "No MCP servers yet. Add one above — it stays unsaved until you press Save.",
                    style = ShiinaType.Body, color = c.ink3,
                    modifier = Modifier.padding(16.dp),
                )
                else -> list.forEachIndexed { i, s ->
                    val probing = probingId == s.id
                    val subtitle = buildList {
                        add(s.endpoint)
                        add(if (s.transport == "sse") "legacy SSE" else "streamable HTTP")
                        s.lastProbeAtMs?.let { add("probed " + formatProbeTime(it)) }
                        if (s.headerValues.isNotEmpty()) {
                            add(s.headerValues.keys.joinToString(", ") { "$it: ••••" })
                        }
                        if (s.oauthAccessToken != null) add("OAuth token saved (sealed)")
                    }.joinToString(" · ")
                    ListRow(
                        title = s.name,
                        subtitle = subtitle,
                        first = i == 0,
                        chevron = false,
                        value = when {
                            probing -> "Probing…"
                            s.lastProbeResult == null -> "Not probed"
                            s.lastProbeResult.startsWith("Streamable HTTP handshake OK") ||
                                s.lastProbeResult.startsWith("Legacy SSE handshake OK") -> "Handshake OK"
                            else -> "Probe failed"
                        },
                        valueTone = when {
                            probing -> ValueTone.Plain
                            s.lastProbeResult == null -> ValueTone.Plain
                            s.lastProbeResult.startsWith("Streamable HTTP handshake OK") ||
                                s.lastProbeResult.startsWith("Legacy SSE handshake OK") -> ValueTone.Ok
                            else -> ValueTone.Bad
                        },
                    )
                    if (!s.lastProbeResult.isNullOrBlank()) {
                        Text(
                            s.lastProbeResult!!, style = ShiinaType.Caption, color = c.ink3,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        )
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                        TextButton(onClick = { runProbe(s) }, enabled = !probing) {
                            Text(if (probing) "Probing…" else "Probe", style = ShiinaType.Caption)
                        }
                        TextButton(onClick = { editing = s }) {
                            Text("Edit", style = ShiinaType.Caption)
                        }
                        TextButton(onClick = { pendingDelete = s }) {
                            Text("Delete", style = ShiinaType.Caption, color = c.bad)
                        }
                        Spacer(Modifier.weight(1f))
                        ShiinaSwitch(
                            checked = s.enabled,
                            onCheckedChange = { checked ->
                                scope.launch {
                                    withContext(Dispatchers.IO) {
                                        McpServerStore.setEnabled(context, s.id, checked)
                                    }
                                    reload()
                                }
                            },
                        )
                    }
                    if (editing?.id == s.id) {
                        McpServerEditor(
                            initial = s,
                            onCancel = { editing = null },
                            onSave = { draft ->
                                val ok = withContext(Dispatchers.IO) { McpServerStore.upsert(context, draft) }
                                editing = null
                                message = if (ok) "Saved ${draft.name}." else "Could not seal a secret value; nothing was written."
                                reload()
                            },
                        )
                    }
                }
            }
        }

        if (message != null) {
            Text(
                message!!, style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        GroupLabel("Presets")
        GroupCard {
            Text(
                "No preset catalog is bundled in this build (core McpCatalog.Empty). " +
                    "Add a server by endpoint above; stdio presets need a local process runner that is not wired in the app yet.",
                style = ShiinaType.Body, color = c.ink3,
                modifier = Modifier.padding(16.dp),
            )
        }

        FooterNote(
            "Probe runs the real core handshake (initialize + tools/list) against the endpoint " +
                "with your sealed headers. Enabled servers connect at run start (McpConnections → " +
                "ChatLoopRunner mcpServers); a server that cannot connect is skipped for that run " +
                "and named in the run's failure note, never silently retried mid-task.",
        )
    }

    val target = pendingDelete
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text(target.name, style = ShiinaType.BodyStrong, color = c.ink) },
            text = {
                Text(
                    "Delete this MCP server config from this phone? Its sealed headers and OAuth token go with it. This cannot be undone.",
                    style = ShiinaType.Caption, color = c.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    scope.launch {
                        withContext(Dispatchers.IO) { McpServerStore.delete(context, target.id) }
                        reload()
                    }
                }) { Text("Delete", color = c.bad) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("Cancel", color = c.ink) }
            },
        )
    }
}

private fun formatProbeTime(ms: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(ms))

@Composable
private fun McpServerEditor(
    initial: McpServerConfig?,
    onCancel: () -> Unit,
    onSave: suspend (McpServerConfig) -> Unit,
) {
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var name by remember(initial?.id) { mutableStateOf(initial?.name.orEmpty()) }
    var endpoint by remember(initial?.id) { mutableStateOf(initial?.endpoint.orEmpty()) }
    var transport by remember(initial?.id) { mutableStateOf(initial?.transport ?: "http") }
    // IMP-154: an existing server's saved header values are NEVER rendered in
    // the editor (they were sealed at save time; showing them would expose
    // decrypted Authorization tokens on screen). Edit starts from masked
    // placeholders: leaving them untouched keeps the sealed values, typing a
    // real value replaces just that header. Pure + JVM-testable.
    val savedHeaders = initial?.headerValues.orEmpty()
    var headersText by remember(initial?.id) {
        mutableStateOf(
            savedHeaders.entries.joinToString("\n") { "${it.key}: ${MASKED_HEADER_VALUE}" },
        )
    }
    var oauthToken by remember(initial?.id) {
        mutableStateOf(if (initial?.oauthAccessToken != null) MASKED_HEADER_VALUE else "")
    }
    var error by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        McpField("Name", name, "e.g. Project docs") { name = it }
        McpField("Endpoint URL", endpoint, "https://example.com/mcp") { endpoint = it }
        Spacer(Modifier.height(6.dp))
        Text("Transport", style = ShiinaType.Caption, color = c.ink3)
        Spacer(Modifier.height(6.dp))
        Row {
            SelectChip("Streamable HTTP", transport == "http") { transport = "http" }
            Spacer(Modifier.width(8.dp))
            SelectChip("Legacy SSE", transport == "sse") { transport = "sse" }
        }
        Spacer(Modifier.height(10.dp))
        McpField(
            "Headers (one per line: Name: value)",
            headersText,
            "Authorization: Bearer …",
            singleLine = false,
        ) { headersText = it }
        Text(
            if (savedHeaders.isNotEmpty())
                "Saved values are masked while editing — leave a masked value untouched to keep it, or type a new value to replace that header. Values are sealed on this phone; only header names show in the list."
            else
                "Values are sealed on this phone; only header names show in the list.",
            style = ShiinaType.Hint, color = c.ink3,
            modifier = Modifier.padding(top = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        // OAuth token ref: core McpOAuthTokens shape (accessToken + expiry).
        // No browser flow is faked here — pasting an existing token stores the
        // ref sealed; the full authorize/exchange flow needs a browser callback.
        // IMP-154: a saved token is masked the same way (PasswordVisualTransformation
        // alone still reveals the plaintext to anything reading the field state).
        McpField("OAuth access token (optional, sealed)", oauthToken, "Paste an existing token", password = true) {
            oauthToken = it
        }
        if (initial?.oauthAccessToken != null) {
            Text(
                "Saved token masked — leave the field untouched to keep it, or type a new token to replace it.",
                style = ShiinaType.Hint, color = c.ink3,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        if (error != null) {
            Text(error!!, style = ShiinaType.Caption, color = c.bad)
            Spacer(Modifier.height(8.dp))
        }
        Row {
            ShiinaButton(
                "Save",
                {
                    val ep = endpoint.trim()
                    when {
                        name.isBlank() -> error = "Give the server a name."
                        ep.isBlank() -> error = "Give the endpoint URL."
                        !ep.startsWith("http://", true) && !ep.startsWith("https://", true) ->
                            error = "Endpoint must start with http:// or https://."
                        else -> {
                            // IMP-154: masked lines still hold the sealed saved value — restore it
                            // unless the user typed a real replacement for that header.
                            val parsed = resolveEditedHeaders(headersText, savedHeaders)
                            val editedOAuth = oauthToken.trim()
                            val nextOAuth = when {
                                initial?.oauthAccessToken == null -> editedOAuth.takeIf { it.isNotBlank() }
                                editedOAuth == MASKED_HEADER_VALUE -> initial.oauthAccessToken
                                editedOAuth.isBlank() -> null
                                else -> editedOAuth
                            }
                            scope.launch {
                                onSave(
                                    McpServerConfig(
                                        id = initial?.id ?: McpServerStore.newId(),
                                        name = name.trim(),
                                        transport = transport,
                                        endpoint = ep,
                                        headerValues = parsed,
                                        enabled = initial?.enabled ?: true,
                                        lastProbeAtMs = initial?.lastProbeAtMs,
                                        lastProbeResult = initial?.lastProbeResult,
                                        oauthAccessToken = nextOAuth,
                                        oauthExpiresAtMs = initial?.oauthExpiresAtMs,
                                    ),
                                )
                            }
                        }
                    }
                },
                large = false,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            ShiinaButton("Cancel", onCancel, large = false, modifier = Modifier.weight(1f))
        }
    }
}

internal fun parseHeaderLines(text: String): Map<String, String> {
    val out = linkedMapOf<String, String>()
    text.lines().forEach { line ->
        val t = line.trim()
        if (t.isEmpty()) return@forEach
        val colon = t.indexOf(':')
        if (colon <= 0) return@forEach
        val k = t.substring(0, colon).trim()
        val v = t.substring(colon + 1).trim()
        if (k.isNotEmpty() && v.isNotEmpty() && !k.contains('\r') && !k.contains('\n')) out[k] = v
    }
    return out
}

/** Placeholder shown in Edit mode in place of a saved (sealed) header value (IMP-154). */
internal const val MASKED_HEADER_VALUE: String = "••••••"

/**
 * The editor's initial headers text for [saved]: names kept, values masked (IMP-154) — a saved
 * `Authorization: Bearer …` must never be rendered decrypted in Edit mode. Pure + JVM-testable.
 */
internal fun maskedHeaderLines(saved: Map<String, String>): String =
    saved.entries.joinToString("\n") { "${it.key}: $MASKED_HEADER_VALUE" }

/**
 * Resolve the editor text back to headers to save (IMP-154): a line still carrying
 * [MASKED_HEADER_VALUE] keeps the sealed saved value for that name (dropped when there is no
 * saved value under that name); any other typed value replaces it. Lines the user deleted stay
 * deleted. Pure + JVM-testable.
 */
internal fun resolveEditedHeaders(text: String, saved: Map<String, String>): Map<String, String> {
    val out = linkedMapOf<String, String>()
    parseHeaderLines(text).forEach { (k, v) ->
        if (v == MASKED_HEADER_VALUE) {
            saved[k]?.let { out[k] = it }
        } else {
            out[k] = v
        }
    }
    return out
}

@Composable
private fun McpField(
    label: String,
    value: String,
    placeholder: String,
    singleLine: Boolean = true,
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
            singleLine = singleLine,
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
