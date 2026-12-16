package com.example.shiina.core.frontdesk

/** The front desk's task board: lists the tasks dispatched in this conversation as a few lines, put into the front desk's context every turn so it can talk from it without looking things up itself. */
object DeskBoard {
    /** One line per task: id, title, state (with queue position when queued), and progress; null when there are no tasks. */
    fun render(views: List<DeskTaskView>): String? = views.takeIf { it.isNotEmpty() }?.joinToString("\n") { view ->
        val state = when (view.state) {
            DeskTaskPhase.Queued -> view.position?.let { "queued (position $it)" } ?: "queued"
            else -> word(view.state)
        }
        listOfNotNull("- task_id ${view.taskId}", view.title, state, progress(view), need(view.need)).joinToString(" · ")
    }

    /**
     * The thing waiting on the user is listed verbatim (the question, what to take over, or the
     * prerequisite to handle first; including options when present): progress lines strip quotes
     * and truncate to 40 chars, but a quoted button name in a question, like "Enable", is exactly
     * what the user is told to follow, so stripping it would leave the front desk guessing
     * (on a real device, case 27e: it was paraphrased as going to turn it on in system settings).
     */
    private fun need(need: DeskNeed?): String? {
        val prompt = need?.prompt?.take(DESK_RESULT_MAX_CHARS) ?: return null
        val options = need.options?.takeIf { it.isNotEmpty() }?.joinToString(" | ", " (options: ", ")").orEmpty()
        return "waiting on the user for: $prompt$options"
    }

    /** For running and needs-you tasks, list the most recent progress lines (oldest first); for other states, only the current line. */
    private fun progress(view: DeskTaskView): String? = when (view.state) {
        DeskTaskPhase.Running, DeskTaskPhase.NeedsYou -> view.recent.takeIf { it.isNotEmpty() }?.joinToString(" → ") ?: view.line
        else -> view.line
    }

    private fun word(phase: DeskTaskPhase): String = when (phase) {
        DeskTaskPhase.Running -> "running"
        DeskTaskPhase.Queued -> "queued"
        DeskTaskPhase.NeedsYou -> "needs_you"
        DeskTaskPhase.Done -> "done"
        DeskTaskPhase.Failed -> "failed"
        DeskTaskPhase.Cancelled -> "cancelled"
    }
}
