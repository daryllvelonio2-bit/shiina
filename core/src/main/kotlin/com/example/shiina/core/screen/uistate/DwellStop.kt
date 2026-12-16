package com.example.shiina.core.screen.uistate

import com.example.shiina.core.run.SKIPPED_FOR_NEW_MESSAGE
import com.example.shiina.core.tool.FAILURE_MESSAGES
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.fail
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Pages of this site viewed in this task, or screens changed in this app, reached the cap: no more page/screen changes (see [PageLimitReached]). */
const val PAGE_LIMIT = "page_limit"

/** The dwell before a page/screen change did not let this action happen: the caller does not do it, and reports by [code] (see [dwellStopped]). Shared by the web ([com.example.shiina.core.cap.web.PageDwell]) and apps (the phone capability's dwell). */
internal sealed class DwellStop(message: String) : Exception(message) {
    abstract val code: String
    /** Detail appended after the explanation; null when there is none. */
    open val detail: String? get() = null
}

/** Pages from this site in this task, or screens changed in this pace-limiting app, reached the cap: no more page/screen changes; answer first or ask the user. [site] is a site host name or app package name. */
internal class PageLimitReached(val site: String, val pages: Int, val cap: Int, val scope: Scope) :
    DwellStop("Shiina reached its per-task ${scope.label} budget for $site ($pages/$cap).") {
    enum class Scope(val wireName: String, val label: String) {
        APP_SCREENS("app_screens", "app screen"),
        WEB_PAGES("web_pages", "web page"),
    }

    override val code get() = PAGE_LIMIT
    override val detail get() = message
}

/** The user interjected during the dwell: skip this one and read that message first. */
internal class DwellInterrupted : DwellStop("The pause before this action was cut short by a new message from the user.") {
    override val code get() = SKIPPED_FOR_NEW_MESSAGE
}

/** Tool result for not doing this action: explains why it stopped and what to do next (with how many pages of this site/app were viewed when the cap was hit). */
internal fun dwellStopped(e: DwellStop): ToolExecution {
    val failure = fail(e.code, listOfNotNull(FAILURE_MESSAGES.getValue(e.code), e.detail).joinToString(" "))
    if (e !is PageLimitReached) return failure
    val budget = buildJsonObject {
        put("scope", e.scope.wireName)
        put("target", e.site)
        put("used", e.pages)
        put("limit", e.cap)
    }
    return failure.with(content = JsonObject(failure.content + ("navigationBudget" to budget)))
}
