package com.example.shiina.core.screen.uistate

import com.example.shiina.core.prompt.Feedback

/**
 * The result rewritten for the model when a key in an action was rejected by the system for lacking injection permission (see [com.example.shiina.core.device.shell.KeyInjection]):
 * failures become the error code [REASON], stating plainly that the system refused and retrying will not help; successes (completed another way) get a reminder sentence.
 * [fix] is the remedy for the user (naming that vendor's switch, localized text), attached as-is for the model to pass on.
 */
object KeyInjectDenied {
    const val REASON = "key_inject_denied"

    fun annotate(r: ActionResult, fix: String?): ActionResult = when (r) {
        is ActionResult.Failed ->
            if (r.reason == "ref_expired") r
            else ActionResult.Failed(REASON, listOfNotNull(fix, r.hint).joinToString(" ").ifEmpty { null })
        is ActionResult.Ok -> r.copy(hint = listOfNotNull(r.hint, Feedback["key_inject_denied"], fix).joinToString(" "))
    }
}
