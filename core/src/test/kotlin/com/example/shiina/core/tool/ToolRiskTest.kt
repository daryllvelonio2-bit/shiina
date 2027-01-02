package com.example.shiina.core.tool

import com.example.shiina.core.safety.gate.gateTargetOf
import com.example.shiina.core.safety.gate.GateTarget
import com.example.shiina.core.calls.PhoneCallPort
import com.example.shiina.core.calls.PhoneCallTask
import com.example.shiina.core.model.Part
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test
import com.example.shiina.core.testing.WEB_SCRIPT_TOOL
import com.example.shiina.core.assembly.toolDispatcher
import com.example.shiina.core.assembly.allTools
import com.example.shiina.core.cap.audio.AudioPort
import com.example.shiina.core.cap.image.ImagePort
import com.example.shiina.core.cap.image.SavedImage
import com.example.shiina.core.cap.image.StoredImage
import com.example.shiina.core.cap.transcribe.TranscribePort
import com.example.shiina.core.cap.transcribe.Transcript
import com.example.shiina.core.model.GeneratedImage
import com.example.shiina.core.model.ImageCapabilities
import com.example.shiina.core.model.ImageReference
import com.example.shiina.core.model.ImageRequest
import com.example.shiina.core.model.ImageResponse
import com.example.shiina.core.model.SavedAudio
import com.example.shiina.core.model.StoredAudio
import com.example.shiina.core.model.TtsCapabilities
import com.example.shiina.core.model.TtsRequest
import com.example.shiina.core.model.TtsResponse
import com.example.shiina.core.testing.SANDBOX_TOOLS
import com.example.shiina.core.testing.WEB_TOOLS

/** Classification derived from the risks tools declare, identical to the old by-name table from before declarations; the phone and web screen tool sets each carry the same verbs. */
class ToolRiskTest {
    private fun both(vararg verbs: String) = verbs.flatMap { listOf("phone_$it", "web_$it") }.toSet()

    /** The tool table that used to pass the lock-screen/pause gate. */
    private val oldWriting = both("tap", "scroll", "swipe", "type_text", "clear_text", "back", "press_key", "diagnose") + setOf(
        "phone_launch_app", "phone_share_text", "phone_share_audio", "phone_share_image", "phone_share_video", "phone_gesture", "hand_to_user",
        "phone_take_user_app", "phone_present_to_user",
        "phone_set_alarm", "phone_set_timer", "phone_show_alarms", "phone_add_calendar_event", "phone_set_wheel",
        "web_navigate", "web_tabs", "web_upload", "web_interact", "web_site_mode", "phone_open_link", "web_keep_open", "phone_app_after_task",
    )
    private val oldSandbox = setOf("run_command", "run_bundled_script", "read_file", "write_file", "search_files", "share_file", "view_image", "list_folder_files",
        "edit_file", "list_files", "job_status", "job_output", "job_stop")
    private val oldWeb = setOf(
        "web_navigate", "web_read_page", "web_evaluate_js", "web_run_site_command", "web_tabs", "web_downloads", "web_upload",
        "web_site_mode", "web_script", "web_interact", "web_capture", "web_wait_for", "web_keep_open",
    ) + both("observe", "list_elements", "screenshot", "describe", "find_visually", "tap", "scroll", "swipe",
        "type_text", "clear_text", "back", "press_key", "diagnose").filter { it.startsWith("web_") }
    private val names = allTools().map { it.name }

    @Test fun writingToolsDerivedFromRisk() {
        assertEquals(oldWriting, names.filter { isWritingTool(it, JsonObject(emptyMap())) }.toSet())
    }

    @Test fun groupsMatchOldNameSets() {
        assertEquals(oldSandbox, names.filter(::isSandboxTool).toSet())
        assertEquals(oldSandbox, SANDBOX_TOOLS)
        assertEquals(oldWeb, WEB_TOOLS)
    }

    @Test fun readCallsRefuseWhatTheOldListsRefused() = runTest {
        val refused = oldWriting + oldSandbox + WEB_SCRIPT_TOOL +
            setOf("phone_find", "phone_collect", "phone_dialog", "phone_run", "do_each", "phone_system_command", "phone_calendar_bulk_insert", "schedule_task", "spawn_agent", "settings_set", "root_run_command", "web_search", "web_fetch",
                "shiina_open_screen", "shiina_open_file", "shiina_notify", "shiina_copy",
                "shiina_open_in_browser", "shiina_search_in_browser", "shiina_login_site", "shiina_confirm_login", "shiina_favorites",
                "phone_call_state", "phone_call_dial", "phone_call_answer", "phone_call_hangup", "phone_call_takeover",
                "list_device_files", "copy_device_file", "search_device_files", "list_device_directory_hints", "update_device_directory_description",
                "audio_generate", "audio_save", "audio_transcribe", "speak",
                "image_generate", "image_edit", "image_save",
                "video_frames", "video_info", "video_save", "video_generate", "channel_send_owner",
                "phone_data_read", "phone_data_write", "sms_send", "copy_media_to_workspace",
                "miniapp_open", "miniapp_query", "miniapp_run", "miniapp_undo", "miniapp_save",
                "send_to_worker", "create_worker", "github_login")
        assertEquals(refused, allTools().filter { !it.readOnly }.map { it.name }.toSet())
        // root commands and the call tool are registered only when their port is given: give each one, and every tool is present
        val d = allCapabilitiesDispatcher()
        for (name in names) {
            val r = d.executeRead(Part.ToolCall("c", name, "{}")).content
            assertEquals(name, name in refused, r["error"] == JsonPrimitive("not_a_read"))
        }
    }

    @Test fun externalToolsDeclareHowTheirTargetIsJudged() {
        for (t in allTools()) assertEquals(t.name, t.risk == Risk.External, t.gateTarget != null || t.approvalRisk != null)
        assertEquals(both("tap", "type_text", "press_key", "swipe", "scroll") + setOf("web_interact", "web_upload", "schedule_task",
            "shiina_open_in_browser", "shiina_search_in_browser", "shiina_login_site"),
            allTools().filter { it.risk == Risk.External }.map { it.name }.toSet())
    }

    /**
     * What used to be needsCheck / classify branches by name are now branches by declared target; the judgment inside
     * each branch is unchanged, the name-to-target mapping is the same as before, so the verdicts are the same
     * (the concrete cases are covered by IrreversibleDetectorTest).
     */
    @Test fun gateTargetsMatchOldNameBranches() {
        val perVerb = mapOf("tap" to GateTarget.Tap, "type_text" to GateTarget.Enter, "press_key" to GateTarget.Key, "swipe" to GateTarget.Swipe, "scroll" to GateTarget.Swipe)
        val old = perVerb.flatMap { (v, g) -> listOf("phone_$v" to g, "web_$v" to g) }.toMap() +
            mapOf("web_upload" to GateTarget.FileControl, "web_interact" to GateTarget.Interact)
        for (t in allTools().map { it.name } + "do_steps" + "unknown") assertEquals(t, old[t], gateTargetOf(t))
    }

    @Test fun everyToolHasAUniqueKnownName() {
        assertEquals(names.size, names.toSet().size)
    }
}
