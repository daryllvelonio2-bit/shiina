package com.example.shiina.core.screen.uistate

/**
 * System actions done through the standard Android interface (intents): set alarms and timers, open the alarm list, open a prefilled new event.
 * Handled by clock and calendar apps installed on the phone; when no app handles one, the port reports [SystemActionResult.NOT_SUPPORTED] and the model falls back to operating the UI.
 */
sealed interface SystemAction {
    /** [days] weekdays for weekly repetition, in java.util.Calendar numbering (1 = Sunday ... 7 = Saturday); empty = ring only once. */
    data class SetAlarm(val hour: Int, val minute: Int, val label: String? = null, val days: List<Int> = emptyList(), val vibrate: Boolean? = null) : SystemAction
    data class SetTimer(val seconds: Int, val label: String? = null) : SystemAction
    data object ShowAlarms : SystemAction
    /** Start and end are millisecond timestamps; with [allDay], only the dates matter. */
    data class AddCalendarEvent(
        val title: String, val beginMs: Long, val endMs: Long? = null, val allDay: Boolean = false,
        val location: String? = null, val description: String? = null,
    ) : SystemAction

    /** Leaves no UI behind after handing over (alarms, timers); otherwise the app's page opens on Shiina's screen. */
    val silent: Boolean get() = this is SetAlarm || this is SetTimer
}

/**
 * The result of a system action. On failure [result] carries the reason: [NOT_SUPPORTED] (no app handles this action), app_in_use_by_user, launch_failed, etc.;
 * [handledBy] is the handling app's package name; [nextAlarmBefore] / [nextAlarmAfter] are the next alarm the system reported before/after the action (millisecond timestamp, null when there is none),
 * [alarmReadable] false means it could not be read; [showing]: after the action, [handledBy]'s page is open on Shiina's screen (it should have set things quietly, but the app opened a UI instead).
 */
data class SystemActionResult(
    val result: ActionResult,
    val handledBy: String? = null,
    val nextAlarmBefore: Long? = null,
    val nextAlarmAfter: Long? = null,
    val alarmReadable: Boolean = false,
    val showing: Boolean = false,
    /** Event URIs returned one by one by the calendar provider after a successful batch direct write. */
    val eventUris: List<String> = emptyList(),
) {
    companion object {
        const val NOT_SUPPORTED = "not_supported"
    }
}
