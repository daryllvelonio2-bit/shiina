package com.example.shiina.task

import android.content.Context
import com.example.shiina.core.agent.TaskState
import com.example.shiina.core.safety.gate.ConfirmationCopy
import com.example.shiina.core.safety.gate.ConfirmationRequest

/**
 * P31 — confirmation wording for cards/notifications (Mika's
 * `task/ConfirmationNotifier.kt`): the safe app-label read over
 * model-written fields, the collapsed title and the expanded detail,
 * both via core [ConfirmationCopy] (field sanitisation lives there).
 * [TaskNotifications] builds the actual notification around these.
 *
 * Not ported from Mika: the stale-request guard (`EXTRA_REQUEST` +
 * per-request intent data) that drops taps on superseded confirmation
 * notifications — Shiina's confirm intents carry only the run key.
 * Carried on the polish list with that exact gap named.
 */
object ConfirmationNotifier {

    /** Mika's extra name for the request identity; reserved for the stale-tap guard above. */
    const val EXTRA_REQUEST = "confirmation_request"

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

    /** Identity of one WaitingConfirmation instance (Mika requestKey). */
    fun requestKey(state: TaskState.WaitingConfirmation): Int = System.identityHashCode(state)
}
