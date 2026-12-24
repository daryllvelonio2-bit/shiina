package com.example.shiina.task

import com.example.shiina.core.agent.TaskState
import com.example.shiina.notifications.AppForeground
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskNotifications191Test {
    @Test fun silenceWhenForegrounded() {
        assertTrue(TaskNotifications.isSilenced("c1", "c1"))
        assertFalse(TaskNotifications.isSilenced("c1", "c2"))
        assertFalse(TaskNotifications.shouldPost(conversationId = "c1", foregroundId = "c1", posted = true))
        assertTrue(TaskNotifications.shouldPost(conversationId = "c1", foregroundId = "c2", posted = true))
        assertEquals("com.example.shiina.TASKS", TaskNotifications.GROUP_KEY)
    }

    @Test fun categoryMapping() {
        assertEquals("queued", TaskNotifications.categoryOf(TaskState.Idle, queued = true))
        assertEquals("needs_you", TaskNotifications.categoryOf(TaskState.Held, queued = false))
        assertEquals("running", TaskNotifications.categoryOf(TaskState.Running, queued = false))
        assertEquals("result", TaskNotifications.categoryOf(TaskState.Cancelled, queued = false))
    }

    @Test fun groupKeysAndTitles() {
        assertEquals("com.example.shiina.TASKS.needs_you",
            TaskNotifications.groupKeyFor(TaskNotifications.CATEGORY_NEEDS_YOU))
        assertEquals("com.example.shiina.TASKS.channel",
            TaskNotifications.groupKeyFor(TaskNotifications.CATEGORY_RUNNING, channel = true))
        assertEquals("Answer needed", TaskNotifications.categorySummaryTitle(TaskNotifications.CATEGORY_NEEDS_YOU, 1))
        assertEquals("3 tasks need you", TaskNotifications.categorySummaryTitle(TaskNotifications.CATEGORY_NEEDS_YOU, 3))
        assertEquals("1 task", TaskNotifications.categorySummaryBody(TaskNotifications.CATEGORY_RUNNING, 1))
        assertEquals("2 tasks", TaskNotifications.categorySummaryBody(TaskNotifications.CATEGORY_RUNNING, 2))
    }

    @Test fun foregroundTrackerSilenceRules() {
        // Viewing the exact chat silences its task notifications.
        assertTrue(AppForeground.taskSilenced("c1", "c1"))
        assertFalse(AppForeground.taskSilenced("c1", "c2"))
        assertFalse(AppForeground.taskSilenced(null, "c1"))
        // Proactive: app foreg

[tool argument clipped when replayed: middle omitted]

    assertTrue(AppForeground.proactiveSilenced(true, listOf(hint("k1", "com.a", 100L, false))))
        assertTrue(AppForeground.proactiveSilenced(false, listOf(hint("k1", "com.a", 100L, false))))
        assertFalse(AppForeground.proactiveSilenced(false, listOf(hint("k1", "com.a", 100L, true))))
    }

    private fun hint(key: String, pkg: String, at: Long, seen: Boolean) =
        com.example.shiina.core.proactive.NoticeHint(key, pkg, at, "t", "b", "r", seen)
}
