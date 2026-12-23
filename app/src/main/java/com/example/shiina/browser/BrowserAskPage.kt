package com.example.shiina.browser
import com.example.shiina.ui.theme.ShiinaIcons

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * Ask-about-this-page (P133): the overlay ask bar, the page panel, the page
 * task card and its paused banner.
 *
 * The surface owns the open/paused state; this file owns the wording and
 * the pure draft builder. Submitting a question hands the host
 * ([BrowserSurface.onAskPage]) a draft of the form built by [askDraft] —
 * the host puts it in the chat composer and returns there, so the agent
 * answers with the page in context. Nothing here reads the page itself;
 * the digest path (WebPort) stays the only page reader.
 */
object AskPage {
    fun askDraft(title: String, url: String, question: String): String {
        val q = question.trim()
        val head = listOfNotNull(
            title.trim().takeIf { it.isNotBlank() }?.let { "About this page: $it" },
            url.trim().takeIf { it.isNotBlank() },
        ).joinToString("\n")
        return if (head.isBlank()) q else if (q.isBlank()) head else "$head\n\n$q"
    }

    /** Pure: one-line label for the page task card. */
    fun taskLabel(title: String, url: String): String =
        title.trim().ifBlank { url.trim() }.ifBlank { "Page" }

    /** Pure: paused-banner text. */
    fun pausedText(title: String): String =
        "Paused on ${title.trim().ifBlank { "this page" }} — Shiina is not acting here."
}

/** Slim ask bar pinned above the page (tap the field, type, send). */
@Composable
fun AskBar(
    draft: String,
    onDraftChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onOpenPanel: () -> Unit,
) {
    val colors = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.surface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                .background(colors.fill).padding(horizontal = 12.dp, vertical = 8.dp)
                // Checklist #23: tapping the field area opens the panel
                // (page identity + pause) — no separate "Panel" hop needed.
                .clickable { onOpenPanel() },
        ) {
            BasicTextField(
                value = draft,
                onValueChange = onDraftChange,
                singleLine = true,
                textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
                cursorBrush = SolidColor(colors.accent),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    if (draft.isEmpty()) {
                        Text("Ask about this page…", style = ShiinaType.Body, color = colors.ink3)
                    }
                    inner()
                },
            )
        }
        Spacer(Modifier.width(4.dp))
        IconButton(onClick = onSubmit, enabled = draft.isNotBlank()) {
            Icon(
                Icons.AutoMirrored.Filled.Send, contentDescription = "Ask",
                tint = if (draft.isNotBlank()) colors.accent else colors.ink3,
            )
        }
        TextButton(onClick = onOpenPanel) {
            Text("Panel", color = colors.accent, style = ShiinaType.Caption)
        }
    }
}

/** Banner shown over the page while its task is paused. */
@Composable
fun AskPausedBanner(title: String, onResume: () -> Unit, onClose: () -> Unit) {
    val colors = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.warnSolid.copy(alpha = 0.92f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(ShiinaIcons.Pause, contentDescription = null, tint = colors.surface, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            AskPage.pausedText(title),
            style = ShiinaType.Caption, color = colors.surface,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onResume) { Text("Resume", color = colors.surface) }
        IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
            Icon(Icons.Filled.Close, contentDescription = "Close paused page", tint = colors.surface, modifier = Modifier.size(16.dp))
        }
    }
}

/** The page task card: title/url plus pause/resume and close controls. */
@Composable
fun PageTaskCard(
    title: String,
    url: String,
    paused: Boolean,
    onTogglePause: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalShiinaColors.current
    val host = BrowserSitePrefs.hostOf(url) ?: ""
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(colors.surface).padding(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    AskPage.taskLabel(title, url),
                    style = ShiinaType.BodyStrong, color = colors.ink, maxLines = 1,
                )
                if (host.isNotBlank()) {
                    Text(host, style = ShiinaType.Caption, color = colors.ink3, maxLines = 1)
                }
            }
            IconButton(onClick = onTogglePause) {
                Icon(
                    if (paused) Icons.Filled.PlayArrow else ShiinaIcons.Pause,
                    contentDescription = if (paused) "Resume page task" else "Pause page task",
                    tint = colors.accent,
                )
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Filled.Close, contentDescription = "Close", tint = colors.ink3)
            }
        }
        Text(
            if (paused) "Paused — Shiina will not act on this page until you resume."
            else "Active — questions about this page go to Shiina chat with the page attached.",
            style = ShiinaType.Caption, color = colors.ink3,
        )
        if (url.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(url, style = ShiinaType.Micro, color = colors.ink3, maxLines = 1)
        }
    }
}

/** The ask panel: the current page identity plus the question box. */
@Composable
fun AskPagePanel(
    title: String,
    url: String,
    draft: String,
    onDraftChange: (String) -> Unit,
    paused: Boolean,
    onTogglePause: () -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = LocalShiinaColors.current
    Column(
        modifier = Modifier.fillMaxWidth().background(colors.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Ask about this page", style = ShiinaType.Title, color = colors.ink)
                Text(
                    AskPage.taskLabel(title, url),
                    style = ShiinaType.Caption, color = colors.ink3, maxLines = 1,
                )
            }
            TextButton(onClick = onTogglePause) {
                Text(if (paused) "Resume" else "Pause", color = colors.accent)
            }
            IconButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = "Close ask panel", tint = colors.ink3)
            }
        }
        AskBar(draft = draft, onDraftChange = onDraftChange, onSubmit = onSubmit, onOpenPanel = {})
        Text(
            "Your question opens in Shiina chat with this page attached. Shiina reads the page itself; nothing is typed into the site.",
            style = ShiinaType.Caption, color = colors.ink3,
        )
    }
}
