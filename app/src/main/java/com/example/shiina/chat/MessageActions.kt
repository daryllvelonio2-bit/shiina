package com.example.shiina.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.TextButton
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
import com.example.shiina.ui.components.clickOnlyGesture
import com.example.shiina.ui.components.menuTapGestures
import com.example.shiina.ui.components.rememberMenuGestureActions
import com.example.shiina.tasks.SaveAsTaskDialog
import com.example.shiina.settings.ProviderStore
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.theme.ShiinaIcons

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
 * "Try again from here" (#8) is the one entry for every re-ask path; the
 * small dialog under it keeps the exact former calls and hides the same
 * options the flat menu hid:
 * - User turn: "Send again here" [ChatState.retryMessage] resends in place;
 *   "New chat, edit first" [ChatState.branchRetryMessage] branches before
 *   this turn and pre-fills the new chat's draft (never sends).
 * - Assistant turn: "New chat · send again" [ChatState.regenerateMessage]
 *   branches before the answered turn and sends its words at once;
 *   "Branch from here" [ChatState.branchFromMessage] copies turns up to
 *   this answer into a new conversation (no send).
 * The branch options stay hidden while a task runs or the desk is speaking.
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
    var selecting by remember(msg.id) { mutableStateOf(false) }
    var savingTask by remember(msg.id) { mutableStateOf(false) }
    // #8: the one "Try again from here" entry opens this small chooser.
    var showTryAgain by remember(msg.id) { mutableStateOf(false) }
    // IMP-165: regenerate-with-model chooser (assistant bubbles only).
    var showRegenModels by remember(msg.id) { mutableStateOf(false) }
    // IMP-092: transient Copy feedback (menu closes on tap, so the label
    // state lives on the long-press host until the next open).
    var copied by remember(msg.id) { mutableStateOf(false) }
    // IMP-010: the menu anchor is the shared MenuGestureActions holder;
    // long-press opens it, every item dismisses before acting (below).
    val menuActions = rememberMenuGestureActions()
    val branchBlocked = state.working
    Box {
        Box(
            Modifier.menuTapGestures(
                actions = menuActions,
                id = msg.id,
                // A tap while select-text is active exits it; otherwise no-op.
                onTap = { if (selecting) selecting = false },
            ),
        ) {
            if (selecting) SelectionContainer { content() } else content()
        }
        DropdownMenu(expanded = menuActions.isOpen(msg.id), onDismissRequest = { menuActions.dismiss() }) {
            DropdownMenuItem(
                text = { Text(if (copied) "Copied" else "Copy") },
                onClick = {
                    menuActions.dismiss()
                    copyToClipboard(context, msg.text)
                    copied = true
                },
            )
            DropdownMenuItem(
                text = { Text("Quote") },
                onClick = { menuActions.dismiss(); state.setQuote(msg.text) },
            )
            DropdownMenuItem(
                text = { Text("Select text") },
                onClick = { menuActions.dismiss(); selecting = true },
            )
            // IMP-164: bookmark/pin this message (persisted per conversation).
            // Route through ChatState so the screen recomposes (pinned chip,
            // filter, search matches) instead of keeping a stale snapshot.
            @Suppress("UNUSED_EXPRESSION") state.chatPinsRevision
            val conversationId = state.conversationId ?: "shiina-chat"
            val pinned = ChatPins.isPinned(context, conversationId, msg.id)
            DropdownMenuItem(
                text = { Text(if (pinned) "Unpin message" else "Pin message") },
                onClick = {
                    menuActions.dismiss()
                    state.toggleMessagePin(context, conversationId, msg.id)
                },
            )
            // IMP-165: one Edit entry — queued bubbles withdraw-and-edit,
            // sent bubbles edit in place (handled inside editMessage).
            if (msg.role == Role.User) {
                DropdownMenuItem(
                    text = { Text("Edit") },
                    onClick = { menuActions.dismiss(); state.editMessage(msg) },
                )
            }
            // #8: one entry for every re-ask path. Which buttons the dialog
            // shows keeps the former flat-menu guards exactly (role + text
            // + working) — only the labels and the nesting changed.
            val canTryAgain =
                (msg.role == Role.User && msg.text.isNotBlank()) ||
                    (msg.role == Role.Assistant && msg.text.isNotBlank() && !branchBlocked)
            if (canTryAgain) {
                DropdownMenuItem(
                    text = { Text("Try again from here") },
                    onClick = { menuActions.dismiss(); showTryAgain = true },
                )
            }
            if (msg.role == Role.Assistant && !branchBlocked) {
                DropdownMenuItem(
                    text = { Text("Regenerate") },
                    onClick = { menuActions.dismiss(); state.regenerateMessage(msg) },
                )
                DropdownMenuItem(
                    text = { Text("Regenerate with model…") },
                    onClick = { menuActions.dismiss(); showRegenModels = true },
                )
                DropdownMenuItem(
                    text = { Text("Branch from here") },
                    onClick = { menuActions.dismiss(); state.branchFromMessage(msg) },
                )
            }
            // P89: only the user's own words can become a saved task (Shiina gate).
            if (msg.role == Role.User && msg.text.isNotBlank()) {
                DropdownMenuItem(
                    text = { Text("Save as task") },
                    onClick = { menuActions.dismiss(); savingTask = true },
                )
            }
        }
        if (showTryAgain) {
            val colors = LocalShiinaColors.current
            AlertDialog(
                onDismissRequest = { showTryAgain = false },
                containerColor = colors.surface,
                title = { Text("Try again from here", style = ShiinaType.Title, color = colors.ink) },
                text = {
                    Column {
                        if (msg.role == Role.User) {
                            Text(
                                "Send again here — this chat keeps everything and sends your message again.",
                                style = ShiinaType.Body,
                                color = colors.ink2,
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { showTryAgain = false; state.retryMessage(msg) }) {
                                Text("Send again here", color = colors.accent)
                            }
                            if (!branchBlocked && msg.text.isNotBlank()) {
                                Text(
                                    "New chat, edit first — starts a copy of this chat from before your message, with your words in the draft for you to change (nothing is sent yet).",
                                    style = ShiinaType.Body,
                                    color = colors.ink2,
                                )
                                Spacer(Modifier.height(8.dp))
                                TextButton(onClick = { showTryAgain = false; state.branchRetryMessage(msg) }) {
                                    Text("New chat, edit first", color = colors.accent)
                                }
                            }
                        } else {
                            Text(
                                "Regenerate — asks the same question again in this chat; the new answer becomes alternative 2 under < 1/2 >.",
                                style = ShiinaType.Body,
                                color = colors.ink2,
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { showTryAgain = false; state.regenerateMessage(msg) }) {
                                Text("Regenerate", color = colors.accent)
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "New chat · send again — starts a copy of this chat from before this answer and asks the same question again right away.",
                                style = ShiinaType.Body,
                                color = colors.ink2,
                            )
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { showTryAgain = false; state.branchCopyAndResend(msg) }) {
                                Text("New chat · send again", color = colors.accent)
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showTryAgain = false }) { Text("Close", color = colors.ink) }
                },
            )
        }
        if (savingTask) {
            SaveAsTaskDialog(
                messageText = msg.text,
                onDismiss = { savingTask = false },
                onSaved = { savingTask = false },
            )
        }
        // IMP-165: regenerate with a different model for this retry only.
        // The list is the saved providers' models (the same pool the
        // composer's model choice resolves from); an unknown pick simply
        // falls back in resolveForSend, so nothing here can break a send.
        if (showRegenModels) {
            val colors = LocalShiinaColors.current
            val models = remember(context) {
                runCatching { ProviderStore.load(context) }.getOrDefault(emptyList())
                    .flatMap { p -> p.models.map { m -> p.name to m } }
            }
            AlertDialog(
                onDismissRequest = { showRegenModels = false },
                containerColor = colors.surface,
                title = { Text("Regenerate with model", style = ShiinaType.Title, color = colors.ink) },
                text = {
                    Column {
                        if (models.isEmpty()) {
                            Text(
                                "No saved provider models yet — add one in Settings, or use plain Regenerate.",
                                style = ShiinaType.Body, color = colors.ink2,
                            )
                        } else {
                            Text(
                                "The retry runs on the picked model only; your chat's model choice stays as is.",
                                style = ShiinaType.Body, color = colors.ink2,
                            )
                            Spacer(Modifier.height(8.dp))
                            models.take(12).forEach { (provider, model) ->
                                TextButton(onClick = {
                                    showRegenModels = false
                                    state.regenerateMessage(msg, model = model)
                                }) {
                                    Text("$model · $provider", color = colors.accent)
                                }
                            }
                        }
                    }
                },
                confirmButton = {},
                dismissButton = {
                    TextButton(onClick = { showRegenModels = false }) { Text("Close", color = colors.ink) }
                },
            )
        }
    }
}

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
                ShiinaIcons.Close, contentDescription = "Remove quote", tint = c.ink3,
                modifier = Modifier.size(48.dp).clickOnlyGesture { state.cancelQuote() },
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
            Text("Editing message — sending creates a new version under < n/m >; the original stays here.", style = ShiinaType.Hint, color = c.ink, modifier = Modifier.weight(1f))
            Text(
                "Cancel edit", style = ShiinaType.Caption, color = c.warn,
                modifier = Modifier.heightIn(min = 48.dp).padding(6.dp).clickOnlyGesture {
                    state.cancelEdit()
                },
            )
        }
        Spacer(Modifier.height(2.dp))
    }
}
