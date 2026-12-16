package com.example.shiina.core.cap.web

import com.example.shiina.core.screen.uistate.ScreenFamily
import com.example.shiina.core.screen.uistate.tools.ScreenTool
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ToolContext

/** Web-only tools: offered only with a web port connected. */
internal interface WebTool : AgentTool {
    override val capability: String get() = WEB
    override fun available(ctx: ToolContext) = ctx.web != null
}

/** The web capability's id, also the prefix of the web tool set's names. */
const val WEB = "web"

/** Keys web press_key accepts: Enter, Backspace, Delete, Tab, arrow keys, Page Up/Down. */
private val KEYS = setOf(66, 160, 67, 112, 61, 19, 20, 21, 22, 92, 93)
private const val KEYS_HINT = "on a web page only Enter, Backspace, Delete, Tab, arrow and page keys are allowed"

/** The web screen-tool set: screen-read numbers start with w, "where" reports the site; experience routes do not record web practices. */
internal val WEB_FAMILY = ScreenFamily(
    WEB, snapshotPrefix = "w", placeKey = ScreenFamily.SITE_PLACE, keys = KEYS, keysHint = KEYS_HINT,
    ownPrompts = setOf("observe", "back"), emptyHint = "empty_page",
)

/** The web group: that screen-tool set, plus web-only navigation, page reading, tabs, download and upload, scripts, waiting, and keeping this page after the task ends. In the order sent to the model. */
internal object WebGroup {
    val tools: List<AgentTool> = ScreenTool.of(WEB_FAMILY) + listOf(
        Navigate, ReadPage, EvaluateJs, RunSiteCommand, Tabs, Downloads, Upload, SiteMode, WebScriptTool, Interact, Capture, WebWaitFor, KeepOpen,
    )
}
