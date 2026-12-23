package com.example.shiina.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-163 readiness dashboard pure tests: capability grouping, score
 * percent, and Fix-next ordering.
 */
class ReadinessGroupsTest {

    private fun row(id: String, on: Boolean): AccessRowState {
        val req = ACCESS_REQUIREMENTS.first { it.id == id }
        return AccessRowState(req, if (on) AccessState.On else AccessState.Off)
    }

    @Test
    fun groupsByCapability() {
        val rows = listOf(
            row("notifications", on = true),
            row("microphone", on = false),
            row("exact_alarms", on = true),
            row("overlay", on = false),
            row("battery", on = true),
            row("notification_access", on = false),
            row("accessibility", on = true),
            row("messages", on = false),
            row("location", on = true),
            row("media", on = false),
            row("phone_bluetooth", on = true),
        )
        val groups = readinessGroups(rows)
        assertEquals(
            listOf(
                ReadinessCapability.Chat,
                ReadinessCapability.PhoneControl,
                ReadinessCapability.AiCalls,
                ReadinessCapability.BackgroundSchedules,
            ),
            groups.map { it.capability },
        )
        val chat = groups.first { it.capability == ReadinessCapability.Chat }
        assertEquals(1, chat.total)
        assertEquals(1, chat.granted)
        assertEquals(emptyList<String>(), chat.missing.map { it.requirement.id })
        val calls = groups.first { it.capability == ReadinessCapability.AiCalls }
        assertEquals(listOf("microphone"), calls.missing.map { it.requirement.id })
    }

    @Test
    fun percentIsGrantedOverTotal() {
        assertEquals(0, readinessPercent(emptyList()))
        assertEquals(
            50,
            readinessPercent(listOf(row("notifications", true), row("microphone", false))),
        )
        assertEquals(100, readinessPercent(listOf(row("notifications", true))))
    }

    @Test
    fun fixNextOrderFollowsDashboardOrder() {
        val rows = listOf(
            row("microphone", false),
            row("battery", false),
            row("notifications", true),
        )
        // Chat (microphone) before Background schedules (battery).
        assertEquals(
            listOf("microphone", "battery"),
            fixNextRows(rows).map { it.requirement.id },
        )
    }

    @Test
    fun whatWorksWithoutIsAlwaysPresent() {
        val req = ACCESS_REQUIREMENTS.first { it.id == "microphone" }
        assertTrue(whatWorksWithout(req).isNotBlank())
        val off = AccessRowState(req, AccessState.Off)
        assertEquals(whatWorksWithout(req), off.requirement.subtitle)
    }

    @Test
    fun emptyGroupsAreOmitted() {
        val groups = readinessGroups(listOf(row("notifications", true)))
        assertEquals(1, groups.size)
        assertEquals(ReadinessCapability.Chat, groups.single().capability)
    }
}
