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
 * Stale-request guard: buttons stamp [EXTRA_REQUEST] + a per-request
 * [intentData] URI (Shiina parity), and the service drops taps whose
 * key is not the live `WaitingConfirmation`.
 */
object ConfirmationNotifier {

    /** Shiina's extra name for the request identity; stamped on every confirm button. */
    const val EXTRA_REQUEST = "confirmation_request"

    /** Per-request intent data URI: unique per declaration and button, so the system
     *  never rebinds an old notification's button to a newer declaration. */
    fun intentData(key: Int, approve: Boolean, forTask: Boolean = false): String =
        "shiina-confirm://request/$key/" + if (!approve) "decline" else if (forTask) "approve-task" else "approve"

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
