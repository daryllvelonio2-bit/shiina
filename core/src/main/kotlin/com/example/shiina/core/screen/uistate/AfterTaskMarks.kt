package com.example.shiina.core.screen.uistate

/**
 * What the model decided for an app in this task, "what to do when the task ends": keep it or close it, with a reason.
 * Unmarked apps follow the default: left in the background, and ones making sound at the end are closed (done by the phone side when the task ends). Marking the same copy again, the last one wins.
 * [userId] null is the main copy; for another copy (clone, work profile) write that user's id.
 */
class AfterTaskMarks {
    data class Mark(val packageName: String, val userId: Int?, val keep: Boolean, val reason: String) {
        /** Key agreed with the phone side: the main copy uses the package name, another copy uses package@user. */
        val key: String get() = key(packageName, userId)
    }

    private val marks = LinkedHashMap<String, Mark>()

    /** Record one; returns this app's previous entry (null when there was none). */
    @Synchronized
    fun mark(packageName: String, userId: Int?, keep: Boolean, reason: String): Mark? {
        val m = Mark(packageName, userId, keep, reason)
        return marks.remove(m.key).also { marks[m.key] = m }
    }

    @Synchronized
    fun all(): List<Mark> = marks.values.toList()

    fun keepKeys(): List<String> = all().filter { it.keep }.map { it.key }
    fun closeKeys(): List<String> = all().filter { !it.keep }.map { it.key }

    companion object {
        fun key(packageName: String, userId: Int?): String = if (userId == null) packageName else "$packageName@$userId"
    }
}
