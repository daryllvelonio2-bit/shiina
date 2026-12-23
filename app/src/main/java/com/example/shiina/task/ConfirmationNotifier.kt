package com.example.shiina.task

import android.content.Context
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.safety.gate.ConfirmationCopy
import com.example.shiina.core.safety.gate.ConfirmationRequest

/**
 * P31 — confirmation wording for cards/notifications (Shiina's
 * `task/ConfirmationNotifier.kt`): the safe app-label read over
 * model-written fields, the collapsed title and the expanded detail,
 * both via core [ConfirmationCopy] (field sanitisation lives there).
 * [TaskNotifications] builds the actual notification around these.
 *
 * Stale-request guard: buttons stamp [EXTRA_REQUEST] + [EXTRA_ASK_ID] + a
 * per-request [intentData] URI (Shiina parity), and the service drops taps
 * whose key/askId is not the live `WaitingConfirmation` (IMP-129). The
 * runner's askId (a fresh UUID per ask in core `UserExchange`) is the
 * authoritative identity; the request key stays as a secondary stamp for
 * intents built without a runner askId. Reply (WaitingInput) intents are
 * stamped the same way via [EXTRA_ASK_ID] + [replyData].
 */
object ConfirmationNotifier {

    /** Shiina's extra name for the request identity; stamped on every confirm button. */
    const val EXTRA_REQUEST = "confirmation_request"

    /** IMP-129: the runner askId (`ChatLoopRunner.activeAskId()`, a per-ask
     *  UUID from core) stamped on confirm/reply intents. A tap carrying a
     *  superseded askId is dropped by `TaskRunControl` instead of resolving
     *  the newer ask. */
    const val EXTRA_ASK_ID = "confirmation_ask_id"

    /** Per-request intent data URI: unique per declaration and button, so the system
     *  never rebinds an old notification's button to a newer declaration.
     *  When [askId] is given it is appended, making the URI unique per ask
     *  even if two declarations share an identity hash. */
    /** Percent-encodes the few chars that would break the data URI (no android Uri dependency). */
    private fun encodeAskId(raw: String): String = buildString {
        for (ch in raw) when (ch) {
            '%' -> append("%25"); '/' -> append("%2F"); '?' -> append("%3F"); '#' -> append("%23"); ' ' -> append("%20")
            else -> append(ch)
        }
    }

    fun intentData(key: Int, approve: Boolean, forTask: Boolean = false, askId: String? = null): String =
        "shiina-confirm://request/$key/" +
            (if (!approve) "decline" else if (forTask) "approve-task" else "approve") +
            askId?.let { "/" + encodeAskId(it) }.orEmpty()

    /** IMP-129: per-ask data URI for the WaitingInput Reply action, so a
     *  superseded notification's reply PendingIntent is never rebound to a
     *  newer ask. Null askId yields a generic (unstamped) URI. */
    fun replyData(askId: String?): String =
        "shiina-confirm://reply/" + (askId?.let { encodeAskId(it) } ?: "generic")

    /** Stale-tap predicate: a stamped askId that is not the live askId is
     *  stale. Unstamped intents (legacy callers) pass. */
    fun askMatches(expectedAskId: String?, activeAskId: String?): Boolean =
        expectedAskId == null || expectedAskId == activeAskId

    /** Display name for a confirmation's app: package label, else the package name. */
    fun appLabel(context: Context, packageName: String): String = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString().ifBlank { packageName }
    }.getOrDefault(packageName)

    /** Collapsed one-line title (core ConfirmationCopy). */
    fun title(request: ConfirmationRequest): String = ConfirmationCopy.title(request)

    /** Expanded big text (core ConfirmationCopy.detail), app label resolved here. */
    fun detail(context: Context, request: ConfirmationRequest): String =
        ConfirmationCopy.detail(request, appLabel(context, request.app))

    /** Identity of one WaitingConfirmation instance (Shiina requestKey). */
    fun requestKey(state: TaskState.WaitingConfirmation): Int = System.identityHashCode(state)
}
