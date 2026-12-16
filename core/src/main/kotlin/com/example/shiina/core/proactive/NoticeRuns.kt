package com.example.shiina.core.proactive

import com.example.shiina.core.general.NOTICES_READ
import com.example.shiina.core.learn.memory.TaskMemory
import com.example.shiina.core.learn.memory.TaskMemoryRecorder
import com.example.shiina.core.run.record.RunEvent

/**
 * Whether one run read notifications, and if so what the cross-session summary keeps. Pure functions.
 *
 * "Read" means the notification's original text reached the model: this run called notices_read, or this conversation contains a turn with a notification reminder
 * ([com.example.shiina.core.agent.NoticeTurn], whose original text is in the context above). Merely carrying a summary "from notifications" at start
 * ([ObservedContext]) does not count -- otherwise almost every task would count under non-conservative tiers and the summary would amount to disabled.
 */
object NoticeRuns {
    /** [noticeTurnInContext]: this conversation contains a turn with a notification reminder. */
    fun readNotices(events: List<RunEvent>, noticeTurnInContext: Boolean): Boolean =
        noticeTurnInContext || events.any { it is RunEvent.Activity && it.label == NOTICES_READ }

    /**
     * What this run's cross-session summary ([TaskMemoryRecorder.record]'s entry) should be stored as: if notifications were read, the conclusion keeps only the outcome word,
     * not the answer or reasoning text -- the answer mostly paraphrased notification content, and later tasks can search the summary when its origin is no longer traceable.
     * The goal (the user's own words) and steps are kept as-is: the read-notifications step records no object and produces no read text.
     */
    fun summary(task: TaskMemory, events: List<RunEvent>, noticeTurnInContext: Boolean): TaskMemory =
        if (readNotices(events, noticeTurnInContext)) task.copy(conclusion = TaskMemoryRecorder.outcome(events)) else task
}
