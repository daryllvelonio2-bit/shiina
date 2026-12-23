package com.example.shiina.permissions2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of [PermissionExplainerData] (P237): the
 * spec catalogue, rationale coverage, [PermissionExplainerData.actionFor]
 * decision table and [PermissionExplainerData.actionLabel].
 *
 * Live halves are Android-bound and harness-only: `declaredPermissions`
 * (PackageManager GET_PERMISSIONS dump), `snapshots` (checkSelfPermission +
 * special-access app-ops), and `intentFor`/`PermissionIntents` (real
 * Settings Intents). The snapshot data class is constructed directly here
 * to exercise the pure action decision honestly.
 *
 * JVM-safety: the members tested touch only the static SPECS/RATIONALE
 * maps; no android.jar stub method is called.
 */
class PermissionExplainerTest {

    private fun spec(id: String): PermissionSpec =
        PermissionExplainerData.SPECS.single { it.permission == id }

    private fun snapshot(
        permission: String,
        declared: Boolean = true,
        state: GrantState = GrantState.DENIED,
    ): PermissionSnapshot {
        val s = PermissionExplainerData.SPECS.singleOrNull { it.permission == permission }
            ?: PermissionSpec(
                permission = permission,
                title = "Test",
                group = "Test",
                dangerousRuntime = true,
                actionKind = PermissionActionKind.RUNTIME,
            )
        return PermissionSnapshot(
            spec = s,
            declared = declared,
            checkGranted = state == GrantState.GRANTED,
            state = state,
            detail = "test",
        )
    }

    @Test
    fun specsCoverTheWholeP237ListInDisplayOrder() {
        val permissions = PermissionExplainerData.SPECS.map { it.permission }
        assertEquals(52, permissions.size)
        assertEquals("android.permission.READ_SMS", permissions.first())
        assertEquals("android.permission.RECEIVE_BOOT_COMPLETED", permissions.last())
        // No duplicates, every spec has a title and group.
        assertEquals(permissions.size, permissions.toSet().size)
        assertTrue(PermissionExplainerData.SPECS.all { it.title.isNotBlank() && it.group.isNotBlank() })
    }

    @Test
    fun specKindsForTheSpecialRowsAreCorrect() {
        assertTrue(spec("android.permission.READ_SMS").dangerousRuntime)
        assertEquals(PermissionActionKind.RUNTIME, spec("android.permission.READ_SMS").actionKind)
        assertEquals(
            PermissionActionKind.APP_DETAILS,
            spec("android.permission.ACCESS_BACKGROUND_LOCATION").actionKind,
        )
        assertEquals(
            PermissionActionKind.EXACT_ALARM_SETTINGS,
            spec("android.permission.SCHEDULE_EXACT_ALARM").actionKind,
        )
        assertFalse(spec("android.permission.SCHEDULE_EXACT_ALARM").dangerousRuntime)
        assertEquals(
            PermissionActionKind.NOTIFICATION_SETTINGS,
            spec("android.permission.POST_NOTIFICATIONS").actionKind,
        )
        assertEquals(
            PermissionActionKind.INSTALL_PACKAGES_SETTINGS,
            spec("android.permission.REQUEST_INSTALL_PACKAGES").actionKind,
        )
        assertFalse(spec("android.permission.REQUEST_INSTALL_PACKAGES").dangerousRuntime)
        assertEquals(
            PermissionActionKind.APP_DETAILS,
            spec("android.permission.RECEIVE_BOOT_COMPLETED").actionKind,
        )
    }

    @Test
    fun everySpecHasARationaleAndNoRationaleIsOrphaned() {
        val specIds = PermissionExplainerData.SPECS.map { it.permission }.toSet()
        assertEquals(specIds, PermissionExplainerData.RATIONALE.keys)
        assertTrue(PermissionExplainerData.RATIONALE.values.all { it.isNotBlank() })
        assertTrue(
            PermissionExplainerData.RATIONALE.getValue("android.permission.RECORD_AUDIO")
                .contains("Microphone"),
        )
    }

    @Test
    fun actionForUndeclaredRowsIsNullEvenWhenDenied() {
        assertNull(PermissionExplainerData.actionFor(snapshot("android.permission.READ_SMS", declared = false)))
        assertNull(
            PermissionExplainerData.actionFor(
                snapshot("android.permission.SCHEDULE_EXACT_ALARM", declared = false, state = GrantState.DENIED),
            ),
        )
    }

    @Test
    fun actionForDeniedDangerousUsesRuntimeGrantedFallsBackToAppDetails() {
        val readSms = "android.permission.READ_SMS"
        assertEquals(
            PermissionActionKind.RUNTIME,
            PermissionExplainerData.actionFor(snapshot(readSms, state = GrantState.DENIED)),
        )
        assertEquals(
            PermissionActionKind.APP_DETAILS,
            PermissionExplainerData.actionFor(snapshot(readSms, state = GrantState.GRANTED)),
        )
        assertEquals(
            PermissionActionKind.APP_DETAILS,
            PermissionExplainerData.actionFor(snapshot(readSms, state = GrantState.NOT_APPLICABLE)),
        )
    }

