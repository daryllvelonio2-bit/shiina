package com.example.shiina.setup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure onboarding access model: row state derivation from
 * permission/device maps, hiding of not-applicable / not-declared rows, and
 * the "X of Y ready" / essentials-done counters the App access step shows.
 */
class AccessRequirementsTest {

    private val reqById = ACCESS_REQUIREMENTS.associateBy { it.id }

    private fun states(
        vararg pairs: Pair<String, AccessState>,
    ): Map<String, AccessState> = mapOf(*pairs)

    // ------------------------------------------------------------ device rows

    @Test
    fun deviceAccessRowReadsOnOnlyWhenDeviceSaysOn() {
        val req = reqById.getValue("notification_access")
        assertEquals(
            AccessState.On,
            requirementState(req, emptyMap(), mapOf(DeviceAccessKind.NotificationListener to true)),
        )
        assertEquals(
            AccessState.Off,
            requirementState(req, emptyMap(), mapOf(DeviceAccessKind.NotificationListener to false)),
        )
        // Missing device read never fakes On.
        assertEquals(AccessState.Off, requirementState(req, emptyMap(), emptyMap()))
    }

    // --------------------------------------------------------- permission rows

    @Test
    fun permissionRowOnOnlyWhenAllApplicableGranted() {
        val req = reqById.getValue("messages")
        val read = "android.permission.READ_SMS"
        val send = "android.permission.SEND_SMS"
        assertEquals(
            AccessState.On,
            requirementState(req, states(read to AccessState.On, send to AccessState.On), emptyMap()),
        )
        // Partially granted group reads Off (the prompt can complete it).
        assertEquals(
            AccessState.Off,
            requirementState(req, states(read to AccessState.On, send to AccessState.Off), emptyMap()),
        )
    }

    @Test
    fun mediaRowUsesApplicablePermissionSetPerApiLevel() {
        val req = reqById.getValue("media")
        // API 33+: READ_EXTERNAL_STORAGE is NOT_APPLICABLE, the trio applies.
        val modern = states(
            "android.permission.READ_MEDIA_IMAGES" to AccessState.On,
            "android.permission.READ_MEDIA_VIDEO" to AccessState.On,
            "android.permission.READ_MEDIA_AUDIO" to AccessState.On,
            "android.permission.READ_EXTERNAL_STORAGE" to AccessState.NotApplicable,
        )
        assertEquals(AccessState.On, requirementState(req, modern, emptyMap()))
        // Below API 33: trio NOT_APPLICABLE, legacy permission applies.
        val legacy = states(
            "android.permission.READ_MEDIA_IMAGES" to AccessState.NotApplicable,
            "android.permission.READ_MEDIA_VIDEO" to AccessState.NotApplicable,
            "android.permission.READ_MEDIA_AUDIO" to AccessState.NotApplicable,
            "android.permission.READ_EXTERNAL_STORAGE" to AccessState.On,
        )
        assertEquals(AccessState.On, requirementState(req, legacy, emptyMap()))
    }

    // IMP-113: API 34+ "Select photos and videos" grants only the selected
    // permission; the media row must not read Off (full grant missing) nor On
    // (claims the full library). It reads Partial.
    @Test
    fun mediaRowSelectedPhotosOnlyReadsPartial() {
        val req = reqById.getValue("media")
        val selectedOnly = states(
            "android.permission.READ_MEDIA_IMAGES" to AccessState.Off,
            "android.permission.READ_MEDIA_VIDEO" to AccessState.Off,
            "android.permission.READ_MEDIA_AUDIO" to AccessState.Off,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to AccessState.Partial,
            "android.permission.READ_EXTERNAL_STORAGE" to AccessState.NotApplicable,
        )
        assertEquals(AccessState.Partial, requirementState(req, selectedOnly, emptyMap()))
        // Same with the selected grant itself reported On (pre-mapping readers).
        val selectedOn = states(
            "android.permission.READ_MEDIA_IMAGES" to AccessState.Off,
            "android.permission.READ_MEDIA_VIDEO" to AccessState.Off,
            "android.permission.READ_MEDIA_AUDIO" to AccessState.Off,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to AccessState.On,
            "android.permission.READ_EXTERNAL_STORAGE" to AccessState.NotApplicable,
        )
        assertEquals(AccessState.Partial, requirementState(req, selectedOn, emptyMap()))
    }

