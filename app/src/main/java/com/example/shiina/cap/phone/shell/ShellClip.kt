package com.example.shiina.cap.phone.shell

/**
 * Decisions for clipboard swap-out and restore, without touching the system clipboard, for easy unit testing.
 * Reading the clipboard may be silently blocked by the system: the fetched content is empty while 'has content' and the clip description say otherwise. Then 'was already empty'
 * cannot be told apart from 'has content but unreadable', so always treat it as unreadable and never clear or overwrite it as if empty.
 */
internal object ShellClip {
    enum class Read {
        /** Truly empty (content, presence, and description all say none). */
        Empty,
        /** Content was read. */
        Has,
        /** Has content but unreadable. */
        Unreadable,
    }

    fun read(clipPresent: Boolean, hasPrimaryClip: Boolean, descriptionPresent: Boolean): Read = when {
        clipPresent -> Read.Has
        hasPrimaryClip || descriptionPresent -> Read.Unreadable
        else -> Read.Empty
    }

    /** The clipboard's current state before restore. */
    enum class Now { Ours, Empty, Other, Unreadable }

    enum class Restore {
        /** Put the user's original clip back. */
        PutBack,
        /** It was originally empty: clear Shiina's clip. */
        Clear,
        /** Leave it alone: the user copied something else midway, or it is unreadable now. */
        Leave,
    }

    /**
     * [priorEmpty] true means the swap-out read found it truly empty (an unreadable clipboard is never swapped out at all).
     * When someone else cleared the clipboard (say a system timed auto-clear) while it originally had content, restore anyway: an empty clipboard is not something the user freshly copied,
     * so restoring cannot clobber user content; not restoring would lose the user's original clip.
     */
    fun restore(priorEmpty: Boolean, now: Now): Restore = when (now) {
        Now.Ours -> if (priorEmpty) Restore.Clear else Restore.PutBack
        Now.Empty -> if (priorEmpty) Restore.Leave else Restore.PutBack
        Now.Other, Now.Unreadable -> Restore.Leave
    }
}
