package com.example.shiina.task

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TaskNotifications191Test {
    @Test fun silenceWhenForegrounded() {
        assertTrue(TaskNotifications.isSilenced("c1", "c1"))
        assertFalse(TaskNotifications.isSilenced("c1", "c2"))
        assertFalse

[tool argument clipped when replayed: middle omitted]

s "c1", foregroundId = "c1", posted = true))
        assertTrue(TaskNotifications.shouldPost(conversationId = "c1", foregroundId = "c2", posted = true))
        assertEquals("com.example.shiina.TASKS", TaskNotifications.GROUP_KEY)
    }
}