    @Test
    fun mediaRowFullGrantStillReadsOnWhenSelectedAlsoGranted() {
        val req = reqById.getValue("media")
        val full = states(
            "android.permission.READ_MEDIA_IMAGES" to AccessState.On,
            "android.permission.READ_MEDIA_VIDEO" to AccessState.On,
            "android.permission.READ_MEDIA_AUDIO" to AccessState.On,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to AccessState.Partial,
            "android.permission.READ_EXTERNAL_STORAGE" to AccessState.NotApplicable,
        )
        assertEquals(AccessState.On, requirementState(req, full, emptyMap()))
    }

    @Test
    fun mediaRowNothingGrantedReadsOff() {
        val req = reqById.getValue("media")
        val none = states(
            "android.permission.READ_MEDIA_IMAGES" to AccessState.Off,
            "android.permission.READ_MEDIA_VIDEO" to AccessState.Off,
            "android.permission.READ_MEDIA_AUDIO" to AccessState.Off,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to AccessState.Off,
            "android.permission.READ_EXTERNAL_STORAGE" to AccessState.NotApplicable,
        )
        assertEquals(AccessState.Off, requirementState(req, none, emptyMap()))
    }

    @Test
    fun mediaRowPartialVisibleAndCountsReady() {
        val req = reqById.getValue("media")
        val selectedOnly = states(
            "android.permission.READ_MEDIA_IMAGES" to AccessState.Off,
            "android.permission.READ_MEDIA_VIDEO" to AccessState.Off,
            "android.permission.READ_MEDIA_AUDIO" to AccessState.Off,
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED" to AccessState.Partial,
            "android.permission.READ_EXTERNAL_STORAGE" to AccessState.NotApplicable,
        )
        val rows = evaluateAccessRows(
            selectedOnly + ("android.permission.RECORD_AUDIO" to AccessState.Off),
            emptyMap(),
        )
        val media = rows.first { it.requirement.id == "media" }
        assertEquals(AccessState.Partial, media.state)
        assertEquals(1, grantedCount(listOf(media)))
        assertEquals(1, readinessGroups(listOf(media)).single().granted)
    }

    @Test
    fun fullyNotApplicableRowReportsNotApplicable() {
        val req = reqById.getValue("notifications")
        assertEquals(
            AccessState.NotApplicable,
            requirementState(req, states("android.permission.POST_NOTIFICATIONS" to AccessState.NotApplicable), emptyMap()),
        )
    }

    @Test
    fun missingSnapshotReportsNotDeclared() {
        val req = reqById.getValue("microphone")
        assertEquals(AccessState.NotDeclared, requirementState(req, emptyMap(), emptyMap()))
    }

    // ------------------------------------------------------------- evaluation

    private fun allOnStates(): Pair<Map<String, AccessState>, Map<DeviceAccessKind, Boolean>> {
        val perms = ACCESS_REQUIREMENTS.flatMap { it.permissions }.distinct()
            .associateWith { AccessState.On }
        val devices = DeviceAccessKind.entries.associateWith { true }
        return perms to devices
    }

    @Test
    fun evaluateReturnsVisibleRowsOnly() {
        val (perms, devices) = allOnStates()
        val hidden = perms + ("android.permission.POST_NOTIFICATIONS" to AccessState.NotApplicable)
        val rows = evaluateAccessRows(hidden, devices)
        assertEquals(ACCESS_REQUIREMENTS.size - 1, rows.size)
        assertTrue(rows.none { it.requirement.id == "notifications" })
    }

    @Test
    fun countsMeasureReadyAndEssentials() {
        val (perms, devices) = allOnStates()
        val allOn = evaluateAccessRows(perms, devices)
        assertEquals(allOn.size, grantedCount(allOn))
        assertTrue(allEssentialGranted(allOn))
        assertEquals(essentialTotal(allOn), essentialGrantedCount(allOn))

        val micOff = perms + ("android.permission.RECORD_AUDIO" to AccessState.Off)
        val rows = evaluateAccessRows(micOff, devices)
        assertFalse(allEssentialGranted(rows))
        assertEquals(grantedCount(allOn) - 1, grantedCount(rows))
        assertEquals(essentialTotal(rows) - 1, essentialGrantedCount(rows))
    }

    @Test
    fun everyRequirementHasActionTargetOrRuntimeAsk() {
        // Every row must be actionable: a settings page, a device switch, or
        // a runtime prompt — never a dead row.
        ACCESS_REQUIREMENTS.forEach { req ->
            assertTrue(
                "dead access row: ${req.id}",
                req.runtimePermissions.isNotEmpty() || req.deviceAccess != null || req.permissions.isNotEmpty(),
            )
        }
    }

    @Test
    fun requirementIdsAreUnique() {
        assertEquals(ACCESS_REQUIREMENTS.size, ACCESS_REQUIREMENTS.map { it.id }.distinct().size)
    }
}
