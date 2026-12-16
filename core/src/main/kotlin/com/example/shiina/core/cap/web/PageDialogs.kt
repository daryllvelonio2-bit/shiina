package com.example.shiina.core.cap.web

import com.example.shiina.core.screen.uistate.PageDialog

/** Answering a page dialog: the browser waits for this reply before letting the page continue. Each implementation is called exactly once. */
interface DialogReply {
    /** OK; [text] only for input dialogs (prompt). */
    fun accept(text: String?)
    fun dismiss()
}

sealed interface DialogAnswer {
    /** No dialog is currently awaiting an answer. */
    data object NoDialog : DialogAnswer
    /** [textIgnored]: text was given, but this is not an input dialog, so the text went unused. */
    data class Answered(val dialog: PageDialog, val accepted: Boolean, val textIgnored: Boolean) : DialogAnswer
}

/**
 * A page dialog awaiting an answer on one tab (alert, confirm, prompt, leave-page confirmation).
 * Record it when it appears; never answer for the user: backgrounded or unhandled this step, it stays pending and visible at the next read until [answer] or [close].
 * Recording costs no thread: the browser merely pauses this page's scripts, the UI thread runs on.
 * A page shows one dialog at a time; if another arrives (another frame), the old one is answered as cancelled and only the new one remains. Thread-safe.
 */
class PageDialogs {
    private var pending: Pair<PageDialog, DialogReply>? = null

    /** The dialog awaiting an answer now; null when none. */
    val current: PageDialog? @Synchronized get() = pending?.first

    fun open(dialog: PageDialog, reply: DialogReply) {
        val old = synchronized(this) { pending.also { pending = dialog to reply } }
        old?.second?.dismiss()
    }

    /** Answer and clear it; does nothing when no dialog awaits. */
    fun answer(accept: Boolean, text: String?): DialogAnswer {
        val (dialog, reply) = synchronized(this) { pending.also { pending = null } } ?: return DialogAnswer.NoDialog
        val prompt = dialog.kind == PageDialog.PROMPT
        if (!accept) reply.dismiss()
        else reply.accept(if (prompt) text ?: dialog.defaultText.orEmpty() else null)
        return DialogAnswer.Answered(dialog, accept, textIgnored = text != null && (!prompt || !accept))
    }

    /** On tab close or navigation: answer as cancelled so the page never hangs. */
    fun close() {
        val old = synchronized(this) { pending.also { pending = null } }
        old?.second?.dismiss()
    }
}
