package com.example.shiina.ui

import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.ToolInfo
import com.example.shiina.core.tool.Verb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Shiina's `ToolLabelsTest` (package/imports adapted for Shiina).
 * Adaptation: Shiina installed `ChineseTexts`/`ResFileTexts` via `UiText.source`
 * and asserted English text after switching the source; Shiina has no
 * `UiText`/`tr()` and no `tool_*` resources yet (see ToolLabels KDoc), so the
 * assertions below use the English wording of the built-in label table
 * (legacy names, BY_NAME precedence).
 */
class ToolLabelsTest {

    /** Every tool that declares a label resolves its UI text by code (verb/tool name); the UI text matches the declared label exactly. */
    @Test
    fun everyDeclaredLabelIsLocalized() {
        val tools = knownTools()
        val labels = ToolLabels(tools)
        val declared = tools.names.mapNotNull { n -> tools[n]?.label?.let { n to it } }
        assertTrue(declared.size > 40)
        for ((name, label) in declared) {
            val info = tools[name]!!
            assertTrue("$name: $label", name in ToolLabels.BY_NAME || info.verb in ToolLabels.BY_VERB)
            assertEquals(name, label, labels.label(name))
        }
        // English UI labels for these four tools (incl. legacy-name resolution).
        assertEquals("Tap", labels.label("tap"))
        assertEquals("Open web page", labels.label("browser_navigate"))
        assertEquals("View device files", labels.label("list_device_files"))
        assertEquals("Copy device file", labels.label("copy_device_file"))
    }

    /** Not from the declared wording: even if a declared label is reworded, the UI still resolves by code; only unknown tools fall back to the declared label or tool name. */
    @Test
    fun toolWithoutDeclaredLabelIsLocalizedByName() {
        val labels = ToolLabels(knownTools())
        assertEquals("Send to my channel", labels.label("channel_send_owner"))
        assertEquals("unknown_tool_name", labels.label("unknown_tool_name"))
        val renamed = object : ToolInfo {
            override val name = "phone_tap"
            override val verb = Verb.Tap
            override val capability: String? = null
            override val batchable = true
            override val routable = true
            override val label = "edited tap label"
        }
        val plugin = object : ToolInfo {
            override val name = "plugin_x"
            override val verb = Verb.PluginScript
            override val capability = "plugin"
            override val batchable = false
            override val routable = false
            override val label = "plugin's own wording"
        }
        val custom = ToolLabels(ToolIndex(listOf(renamed, plugin)))
        assertEquals("plugin's own wording", custom.label("plugin_x"))
        assertEquals("Tap", custom.label("phone_tap"))
        assertEquals("Wait for the web page to change", labels.label("web_wait_for"))
    }

    /** Built-in tools without a declared label also resolve UI text by code, so tool names never leak into step lists or run timelines; plugin tools carry their own label and are not covered here. */
    @Test
    fun builtInToolsWithoutDeclaredLabelAreLocalized() {
        val tools = knownTools()
        val labels = ToolLabels(tools)
        val names = listOf(
            "phone_open_link", "spawn_agent", "schedule_task", "profile_edit", "do_each", "history_read", "notices_read",
            "view_user_screen", "view_past_screens", "phone_describe", "web_describe", "phone_find_visually", "web_find_visually",
            "web_script", "web_interact", "task_memory_search", "task_memory_timeline", "task_memory_step",
            "list_device_directory_hints", "update_device_directory_description",
        )
        for (name in names) {
            assertTrue(name, name in tools.names)
            assertNotEquals(name, name, labels.label(name))
        }
        for (name in tools.names) {
            assertTrue(name, name in ToolLabels.BY_NAME || tools[name]!!.verb in ToolLabels.BY_VERB)
        }
    }

    /** Building ToolLabels does not build tool declarations (held ready at startup/chat open); declarations are built on the first label lookup, and only once. */
    @Test
    fun toolDeclarationsAreBuiltOnFirstLabelOnly() {
        var built = 0
        val labels = ToolLabels({ built++; knownTools() })
        assertEquals(0, built)
        labels.label("phone_tap")
        labels.label("web_wait_for")
        assertEquals(1, built)
    }
}
