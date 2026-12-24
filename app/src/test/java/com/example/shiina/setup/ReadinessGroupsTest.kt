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
    fun partialRowIsReadyNotFixNext() {
        // IMP-113/163: selected-photos media (Partial) counts ready in the
        // score and group grant, so Fix-next must not walk it as missing.
        val media = AccessRowState(
            ACCESS_REQUIREMENTS.first { it.id == "media" },
            AccessState.Partial,
        )
        assertEquals(100, readinessPercent(listOf(media)))
        val group = readinessGroups(listOf(media)).single()
        assertEquals(1, group.granted)
        assertEquals(emptyList<String>(), group.missing.map { it.requirement.id })
        assertEquals(emptyList<String>(), fixNextRows(listOf(media)).map { it.requirement.id })
        assertTrue(wizardFixSteps(listOf(media), emptyList()).isEmpty())
        // A genuinely Off row beside it is still the only Fix-next step.
        assertEquals(
            listOf("microphone"),
            fixNextRows(listOf(media, row("microphone", on = false))).map { it.requirement.id },
        )
    }

    @Test
    fun emptyGroupsAreOmitted() {
        val groups = readinessGroups(listOf(row("notifications", true)))
        assertEquals(1, groups.size)
        assertEquals(ReadinessCapability.Chat, groups.single().capability)
    }

    // --- IMP-163 wizard: transport/health rows and the combined score ---

    @Test
    fun healthRowsCoverStorageTransportNetworkProvider() {
        val rows = healthRows(
            storageAvailable = 1024L * 1024 * 1024,
            shizukuInstalled = true,
            shizukuReady = false,
            wirelessOn = true,
            online = true,
            providerSaved = true,
        )
        assertEquals(listOf("storage", "shizuku", "network", "provider"), rows.map { it.id })
        // Wireless on counts the Shizuku/wireless row ready without Shizuku.
        assertTrue(rows.all { it.ready })
        assertEquals("Wireless debugging on", rows[1].detail)
    }

    @Test
    fun healthRowsDistinguishShizukuInstallState() {
        val notRunning = healthRows(
            storageAvailable = -1,
            shizukuInstalled = true,
            shizukuReady = false,
            wirelessOn = false,
            online = false,
            providerSaved = false,
        )
        assertEquals("Shizuku installed, not ready", notRunning[1].detail)
        assertEquals(false, notRunning[1].ready)
        assertEquals("Unknown", notRunning[0].detail)
        val absent = healthRows(
            storageAvailable = 0,
            shizukuInstalled = false,
            shizukuReady = false,
            wirelessOn = null,
            online = false,
            providerSaved = false,
        )
        assertEquals("No wireless debugging here", absent[1].detail)
    }

    @Test
    fun wizardScoreCountsPermissionsPlusHealth() {
        val permissions = listOf(row("notifications", true), row("microphone", false))
        val health = healthRows(
            storageAvailable = 1,
            shizukuInstalled = false,
            shizukuReady = false,
            wirelessOn = null,
            online = false,
            providerSaved = true,
        )
        // 1 of 2 permissions + 2 of 4 health = 3 of 6 = 50%.
        assertEquals(50, wizardPercent(permissions, health))
        assertEquals(3 to 6, wizardReadyCount(permissions, health))
        assertEquals(0, wizardPercent(emptyList(), emptyList()))
    }

    @Test
    fun storageLabelFormatsBytes() {
        assertEquals("Unknown", storageLabel(-1))
        assertEquals("512 B free", storageLabel(512))
        assertEquals("1.00 MiB free", storageLabel(1024L * 1024))
    }

    // --- IMP-163 remaining: Fix-next also walks transport/health rows ---

    @Test
    fun fixStepsWalkPermissionsThenHealth() {
        val permissions = listOf(row("accessibility", false), row("exact_alarms", false), row("notifications", true))
        val health = healthRows(
            storageAvailable = 0,
            shizukuInstalled = false,
            shizukuReady = false,
            wirelessOn = null,
            online = true,
            providerSaved = false,
        )
        val steps = wizardFixSteps(permissions, health)
        // Dashboard order first (Phone Control before Background schedules),
        // then the missing health rows in wizard order.
        assertEquals(listOf("Accessibility service", "Exact alarms", "Storage", "Shizuku / wireless ADB", "Provider & main model"), steps.map { it.title })
        assertEquals(null, steps.first().health)
        assertEquals("shizuku", steps[3].health?.id)
        assertEquals(null, steps[3].permission)
        assertTrue(steps[3].detail.isNotBlank())
    }

    @Test
    fun fixStepsEmptyWhenEverythingReady() {
        val permissions = listOf(row("notifications", true))
        val health = healthRows(
            storageAvailable = 1,
            shizukuInstalled = false,
            shizukuReady = true,
            wirelessOn = null,
            online = true,
            providerSaved = true,
        )
        assertTrue(wizardFixSteps(permissions, health).isEmpty())
    }

    @Test
    fun fixStepDetailExplainsWhatWorksWithout() {
        val health = healthRows(
            storageAvailable = 0,
            shizukuInstalled = false,
            shizukuReady = false,
            wirelessOn = null,
            online = false,
            providerSaved = false,
        )
        for (h in health) {
            assertTrue("${h.id} detail blank", withoutHealthText(h.id).isNotBlank())
        }
        assertTrue(withoutHealthText("unknown").isNotBlank())
        val permStep = wizardFixSteps(listOf(row("microphone", false)), emptyList()).single()
        assertEquals("Microphone", permStep.title)
        assertEquals(whatWorksWithout(permStep.permission!!.requirement), permStep.detail)
        assertTrue(permStep.detail.isNotBlank())
    }
}
