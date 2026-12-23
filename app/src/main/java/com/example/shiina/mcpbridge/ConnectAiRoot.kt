package com.example.shiina.mcpbridge

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.remote.ConnectInstructions
import com.example.shiina.core.remote.OAuthClientInfo
import com.example.shiina.core.remote.RemoteStage
import com.example.shiina.core.remote.TailscaleNode
import com.example.shiina.core.remote.TokenClientInfo
import com.example.shiina.core.remote.TokenClients
import com.example.shiina.remoteapp.RemoteHostHolder
import com.example.shiina.setup.copyToClipboard
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RowDangerText
import com.example.shiina.ui.components.RowPill
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ValueRow
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType

/**
 * "Use from other AIs" (the old "computer access" page, renamed): another AI connects over MCP, and the
 * remote path is the built-in Tailscale node while the USB and Wi-Fi switches live on the computer page.
 * One level per page: the top row is the remote path (one word once it is ready, with the next action
 * until then), then adding a new AI, then the AIs already connected, then what a connected AI can really
 * do in this build.
 *
 * M26 — one interaction language (upstream `mcp/ui/ConnectAiPages.kt`): a row that goes somewhere carries a
 * chevron, an action on a row is a grey pill ([RowPill]), an action that ends a connection is red text
 * ([RowDangerText] / a `danger` row), and every explanation sits in the card footer instead of a fourth
 * shape inside the row. Copyable values use [ValueRow]: the value once, in monospace, with a Copy pill.
 *
 * Every copy block carries the address and the token together, and the pasted paragraph tells the other AI
 * to keep the token in a private token file and never echo it. A token is recorded only when it is actually
 * copied ([RemoteHostHolder.issueToken]); the next copy gets a fresh one.
 */
