package com.example.shiina.keepalive

import com.example.shiina.diagnostics.DiagLog

import com.example.shiina.cap.phone.shell.AppsAfterTask
import com.example.shiina.core.screen.uistate.AfterTaskMarks
import com.example.shiina.diagnostics.AgentScreenLog
import com.example.shiina.shell.IShiinaShell

/**
 * P32 — task-end app disposition (Shiina `task/AppsAfterTaskEnd.kt` mirror):
 * hand the model's keep/close marks (`phone_app_after_task`, collected in
 * core [AfterTaskMarks] on the run's screen port) to the helper's
 * `finishDisplay`, which sorts every task on the agent's display by the
 * shell-side rules ([AppsAfterTask]: marked wins; unmarked-but-playing
 * closes; otherwise kept on the main screen behind the user's view).
 * Call this *before* unmuting the task's apps (`AppMuter.restoreAll`): a
 * still-playing app must be closed while it is still muted, not suddenly
 * audible. The display itself is process-wide and stays up; whatever is
 * sorted off it leaves no leftover occupying the agent screen, so the next
 * task (or the preview) never shows a previous task's page.
 *
 * Honest scope for Shiina's accessibility (main-screen) port: there is no
 * agent display to finish, so hosts on that path must not call this —
 * apps simply stay where the task left them on the user's own screen, and
 * close marks have no executor there. This object is for the helper
 * virtual-display path: a null shell, a negative display id, or a helper
 * failure all degrade to "closed with the display" wording (the display
 * release that follows in run teardown closes whatever is on it), never
 * a claimed keep.
 */
object AppsAfterTaskEnd {

    private const val TAG = "ShiinaAppsAfterTask"

    /** This process's most recent task-end sort, diagnostics counts only; null before the first. */
    @Volatile
    var lastLine: String? = null
        private set

    data class Outcome(val kept: List<String>, val closed: List<String>, val note: String?) {
        /** One run-record line: kept keys, closed keys with reasons, and the helper note. */
        val detail: String
            get() = listOfNotNull(
                "kept ${kept.joinToString(",").ifEmpty { "-" }}",
                "closed ${closed.joinToString(",").ifEmpty { "-" }}",
                note,
            ).joinToString("; ")

        val diagnostics: String get() = AppsAfterTask.diagnosticsLine(kept.size, closed, note)
    }

    /**
     * Sort [displayId]'s apps by [marks] through [shell] (live helper, may
     * be null). Returns the honest outcome either way and records it in
     * [lastLine]; never throws into run teardown.
     */
    fun finish(shell: IShiinaShell?, displayId: Int, marks: AfterTaskMarks?): Outcome {
        val keepKeys = marks?.keepKeys().orEmpty()
        val closeKeys = marks?.closeKeys().orEmpty()
        if (shell == null || displayId < 0) {
            AgentScreenLog.record(
                "finish_display",
                "display=$displayId shell=${shell != null} keep=$keepKeys close=$closeKeys -> no sort (closed with display)",
            )
            return Outcome(emptyList(), emptyList(), "closed with the display (helper did not sort them)")
                .also { lastLine = it.diagnostics }
        }
        val keep = keepKeys.toTypedArray()
        val close = closeKeys.toTypedArray()
        val result = try {
            shell.finishDisplay(displayId, keep, close)
        } catch (t: Throwable) {
            DiagLog.warn(TAG, "finishDisplay failed; apps close with the display", t)
            AgentScreenLog.record("finish_display", "display=$displayId keep=$keepKeys close=$closeKeys -> threw: ${t.message}")
            null
        }
        val outcome = if (result == null) {
            Outcome(emptyList(), emptyList(), "closed with the display (helper did not sort them)")
        } else {
            Outcome(
                result.getStringArray(AppsAfterTask.KEY_KEPT)?.toList().orEmpty(),
                result.getStringArray(AppsAfterTask.KEY_CLOSED)?.toList().orEmpty(),
                result.getString(AppsAfterTask.KEY_NOTE),
            )
        }
        lastLine = outcome.diagnostics
        AgentScreenLog.record(
            "finish_display",
            "display=$displayId keep=$keepKeys close=$closeKeys -> kept=${outcome.kept} closed=${outcome.closed} note=${outcome.note}",
        )
        return outcome
    }
}
