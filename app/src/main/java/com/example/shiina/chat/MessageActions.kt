package com.example.shiina.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.tasks.SaveAsTaskDialog
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/** Copy [text] with the real ClipboardManager (P55 Copy). */
fun copyToClipboard(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    cm.setPrimaryClip(ClipData.newPlainText("Shiina", text))
}

/**
 * P55 long-press menu for a chat bubble. Copy uses ClipboardManager; Quote
 * shows QuoteChip above the composer (state.quoteText); Select text wraps the
 * bubble in SelectionContainer.
 *
 * - Branch (assistant turn): [ChatState.branchFromMessage] copies turns up
 *   to this one into a new conversation.
 * - Retry / Re-ask (user turn): Retry [ChatState.retryMessage] resends in
 *   place; "Re-ask from here" [ChatState.branchRetryMessage] branches
 *   before this turn and pre-fills the new chat's draft (never sends).
 * Both branch actions are hidden while a task runs or the desk is speaking.
 * "Save as task" (P89) is offered only for the user's own non-blank text and
 * opens tasks.SaveAsTaskDialog, which saves via SavedTaskStore only.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MessageLongPress(
    msg: ChatMsg,
    state: ChatState,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    var menuOpen by remember(msg.id) { mutableStateOf(false) }
    var selecting by remember(msg.id) { mutableStateOf(false) }
    var savingTask by remember(msg.id) { mutableStateOf(false) }
    // IMP-092: transient Copy feedback (menu closes on tap, so the label
    // state lives on the long-press host until the next open).
    var copied by remember(msg.id) { mutableStateOf(false) }
    val branchBlocked = state.working
    Box {
        Box(
            Modifier.combinedClickable(
                // A tap while select-text is active exits it; otherwise no-op.
                onClick = { if (selecting) selecting = false },
                onLongClick = { menuOpen = true },
            ),
        ) {
            if (selecting) SelectionContainer { content() } else content()
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(if (copied) "Copied" else "Copy") },
                onClick = {
                    menuOpen = false
                    copyToClipboard(context, msg.text)
                    copied = true
                },
            )
            DropdownMenuItem(
                text = { Text("Quote") },
                onClick = { menuOpen = false; state.setQuote(msg.text) },
            )
            DropdownMenuItem(
                text = { Text("Select text") },
                onClick = { menuOpen = false; selecting = true },
            )
            // IMP-164: bookmark/pin this message (persisted per conversation).
            val conversationId = state.conversationId ?: "shiina-chat"
            val pinned = ChatPins.isPinned(context, conversationId, msg.id)
            DropdownMenuItem(
                text = { Text(if (pinned) "Unpin message" else "Pin message") },
                onClick = {
                    menuOpen = false
                    ChatPins.toggle(context, conversationId, msg.id)
                },
            )
            if (msg.role == Role.User) {
                DropdownMenuItem(
                    text = { Text("Edit") },
                    onClick = { menuOpen = false; state.editMessage(msg) },
                )
            }
            if (!branchBlocked && msg.role == Role.Assistant && msg.text.isNotBlank()) {
                DropdownMenuItem(
                    text = { Text("Regenerate") },
                    onClick = { menuOpen = false; state.regenerateMessage(msg) },
                )
            }
            if (!branchBlocked && msg.role == Role.Assistant) {
                DropdownMenuItem(
                    text = { Text("Branch from here") },
                    onClick = { menuOpen = false; state.branchFromMessage(msg) },
                )
            }
            if (msg.role == Role.User) {
                DropdownMenuItem(
                    text = { Text("Retry") },
                    onClick = { menuOpen = false; state.retryMessage(msg) },
                )
                if (!branchBlocked && msg.text.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text("Re-ask from here") },
                        onClick = { menuOpen = false; state.branchRetryMessage(msg) },
                    )
                }
            }
            if (msg.role == Role.User && pendingEditAvailable(state, msg)) {
                DropdownMenuItem(
                    text = { Text("Edit") },
                    onClick = { menuOpen = false; state.editPendingMessage(msg.id) },
                )
            }
            // P89: only the user's own words can become a saved task (Shiina gate).
            if (msg.role == Role.User && msg.text.isNotBlank()) {
                DropdownMenuItem(
                    text = { Text("Save as task") },
                    onClick = { menuOpen = false; savingTask = true },
                )
            }
        }
        if (savingTask) {
            SaveAsTaskDialog(
                messageText = msg.text,
                onDismiss = { savingTask = false },
                onSaved = { savingTask = false },
            )
        }
    }
}

private fun pendingEditAvailable(state: ChatState, msg: ChatMsg): Boolean =
    msg.id == state.pendingUserIdForEdit()

/** QuoteChip above the composer (P55). */
@Composable
fun QuoteChip(state: ChatState) {
    val c = LocalShiinaColors.current
    val quote = state.quoteText ?: return
    Surface(color = c.fill, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(3.dp).height(28.dp).clip(RoundedCornerShape(2.dp)).background(c.accent))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Quote", style = ShiinaType.Micro, color = c.accent)
                Text(quote.lineSequence().firstOrNull().orEmpty(), style = ShiinaType.Hint, color = c.ink2, maxLines = 2)
            }
            Icon(
                Icons.Filled.Close, contentDescription = "Remove quote", tint = c.ink3,
                modifier = Modifier.size(48.dp).combinedClickableCompat { state.cancelQuote() },
            )
        }
    }
}

/** EditMessageBanner: shown while a queued bubble is being edited (P55/P56). Cancel keeps its text/quote in the composer. */
@Composable
fun EditMessageBanner(state: ChatState) {
    val c = LocalShiinaColors.current
    if (state.editingMsgId == null) return
    Surface(color = c.warnSoft, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Editing message — sending replaces the queued one.", style = ShiinaType.Hint, color = c.ink, modifier = Modifier.weight(1f))
            Text(
                "Cancel edit", style = ShiinaType.Caption, color = c.warn,
                modifier = Modifier.heightIn(min = 48.dp).padding(6.dp).combinedClickableCompat {
                    state.cancelEdit()
                },
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = {})
