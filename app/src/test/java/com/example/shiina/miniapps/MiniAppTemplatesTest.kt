package com.example.shiina.miniapps

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-174 pure halves: permission defaults/resource mapping and template manifests. */
class MiniAppTemplatesTest {

    @Test
    fun defaultsDenySensesAllowNetwork() {
        val d = MiniAppPermissions()
        assertTrue(d.allows(MiniAppPermission.NETWORK))
        assertFalse(d.allows(MiniAppPermission.CAMERA))
        assertFalse(d.allows(MiniAppPermission.MICROPHONE))
        assertFalse(d.allows(MiniAppPermission.LOCATION))
    }

    @Test
    fun toggleRoundTrip() {
        val on = MiniAppPermissions().with(MiniAppPermission.LOCATION, true)
        assertTrue(on.location)
        assertTrue(on.allows(MiniAppPermission.LOCATION))
        val off = on.with(MiniAppPermission.LOCATION, false)
        assertFalse(off.location)
        // Toggling one permission never disturbs the others.
        assertTrue(off.network)
        assertFalse(off.camera)
    }

    @Test
    fun resourceGrantsRequireEveryResource() {
        val video = "android.webkit.resource.VIDEO_CAPTURE"
        val audio = "android.webkit.resource.AUDIO_CAPTURE"
        val none = MiniAppPermissions()
        assertEquals(0, grantsForResources(none, arrayOf(video)).size)
        val camOnly = none.with(MiniAppPermission.CAMERA, true)
        assertEquals(1, grantsForResources(camOnly, arrayOf(video)).size)
        // One denied resource in the request drops out of the grant list,
        // and the run screen denies the whole request when the lists differ.
        assertEquals(listOf(video), grantsForResources(camOnly, arrayOf(video, audio)).toList())
        // Unknown resources are never granted.
        assertEquals(0, grantsForResources(camOnly, arrayOf("android.webkit.resource.MIDI_SYSEX")).size)
        assertEquals(0, grantsForResources(camOnly, null).size)
        assertEquals(0, grantsForResources(camOnly, emptyArray()).size)
    }

    @Test
    fun templatesParseAndDeclareTheirActions() {
        for (t in MiniAppTemplates.templates) {
            val m = t.manifest("Test app")
            assertEquals(m.ui, "ui/index.html")
            val page = t.page("Test app")
            if (t.id != "blank") assertTrue(page.contains("shiina"))
            assertTrue(page.length > 200)
            assertTrue(MiniAppTemplates.iconPng().size >= 8)
            assertTrue(MiniAppTemplates.iconPng()[0] == 0x89.toByte())
        }
        val tracker = MiniAppTemplates.templates.first { it.id == "tracker" }
        assertTrue(tracker.manifest("T").actions.containsKey("add_entry"))
        assertTrue(tracker.manifest("T").actions.containsKey("list_entries"))
        val check = MiniAppTemplates.templates.first { it.id == "checklist" }
        assertTrue(check.manifest("C").actions.containsKey("set_done"))
        assertTrue(check.manifest("C").actions.containsKey("delete_item"))
        assertTrue(MiniAppTemplates.templates.any { it.id == "blank" })
        val counter = MiniAppTemplates.templates.first { it.id == "counter" }
        assertTrue(counter.manifest("Counter").actions.containsKey("increment"))
        val form = MiniAppTemplates.templates.first { it.id == "form" }
        assertTrue(form.manifest("Form").actions.containsKey("submit_form"))
        // Pages must not call actions that are not declared.
        assertFalse(tracker.page("T").contains("entries_insert"))
        assertFalse(check.page("C").contains("rowid"))
        assertFalse(check.page("C").contains("items_insert"))
    }
}
