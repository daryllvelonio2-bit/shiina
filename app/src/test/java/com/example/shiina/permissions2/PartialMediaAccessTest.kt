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

    @Test
    fun mediaAccessRequirementIncludesSelectedPermission() {
        // IMP-113: the onboarding/Permissions media row backs onto the
        // selected-photos permission so a partial grant is visible there.
        val media = com.example.shiina.setup.ACCESS_REQUIREMENTS.first { it.id == "media" }
        assertTrue("android.permission.READ_MEDIA_VISUAL_USER_SELECTED" in media.permissions)
        assertTrue("android.permission.READ_MEDIA_VISUAL_USER_SELECTED" in media.runtimePermissions)
    }

    @Test
    fun mediaRequirementLifecycleStates() {
        val media = com.example.shiina.setup.ACCESS_REQUIREMENTS.first { it.id == "media" }
        fun st(vararg pairs: Pair<String, com.example.shiina.setup.AccessState>) =
            com.example.shiina.setup.requirementState(media, mapOf(*pairs), emptyMap())
        val legacy = "android.permission.READ_EXTERNAL_STORAGE"
        val img = "android.permission.READ_MEDIA_IMAGES"
        val vid = "android.permission.READ_MEDIA_VIDEO"
        val aud = "android.permission.READ_MEDIA_AUDIO"
        val sel = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
        val na = com.example.shiina.setup.AccessState.NotApplicable
        val on = com.example.shiina.setup.AccessState.On
        val off = com.example.shiina.setup.AccessState.Off
        val partial = com.example.shiina.setup.AccessState.Partial
        // API 33 full grant -> On; API <33 legacy -> On.
        assertEquals(on, st(img to on, vid to on, aud to on, legacy to na))
        assertEquals(on, st(img to na, vid to na, aud to na, legacy to on))
        // API 34+ selected-only -> Partial; full+selected -> On; nothing -> Off.
        assertEquals(partial, st(img to off, vid to off, aud to off, sel to partial, legacy to na))
        assertEquals(on, st(img to on, vid to on, aud to on, sel to partial, legacy to na))
        assertEquals(off, st(img to off, vid to off, aud to off, sel to off, legacy to na))
    }
}
