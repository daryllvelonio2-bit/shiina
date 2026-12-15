package com.example.shiina.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * JVM-only tests: every case calls a pure label function in DeviceExtras.kt, so
 * no Android runtime (Robolectric) and no device are involved. The Context-taking
 * wrappers (shizukuInstalled, wirelessDebuggingOn, installedAppCount, ttsEngines)
 * deliberately are not called here — they read PackageManager/Settings.Secure and
 * are expressed through the pure labels below.
 */
class DeviceExtrasTest {

    // ------------------------------------------------------- shizukuLabel

    @Test
    fun shizukuLabelReflectsInstallState() {
        assertEquals("Installed", DeviceExtras.shizukuLabel(true))
        assertEquals("Not installed", DeviceExtras.shizukuLabel(false))
    }

    // ------------------------------------------------------- wirelessLabel

    @Test
    fun wirelessLabelReflectsPairState() {
        assertEquals("Paired", DeviceExtras.wirelessLabel(true))
        assertEquals("Not paired", DeviceExtras.wirelessLabel(false))
    }

    // ------------------------------------------------------ appAccessLabel

    @Test
    fun appAccessLabelCountsApps() {
        assertEquals("0 apps", DeviceExtras.appAccessLabel(0))
        assertEquals("1 apps", DeviceExtras.appAccessLabel(1))
        assertEquals("12 apps", DeviceExtras.appAccessLabel(12))
    }

    // ----------------------------------------------------------- ttsLabel

    @Test
    fun ttsLabelCountsEngines() {
        assertEquals("None", DeviceExtras.ttsLabel(emptyList()))
        assertEquals("1 engines", DeviceExtras.ttsLabel(listOf("com.google.android.tts")))
        assertEquals(
            "3 engines",
            DeviceExtras.ttsLabel(
                listOf("com.google.android.tts", "com.samsung.tts", "com.amazon.tts"),
            ),
        )
    }
}
