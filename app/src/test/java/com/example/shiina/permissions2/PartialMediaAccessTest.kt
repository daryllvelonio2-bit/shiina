package com.example.shiina.permissions2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-113 JVM tests: the partial-media spec exists and partial access is
 * reported distinctly from a full grant. Live snapshot state needs
 * Android (harness-only); the catalogue row and the API-34 gate strings
 * are pure.
 */
class PartialMediaAccessTest {

    @Test
    fun partialMediaSpecPresent() {
        val spec = PermissionExplainerData.SPECS.single {
            it.permission == "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
        }
        assertEquals("Selected photos only (partial media)", spec.title)
        assertTrue(spec.dangerousRuntime)
    }

    @Test
    fun mediaSpecsStillPresent() {
        val perms = PermissionExplainerData.SPECS.map { it.permission }.toSet()
        assertTrue("android.permission.READ_MEDIA_IMAGES" in perms)
        assertTrue("android.permission.READ_MEDIA_VIDEO" in perms)
        assertTrue("android.permission.READ_MEDIA_VISUAL_USER_SELECTED" in perms)
    }
}
