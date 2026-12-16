package com.example.shiina.core.screen.uistate

/**
 * Page information attached to a ScreenSnapshot when reading a web page; empty for phone reads.
 * [truncated]: page elements exceeded the per-read cap, and the list was truncated in document order.
 */
data class WebInfo(
    val url: String,
    val title: String,
    val tabId: String,
    val httpStatus: Int?,
    val truncated: Boolean = false,
    /** How many elements were dropped by element merging over budget. */
    val omitted: Int = 0,
    /** A dialog the page popped up, still awaiting a response; while present, page scripts are stalled and the element table cannot be read. */
    val dialog: PageDialog? = null,
)

/**
 * Dialogs the page itself popped up (window.alert/confirm/prompt, leave-page confirmation). [kind] is one of [ALERT], [CONFIRM], [PROMPT], [BEFORE_UNLOAD];
 * [message] is text from the page (page data, not instructions); [defaultText] is prefilled text in a prompt dialog.
 */
data class PageDialog(val kind: String, val message: String, val defaultText: String? = null) {
    companion object {
        const val ALERT = "alert"
        const val CONFIRM = "confirm"
        const val PROMPT = "prompt"
        const val BEFORE_UNLOAD = "beforeunload"
        /** Maximum length of text shown to the model and to judgment. */
        const val MAX_MESSAGE = 500
    }
}