    @Test
    fun actionForSpecialRowsAlwaysUsesTheirSettingsPage() {
        for ((permission, kind) in listOf(
            "android.permission.SCHEDULE_EXACT_ALARM" to PermissionActionKind.EXACT_ALARM_SETTINGS,
            "android.permission.POST_NOTIFICATIONS" to PermissionActionKind.NOTIFICATION_SETTINGS,
            "android.permission.REQUEST_INSTALL_PACKAGES" to PermissionActionKind.INSTALL_PACKAGES_SETTINGS,
            "android.permission.ACCESS_BACKGROUND_LOCATION" to PermissionActionKind.APP_DETAILS,
        )) {
            for (state in GrantState.entries) {
                assertEquals(
                    "$permission in $state",
                    kind,
                    PermissionExplainerData.actionFor(snapshot(permission, state = state)),
                )
            }
        }
    }

    @Test
    fun actionLabelsAreStableHumanStrings() {
        assertEquals("Ask Android", PermissionExplainerData.actionLabel(PermissionActionKind.RUNTIME))
        assertEquals(
            "Open exact-alarm settings",
            PermissionExplainerData.actionLabel(PermissionActionKind.EXACT_ALARM_SETTINGS),
        )
        assertEquals(
            "Open notification settings",
            PermissionExplainerData.actionLabel(PermissionActionKind.NOTIFICATION_SETTINGS),
        )
        assertEquals(
            "Open install settings",
            PermissionExplainerData.actionLabel(PermissionActionKind.INSTALL_PACKAGES_SETTINGS),
        )
        assertEquals("Open app settings", PermissionExplainerData.actionLabel(PermissionActionKind.APP_DETAILS))
    }

    @Test
    fun grantStateEnumIsComplete() {
        assertEquals(
            listOf("GRANTED", "DENIED", "NOT_DECLARED", "NOT_APPLICABLE"),
            GrantState.entries.map { it.name },
        )
    }

    @Test
    fun manifestParityDeclaredSetIsPinnedToTheManifestAudit() {
        // Wave 11J: the live GET_PERMISSIONS dump is truth; this pins the
        // SPECS rows the manifest actually declares today. If the manifest
        // gains e.g. CAMERA/health.*, update both sides together (and the
        // class doc list) — NOT_DECLARED rows must shrink accordingly.
        val declaredToday = setOf(
            "android.permission.READ_SMS", "android.permission.SEND_SMS",
            "android.permission.READ_CALL_LOG", "android.permission.WRITE_CALL_LOG",
            "android.permission.READ_CONTACTS", "android.permission.WRITE_CONTACTS",
            "android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR",
            "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO",
            "android.permission.READ_MEDIA_AUDIO", "android.permission.RECORD_AUDIO",
            "android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.SCHEDULE_EXACT_ALARM", "android.permission.POST_NOTIFICATIONS",
            "android.permission.REQUEST_INSTALL_PACKAGES", "android.permission.RECEIVE_BOOT_COMPLETED",
            "android.permission.ACCESS_NETWORK_STATE", "android.permission.ACCESS_WIFI_STATE",
            "android.permission.ANSWER_PHONE_CALLS", "android.permission.BLUETOOTH_CONNECT",
            "android.permission.CHANGE_WIFI_STATE", "android.permission.FOREGROUND_SERVICE",
            "android.permission.FOREGROUND_SERVICE_DATA_SYNC",
            "android.permission.FOREGROUND_SERVICE_SPECIAL_USE", "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK", "android.permission.INTERNET",
            "android.permission.PACKAGE_USAGE_STATS", "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.READ_MEDIA_VISUAL_USER_SELECTED",
            "android.permission.READ_PHONE_NUMBERS", "android.permission.READ_PHONE_STATE",
            "android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS",
            "android.permission.SYSTEM_ALERT_WINDOW", "android.permission.WAKE_LOCK",
            "android.permission.WRITE_SECURE_SETTINGS",
        )
        val specIds = PermissionExplainerData.SPECS.map { it.permission }.toSet()
        assertTrue(specIds.containsAll(declaredToday))
        assertEquals(
            setOf(
                "android.permission.RECEIVE_SMS", "android.permission.CAMERA",
                "android.permission.ACCESS_BACKGROUND_LOCATION",
                "android.permission.health.READ_STEPS", "android.permission.health.READ_HEART_RATE",
                "android.permission.health.READ_SLEEP", "android.permission.health.READ_DISTANCE",
                "android.permission.health.READ_ACTIVE_CALORIES_BURNED",
                "android.permission.health.READ_TOTAL_CALORIES_BURNED",
                "android.permission.health.READ_WEIGHT", "android.permission.health.READ_EXERCISE",
                "android.permission.health.WRITE_STEPS", "android.permission.health.WRITE_DISTANCE",
                "android.permission.health.WRITE_ACTIVE_CALORIES_BURNED",
                "android.permission.health.WRITE_WEIGHT",
            ),
            specIds - declaredToday,
        )
    }
}
