package com.example.shiina.memory

import androidx.compose.runtime.Composable
import com.example.shiina.core.learn.memory.RecordScope

/**
 * P5 memory folder browser clipboard: cut state for the scoped-record
 * browser (now a section of the one Memory page — checklist #46).
 * Folder = a scope (global / one session) or a user subfolder inside one.
 * Move = cut to the in-memory clipboard; Paste = move into this folder
 * (another scope/folder allowed). Clipboard lives here (survives
 * navigation, not process death) so a cut in one home pastes in the
 * other. Folder cut/paste is inline: the former folder page's
 * "Paste to session…" picker dialog is replaced by the inline
 * [MoveToMenuItems] session list on the ⋯ menu — picking a session
 * pastes the cut there directly; "Paste here" pastes into the current
 * scope/folder.
 */
object MemoryClipboard {
    sealed interface Cut {
        data class Record(val from: RecordScope, val folder: String, val id: String) : Cut
        data class FolderCut(val from: RecordScope, val folder: String) : Cut
    }
    @Volatile var cut: Cut? = null
    @Volatile var revision = 0
}

/**
 * Memory folder browser route alias (checklist #46): the former
 * standalone folder page is now the scoped-record browser section of
 * the one Memory page ([MemoryRoot]) opened at the requested scope —
 * "global" or "session:<id>" (blank session id is refused by the host
 * guard in ShiinaApp). Kept as a mount so drawer "open session memory"
 * and deep links land on the same single home instead of a second
 * memory surface with overlapping CRUD dialogs.
 */
@Composable
fun MemoryFolderRoot(
    scopeWire: String,
    onBack: () -> Unit,
    onOpenFolder: (String) -> Unit = {},
    onOpenSessionMemory: (String) -> Unit = {},
) {
    val scope = RecordScope.parse(scopeWire.ifBlank { "global" })
    MemoryRoot(onBack = onBack, initialScope = scope)
}