@Composable
fun ConnectAiRoot(onBack: () -> Unit, holder: RemoteHostHolder? = null, onOpenComputer: (() -> Unit)? = null) {
    if (holder == null) {
        PlainPage(title = "Use from other AIs", onBack = onBack) {
            GroupCard {
                ListRow(
                    "No server holder was passed to this page",
                    subtitle = "The host (ShiinaApp) holds the one RemoteHostHolder over the live chat; " +
                        "when it mounts it here, the connection ways and the connected-AI list appear.",
                    first = true,
                    chevron = false,
                )
            }
        }
        return
    }
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    var token by remember(holder) { mutableStateOf<String?>(holder.newToken()) }
    var message by remember { mutableStateOf<String?>(null) }
    val tailscaleState by (holder.tailscale?.state ?: kotlinx.coroutines.flow.MutableStateFlow<TailscaleNode.State>(TailscaleNode.State.Off)).collectAsState()
    val tokenClients by holder.tokenClients.clients.collectAsState()
    val oauthClients by holder.oauth.clients.collectAsState()
    val code by holder.oauth.code.collectAsState()

    val remoteMcp = holder.publicMcp()
    val localMcp = if (holder.running) "http://127.0.0.1:${holder.boundPort}${RemoteHostHolder.protocolPath}" else null

    fun copy(label: String, text: String, source: String? = null) {
        copyToClipboard(context, label, text)
        if (source == null) {
            message = "Copied $label."
        } else {
            token?.let { holder.issueToken(it, source) }
            token = holder.newToken()
            message = "Copied $label. That token now works; the next copy gets a new one."
        }
    }

    PlainPage(title = "Use from other AIs", onBack = onBack) {
        Column(
            Modifier.fillMaxWidth().padding(bottom = 8.dp)
                .clip(RoundedCornerShape(22.dp)).background(c.surface)
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(ShiinaIcons.Globe, contentDescription = null, tint = c.ink2, modifier = Modifier.size(24.dp))
                Spacer(Modifier.width(12.dp))
                Text("Connect the AI you already use", style = ShiinaType.BodyStrong, color = c.ink)
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "AIs like Claude Code, claude.ai, Manus and Today can hand tasks to Shiina on this phone, " +
                    "follow the progress and get the results. First turn on remote connection: with your own free " +
                    "Tailscale account, they can reach Shiina from anywhere.",
                style = ShiinaType.Body, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            when {
                holder.tailscale == null -> Text(
                    "Self-hosted gateway: this build has no built-in Tailscale program, so the remote path is the gateway.",
                    style = ShiinaType.Caption, color = c.ink3,
                )
                holder.remoteMode != RemoteHostHolder.TAILSCALE_MODE -> ShiinaButton(
                    "Use Tailscale",
                    { holder.setRemoteMode(RemoteHostHolder.TAILSCALE_MODE) },
                )
                else -> when (val ts = tailscaleState) {
                    TailscaleNode.State.Off -> ShiinaButton(
                        "Sign in to Tailscale",
                        { message = startMessage(holder.setTailscaleEnabled(true)) },
                    )
                    TailscaleNode.State.Starting -> Text(
                        "Starting Tailscale…", style = ShiinaType.Body, color = c.ink2,
                    )
                    is TailscaleNode.State.Login -> ShiinaButton(
                        "Open sign-in",
                        { open(context, ts.url) },
                    )
                    is TailscaleNode.State.Funnel -> {
                        Text(
                            "Signed in as ${ts.user}. Turn on Funnel for this machine in the Tailscale admin UI.",
                            style = ShiinaType.Body, color = c.ink2,
                        )
                        if (ts.url.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            ShiinaButton("Open Funnel", { open(context, ts.url) })
                        }
                    }
                    is TailscaleNode.State.Ready -> {
                        Text("Public address", style = ShiinaType.Caption, color = c.ink3)
                        Text(ts.url, style = ShiinaType.Body, color = c.ink)
                    }
                    is TailscaleNode.State.Failed -> Text(
                        ts.message, style = ShiinaType.Body, color = c.bad,
                    )
                }
            }
            if (holder.tailscale != null &&
                holder.remoteMode == RemoteHostHolder.TAILSCALE_MODE &&
                tailscaleState != TailscaleNode.State.Off
            ) {
                Text(
                    "Sign out of Tailscale",
                    style = ShiinaType.Body, color = c.bad,
                    modifier = Modifier.padding(top = 12.dp).clip(RoundedCornerShape(10.dp))
                        .clickable {
                            holder.logoutTailscale()
                            message = "Signed out; grants given to that address were revoked."
                        }.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }

        GroupCard {
            ListRow(
                title = "Other ways to connect",
                subtitle = "USB, Wi-Fi, self-hosted gateway",
                icon = ShiinaIcons.Link,
                first = true,
                chevron = true,
                onClick = onOpenComputer,
            )
        }

        GroupLabel("Add a new AI")
        val url = remoteMcp ?: localMcp
        GroupCard(note = "Fill these into the AI's MCP settings. The token is recorded only when you copy it.") {
            if (url == null) {
                ListRow(
                    title = "No address yet",
                    subtitle = "Sign in above to get a public address, or start the local server on the computer page.",
                    first = true,
                    chevron = false,
                )
            } else {
                ValueRow("Server URL", url, { copy("Server URL", url) })
                ValueRow("Header name", ConnectInstructions.HEADER, { copy("Header name", ConnectInstructions.HEADER) })
                ValueRow(
                    title = "Header value",
                    value = masked(token),
                    onCopy = { token?.let { copy("Header value", ConnectInstructions.bearer(it), TokenClients.FROM_HEADER) } },
                )
                ValueRow("MCP config", "Address plus the Authorization header", {
                    token?.let { copy("MCP config", holder.clientConfig(url, it), TokenClients.FROM_CONFIG) }
                })
            }
        }
        GroupCard(note = "The AI opens the address, signs in with this code and comes back authorized.") {
            if (remoteMcp == null) {
                ListRow(
                    title = "Authorization code",
                    subtitle = "This path needs the public address, so it needs remote access on.",
                    first = true,
                    chevron = false,
                )
            } else {
                ValueRow("MCP address", remoteMcp, { copy("MCP address", remoteMcp) })
                ListRow(
                    title = "Authorization code",
                    value = code.chunked(3).joinToString(" "),
                    first = false,
                    chevron = false,
                    trailing = {
                        RowPill("New code", {
                            holder.oauth.newCode()
                            message = "A new code is shown; the previous one no longer works."
                        })
                    },
                )
            }
        }
        GroupCard(note = "For AIs you talk to in a chat window.") {
            ValueRow(
                title = "Connection instructions",
                value = "Address, token, and the rule to keep the token in a private file",
                onCopy = {
                    token?.let { copy("Connection instructions", holder.connectMessage(it), TokenClients.FROM_MESSAGE) }
                },
            )
        }
        if (message != null) {
            Text(
                message!!, style = ShiinaType.Caption, color = c.ink2,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }

        GroupLabel("Connected AIs")
        GroupCard(note = "Removing an AI revokes its access on this phone; it has to connect again.") {
            val ais = connectedAis(oauthClients, tokenClients)
            if (ais.isEmpty()) {
                ListRow("No AI has connected yet", first = true, chevron = false)
            } else {
                ais.forEachIndexed { i, ai ->
                    ListRow(
                        title = ai.label,
                        subtitle = ai.detail,
                        first = i == 0,
                        chevron = false,
                        trailing = {
                            RowDangerText("Remove", {
                                when (ai.kind) {
                                    ConnectedAiKind.Oauth -> {
                                        holder.oauth.remove(ai.id)
                                        message = "That AI's grant was revoked; it has to authorize again."
                                    }
                                    ConnectedAiKind.Token -> {
                                        holder.removeTokenClient(ai.id)
                                        message = "That AI's token no longer works. An AI using the old shared token disconnects everyone using it."
                                    }
                                }
                            })
                        }
                    )
                }
            }
        }

        GroupLabel("What a connected AI can do here")
        GroupCard {
            holder.capabilities().filter { it.served }.forEachIndexed { i, row ->
                ListRow(row.label, subtitle = row.detail, first = i == 0, chevron = false)
            }
        }

        FooterNote(
            "Capabilities come from the tools this build really serves; a capability that is not wired in is not " +
                "listed. The USB and Wi-Fi switches live on the computer page.",
        )
    }
}

private fun masked(token: String?) = token?.let { ConnectInstructions.masked(it) } ?: "\u2026"

/** What to say after a local server start attempt that came with turning a remote path on. */
private fun startMessage(result: com.example.shiina.remoteapp.RemoteHostStart?): String = when (result) {
    null -> "Remote path turned on."
    is com.example.shiina.remoteapp.RemoteHostStart.Started -> "Remote path on; the local server is listening on port ${result.port}."
    is com.example.shiina.remoteapp.RemoteHostStart.AlreadyRunning -> "Remote path on; the local server was already listening on port ${result.port}."
    is com.example.shiina.remoteapp.RemoteHostStart.Refused -> "Remote path on, but the server refused to start: ${result.message}"
    is com.example.shiina.remoteapp.RemoteHostStart.BindFailed -> "Remote path on, but the server could not bind: ${result.message}"
}

private fun open(context: Context, url: String) {
    if (url.isBlank()) return
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Which grant an entry in the connected-AIs list can revoke. */
private enum class ConnectedAiKind { Oauth, Token }

/** One line of the connected-AIs list: a web AI's grant and an AI with its own token look the same to the user. */
private class ConnectedAi(val id: String, val kind: ConnectedAiKind, val label: String, val detail: String)

private fun connectedAis(oauth: List<OAuthClientInfo>, tokens: List<TokenClientInfo>): List<ConnectedAi> =
    oauth.map { client ->
        ConnectedAi(
            client.id,
            ConnectedAiKind.Oauth,
            client.name.ifBlank { "Authorized AI" },
            "${client.host} \u00b7 authorized with a code \u00b7 added ${agoLabel(client.approvedAt)}",
        )
    } + tokens.map { client ->
        ConnectedAi(
            client.id,
            ConnectedAiKind.Token,
            client.name.ifBlank { "Unnamed AI" },
            "${client.via.name} \u00b7 last used ${agoLabel(client.lastAt)}",
        )
    }

private fun agoLabel(atMs: Long): String {
    val minutes = ((System.currentTimeMillis() - atMs) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "just now"
        minutes < 60 -> "${minutes}m ago"
        minutes < 1440 -> "${minutes / 60}h ago"
        else -> "${minutes / 1440}d ago"
    }
}
