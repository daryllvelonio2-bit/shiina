package com.example.shiina.cap.phone.shell

/**
 * A record of tasks that 'rise to the top' on the main screen (display 0), fed by the built-in helper on every task-list look ([scan]).
 * Facts only; whether the agent caused them is judged on the Shiina side (see MainScreenSpill):
 * one entry when the main screen's top task changes; another when it is the same task but its top activity changed ([Arrival.sameTask]).
 * Every entry carries which display the task was last seen on ([Arrival.from], [NEW] if never seen), which is how takeovers (moved from another display) are recognized.
 * Pure logic; the clock comes from the caller.
 */
internal class MainScreenLog(private val keepMs: Long = KEEP_MS) {
    /** A task as seen: [topActivity] is the full class name of its top activity; [standard] says it is a normal app page (not launcher, recents, assistant, and the like). */
    data class Task(
        val taskId: Int,
        val displayId: Int,
        val packageName: String?,
        val userId: Int,
        val topActivity: String?,
        val standard: Boolean = true,
    )

    data class Arrival(
        val taskId: Int,
        val packageName: String?,
        val userId: Int,
        val at: Long,
        val from: Int,
        val sameTask: Boolean,
        val standard: Boolean,
        val topActivity: String? = null,
    )

    private var top: Task? = null
    private var displays: Map<Int, Int> = emptyMap()
    private val arrivals = ArrayDeque<Arrival>()

    /**
     * Feed one task list ([tasks]: tasks on every display, most-recent-first, in the system's getTasks order).
     * When [record] is false, only note the current state as a baseline and record no arrivals (changes during unwatched time cannot be timed).
     */
    fun scan(tasks: List<Task>, now: Long, record: Boolean) {
        val mainTop = tasks.firstOrNull { it.displayId == MAIN }
        val last = top
        if (record && mainTop != null && last != null) {
            when {
                mainTop.taskId != last.taskId -> add(mainTop, now, displays[mainTop.taskId] ?: NEW, sameTask = false)
                mainTop.topActivity != last.topActivity -> add(mainTop, now, MAIN, sameTask = true)
            }
        }
        top = mainTop
        displays = tasks.associate { it.taskId to it.displayId }
        while (arrivals.isNotEmpty() && now - arrivals.first().at > keepMs) arrivals.removeFirst()
    }

    private fun add(t: Task, now: Long, from: Int, sameTask: Boolean) {
        arrivals.addLast(Arrival(t.taskId, t.packageName, t.userId, now, from, sameTask, t.standard, t.topActivity))
    }

    /** The main screen's current top task; -1 when never looked or the main screen has no task. */
    val topTaskId: Int get() = top?.taskId ?: -1

    /** Records from [since] (inclusive) onward, in order. */
    fun since(since: Long): List<Arrival> = arrivals.filter { it.at >= since }

    /** Which display this task was last seen on; -1 when gone. */
    fun displayOf(taskId: Int): Int = displays[taskId] ?: -1

    companion object {
        const val MAIN = 0
        const val NEW = -1
        const val KEEP_MS = 60_000L
    }
}
