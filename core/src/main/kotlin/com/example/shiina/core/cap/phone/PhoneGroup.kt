package com.example.shiina.core.cap.phone

import com.example.shiina.core.screen.uistate.ScreenFamily
import com.example.shiina.core.screen.uistate.tools.ScreenTool
import com.example.shiina.core.tool.AgentTool

/** The phone capability id, also the prefix of the phone tool names. */
const val PHONE = "phone"

/** Phone screen-read snapshotIds start with it (both random and stable port ids), so the id itself says it is the phone's. */
const val PHONE_SNAPSHOT_PREFIX = "p"

/** The phone screen tool set: learned routes record only on-phone practices. */
internal val PHONE_FAMILY = ScreenFamily(PHONE, snapshotPrefix = PHONE_SNAPSHOT_PREFIX, routable = true, sandboxCallable = true, ownPrompts = setOf("observe", "back", "scroll", "type_text", "clear_text"))

/** Phone-only tools. */
internal interface PhoneTool : AgentTool {
    override val capability: String get() = PHONE
    override val sandboxCallable: Boolean get() = true
}

/**
 * Phone group: the screen tool set (read screen, view image, tap, swipe, input, keys, screen diagnosis), plus list/open app and links,
 * marking whether to keep or close apps at task end, setting alarms, timers, and events via standard system APIs, and wheel turning. In model-facing order.
 */
internal object PhoneGroup {
    val tools: List<AgentTool> = ScreenTool.of(PHONE_FAMILY) + listOf(
        PhoneQuery, PhoneFind, PhoneExtract, PhoneCollect, PhoneWait, PhoneEventTool,
        PhoneDialog, PhoneGesture, SetWheel, PhoneRun, DoEach, PhoneCommand, ListApps, LaunchApp, TakeUserApp, PresentToUser, AppAfterTask, ShareText, ShareAudio, ShareImage, ShareVideo, OpenLink,
        SetAlarm, SetTimer, ShowAlarms, AddCalendarEvent, BulkAddCalendarEvents,
    )
}
