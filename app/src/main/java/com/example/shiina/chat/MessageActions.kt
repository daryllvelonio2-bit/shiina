package com.example.shiina.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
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
 * bubble in SelectionContainer; Retry resends the user text via
 * [ChatState.retryMessage]. Branch is omitted: ConversationStore has no
 * branch/fork API (checked — only create/rename/delete/turns append).
 * Edit/withdraw is offered only for the still-queued pending bubble.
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
    Box {
        Box(
            Modifier.combinedClickable(
                onClick = {},
                onLongClick = { menuOpen = true },
            ),
        ) {
            if (selecting) SelectionContainer { content() } else content()
        }
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text("Copy") },
                onClick = { menuOpen = false; copyToClipboard(context, msg.text) },
            )
            DropdownMenuItem(
                text = { Text("Quote") },
                onClick = { menuOpen = false; state.setQuote(msg.text) },
            )
            DropdownMenuItem(
                text = { Text("Select text") },
                onClick = { menuOpen = false; selecting = true },
            )
            if (msg.role == Role.User) {
                DropdownMenuItem(
                    text = { Text("Retry") },
                    onClick = { menuOpen = false; state.retryMessage(msg) },
                )
            }
            if (msg.role == Role.User && pendingEditAvailable(state, msg)) {
                DropdownMenuItem(
                    text = { Text("Edit") },
                    onClick = { menuOpen = false; state.editPendingMessage(msg.id) },
                )
            }
            // P89: only the user's own words can become a saved task (Mika gate).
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
            Box(Modifier.width(3.dp).height(28.dp).clip(RoundedCornerShape(2.dp)).border(0.dp, c.accent))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text("Quote", style = ShiinaType.Micro, color = c.accent)
                Text(quote.lineSequence().firstOrNull().orEmpty(), style = ShiinaType.Hint, color = c.ink2, maxLines = 2)
            }
            Icon(
                Icons.Filled.Close, contentDescription = "Remove quote", tint = c.ink3,
                modifier = Modifier.size(18.dp).combinedClickableCompat { state.cancelQuote() },
            )
        }
    }
}

/** EditMessageBanner: shown while a queued bubble is being edited (P55). Tap withdraws it again. */
@Composable
fun EditMessageBanner(state: ChatState) {
    val c = LocalShiinaColors.current
    if (state.editingMsgId == null) return
    Surface(color = c.warnSoft, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Editing message — sending replaces the queued one.", style = ShiinaType.Hint, color = c.ink, modifier = Modifier.weight(1f))
            Text(
                "Withdraw", style = ShiinaType.Caption, color = c.warn,
                modifier = Modifier.padding(6.dp).combinedClickableCompat {
                    state.editingMsgId?.let { state.withdrawPending(it) }
                },
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier =
    this.combinedClickable(onClick = onClick, onLongClick = {})
