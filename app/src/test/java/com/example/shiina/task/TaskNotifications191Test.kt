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
        assertEquals("needs_you", TaskNotifications.categoryOf(TaskState.Held(com.example.shiina.core.agent.GateReason("x")), queued = false))
        assertEquals("running", TaskNotifications.categoryOf(TaskState.Running(0, ""), queued = false))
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
        // Proactive: app foreground suppresses banners only when there are unseen items.
        assertTrue(AppForeground.proactiveSilenced(true, "com.a"))
        assertFalse(AppForeground.proactiveSilenced(false, "com.a"))
    }

    @Test fun unifiedGroupKeyCollapsesEveryCategory() {
        // IMP-191: every child (progress/attention/result, channel or
        // not) shares the ONE summary group; per-bucket keys stay as
        // labels only and must not fragment the shade.
        assertEquals(TaskNotifications.GROUP_KEY, TaskNotifications.unifiedGroupKey())
        assertEquals(TaskNotifications.GROUP_KEY, TaskNotifications.unifiedGroupKey(channel = true))
        assertEquals("com.example.shiina.TASKS", TaskNotifications.unifiedGroupKey(channel = true))
    }

    @Test fun categoryCountsHonestFromSnapshot() {
        val counts = TaskNotifications.categoryCounts(
            listOf(
                (TaskState.Running(0, "") as TaskState?) to false,
                (TaskState.Running(1, "") as TaskState?) to false,
                (TaskState.Idle as TaskState?) to true,
                (TaskState.WaitingInput("q") as TaskState?) to false,
                (TaskState.Cancelled as TaskState?) to false,
                (null as TaskState?) to false,
            ),
        )
        assertEquals(3, counts[TaskNotifications.CATEGORY_RUNNING])
        assertEquals(1, counts[TaskNotifications.CATEGORY_QUEUED])
        assertEquals(1, counts[TaskNotifications.CATEGORY_NEEDS_YOU])
        assertEquals(1, counts[TaskNotifications.CATEGORY_RESULT])
    }

    @Test fun reminderAndSelfGroupsAreTheUnifiedGroup() {
        // IMP-191 verify: reminders/self rows must use GROUP_KEY itself,
        // not GROUP_KEY.result / TASKS.self.<screen> husks. The builders
        // in TriggerRuntime/PhoneToolsHost reference GROUP_KEY directly;
        // pin the constant they must use so a regression to a suffixed
        // key fails here.
        assertEquals("com.example.shiina.TASKS", TaskNotifications.GROUP_KEY)
        assertEquals(TaskNotifications.GROUP_KEY, TaskNotifications.unifiedGroupKey(channel = false))
        // Suffixed keys are labels only and must never again be handed
        // to setGroup by a builder.
        assertEquals("com.example.shiina.TASKS.result",
            TaskNotifications.groupKeyFor(TaskNotifications.CATEGORY_RESULT))
    }

    @Test fun summaryTitlesAndBodiesFromCounts() {
        assertEquals("Shiina tasks", TaskNotifications.summaryTitle(emptyMap()))
        assertEquals("No tasks", TaskNotifications.summaryBody(emptyMap()))
        assertEquals("1 task", TaskNotifications.summaryTitle(mapOf("running" to 1)))
        assertEquals("1 task · 1 running", TaskNotifications.summaryBody(mapOf("running" to 1)))
        assertEquals("2 tasks", TaskNotifications.summaryTitle(mapOf("running" to 2)))
        assertEquals("1 task needs you", TaskNotifications.summaryTitle(mapOf("needs_you" to 1, "running" to 2)))
        assertEquals(
            "3 tasks · 2 running, 1 needs you",
            TaskNotifications.summaryBody(mapOf("needs_you" to 1, "running" to 2)),
        )
        assertEquals(
            listOf("2 running", "1 needs you", "1 queued"),
            TaskNotifications.categoryLines(mapOf("queued" to 1, "needs_you" to 1, "running" to 2)),
        )
    }
}
