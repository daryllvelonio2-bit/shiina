package com.example.shiina.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.TopBar
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Assistant panel (P235) — the "ShiinaAssistActivity-equivalent" surface that
 * opens on long-press-power when Shiina is the default assistant.
 *
 * Every piece of content is host-supplied and honest when absent:
 * - current screen text comes only from [screenTextProvider]; null (the
 *   default) shows "current screen text is not available" — Android gives
 *   assistant sessions no screen capture, and this panel never screenshots
 *   or guesses what is on screen;
 * - sending goes only through [onSendToChat]; a null host (or a host that
 *   returns null) shows "No model connected" and keeps the typed text in
 *   the box — the panel never invents a reply.
 *
 * Hosts wire this as `AssistPanelRoot(onBack, AssistPanelHolder.onSendToChat,
 * AssistPanelHolder.screenTextProvider)` — or pass live lambdas directly;
 * the defaults fall back to whatever [AssistPanelHolder] currently holds.
 */
@Composable
fun AssistPanelRoot(
    onBack: () -> Unit = { AssistPanelHolder.onBack?.invoke() },
    onSendToChat: ((String) -> String?)? = AssistPanelHolder.onSendToChat,
    screenTextProvider: (() -> String?)? = AssistPanelHolder.screenTextProvider,
) {
    val c = LocalShiinaColors.current
    var draft by remember { mutableStateOf("") }
    var replyLine by remember { mutableStateOf<String?>(null) }
    var statusLine by remember { mutableStateOf<String?>(null) }

    // Read the screen text once per composition: the provider is a host
    // callback (may touch the accessibility tree); null = honest unavailable.
    val screenText = remember(screenTextProvider) {
        runCatching { screenTextProvider?.invoke() }.getOrNull()
    }

    Column(
        modifier = Modifier.fillMaxSize().background(c.bg)
            .statusBarsPadding().navigationBarsPadding(),
    ) {
        TopBar(title = "Shiina assistant", onBack = onBack)

        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            GroupLabel("Current screen")
            GroupCard {
                Text(
                    screenText?.takeIf { it.isNotBlank() }
                        ?: "Current screen text is not available. Shiina only shows screen text a host explicitly provides — it cannot capture another app's screen.",
                    style = ShiinaType.Body,
                    color = if (screenText.isNullOrBlank()) c.ink3 else c.ink,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }

            GroupLabel("Ask Shiina")
            GroupCard {
                BasicTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    textStyle = ShiinaType.Body.copy(color = c.ink),
                    cursorBrush = SolidColor(c.accent),
                    decorationBox = { inner ->
                        if (draft.isEmpty()) {
                            Text("Message Shiina…", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    },
                )
            }

            Spacer(Modifier.height(12.dp))
            ShiinaButton(
                text = "Send to chat",
                onClick = {
                    val text = draft.trim()
                    when {
                        text.isEmpty() -> statusLine = "Type a message first."
                        onSendToChat == null -> {
                            replyLine = null
                            statusLine = "No model connected — connect a provider in Settings → Providers, then this will send to chat."
                        }
                        else -> {
                            val reply = runCatching { onSendToChat(text) }.getOrNull()
                            if (reply == null) {
                                replyLine = null
                                statusLine = "The connected model gave no reply."
                            } else {
                                replyLine = reply
                                statusLine = null
                                draft = ""
                            }
                        }
                    }
                },
                large = true,
            )
            Spacer(Modifier.height(8.dp))

            if (replyLine != null) {
                GroupCard {
                    Text(
                        replyLine!!,
                        style = ShiinaType.Body,
                        color = c.ink,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    )
                }
            }
            if (statusLine != null) {
                Text(
                    statusLine!!,
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
            }
            if (!ShiinaRecognitionService.engineWired) {
                Text(
                    ShiinaRecognitionService.UNSUPPORTED_MESSAGE,
                    style = ShiinaType.Caption,
                    color = c.ink3,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                )
            }
        }
    }
}
