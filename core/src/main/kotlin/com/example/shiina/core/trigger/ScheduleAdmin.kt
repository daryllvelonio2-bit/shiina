package com.example.shiina.core.trigger

/** Plan management for this device's user; the host owns persistence and re-arming alarms. */
interface ScheduleAdmin {
    fun list(threadId: String): List<TriggerDefinition>
    fun setEnabled(threadId: String, id: String, enabled: Boolean): Boolean
    fun remove(threadId: String, id: String): Boolean
    fun reschedule(threadId: String, id: String, atMs: Long): Boolean
    fun runNow(threadId: String, id: String): Boolean
    /** Saves the same plan after a full edit; the host re-checks current ownership and keeps the latest execution ledger. */
    fun edit(threadId: String, id: String, change: (TriggerDefinition) -> TriggerDefinition): EditedSchedule? = null
}

data class EditedSchedule(val plan: TriggerDefinition, val scheduled: Scheduled)

/**
 * The state after a scheduled task is stored: [onTime] false means the system did not grant an exact alarm (it may fire late or not at all);
 * then [userNotified] says whether a reminder to turn it on really reached the user.
 */
data class Scheduled(val onTime: Boolean, val userNotified: Boolean = false)
