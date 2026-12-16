package com.example.shiina.core.cap.web

import com.example.shiina.core.screen.uistate.KeyCombo
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenCheck
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.UiElement
import com.example.shiina.core.screen.uistate.WebInfo
import com.example.shiina.core.screen.uistate.PageDialog

/** Fake web port: records calls, results are changeable per test. Screen ids are w<tab>-<n>, never the same as the phone's. */
class FakeWebPort : WebPort {
    val calls = mutableListOf<String>()
    var url = "https://shop.example.com/cart"
    var title = "Shopping cart"
    var tabId = "t1"
    /** The current tab's site version (the answer of siteMode). */
    var mode: String? = "desktop"
    override suspend fun siteMode(): String? = mode
    var elements: List<UiElement> = listOf(
        UiElement("@e1", "button", "Search", 540, 120, listOf(0, 0, 999, 100), "#go", true, false, false),
        UiElement("@e2", "file", "Choose file", 540, 600, listOf(0, 200, 999, 300), "#pick", true, false, false),
    )
    var result: ActionResult = ActionResult.Ok(changed = true)
    var externalLink: ExternalLink? = null
    var crash = false
    var page = PageText(url, title, "Body text", listOf("Next page" to "https://shop.example.com/2"), emptyList(), false, null)
    var eval: EvalJs = EvalJs.Ok("42", false)
    var tabList = listOf(TabInfo("t1", url, title, true), TabInfo("t2", "https://example.org/", "Other", false))
    var downloadList = listOf(DownloadInfo("/workspace/downloads/a.pdf", 1234, "application/pdf", "done", null))
    var reads = 0
    var check: ScreenCheck? = null
    /** The current tab is handed over to the user: reading a page, running a script, opening a URL and switching tabs all report handed_over. */
    var handedOver = false
    var downloadsAvailable = true
    /** null: switching between the mobile and desktop version is unsupported (the interface's default implementation is used). */
    var siteModeHost: String? = null
    /** Whether DevTools is available: without it, network records and waiting for network idle report unavailable. */
    var devtools = false
    var captured: List<CapturedResponse> = emptyList()
    var waitOutcome = WaitOutcome(true, 120, url)
    /** A dialog the page popped up and is waiting for an answer to; carried in the screen read. */
    var dialog: PageDialog? = null
    override suspend fun answerDialog(accept: Boolean, text: String?): ActionResult {
        if (dialog == null) return ActionResult.Failed(NO_DIALOG)
        calls += "dialog $accept ${text ?: "-"}"
        dialog = null
        return result
    }
    /** The answer of a light scroll while idling: false means scrolling is not convenient right now. */
    var idleOk = true
    /** What changes on the page when it scrolls lightly (tests swap the elements as needed). */
    var onIdle: () -> Unit = {}
    override suspend fun idleScroll(fraction: Double): Boolean { calls += "idle $fraction"; if (idleOk) onIdle(); return idleOk }
    override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult { calls += "doubleTapRef $ref $snapshotId"; return result }

    private fun read() = ScreenSnapshot("w$tabId-${++reads}", null, elements, 1080, 2400, web = WebInfo(url, title, tabId, 200, dialog = dialog))
    override suspend fun snapshot() = read().also { calls += "snapshot" }
    // like the real port: a peek registers no id and does not count as a screen read
    override suspend fun peek() = ScreenSnapshot("w$tabId-peek", null, elements, 1080, 2400, web = WebInfo(url, title, tabId, 200, dialog = dialog))
    override suspend fun screenshotPng(): ByteArray? = null
    override suspend fun tapRef(ref: String, snapshotId: String): ActionResult { calls += "tapRef $ref $snapshotId"; return result }
    override suspend fun tapXY(x: Int, y: Int): ActionResult { calls += "tapXY $x $y"; return result }
    override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult { calls += "longPressRef $ref $snapshotId $holdMs"; return result }
    override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult { calls += "longPressXY $x $y $holdMs"; return result }
    override suspend fun typeText(ref: String?, snapshotId: String?, text: String): ActionResult { calls += "type $ref $text"; return result }
    override suspend fun clearText(ref: String?, snapshotId: String?): ActionResult { calls += "clear $ref"; return result }
    override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult { calls += "scroll"; return result }
    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult { calls += "swipe"; return result }
    override suspend fun back(): ActionResult { calls += "back"; return result }
    override suspend fun pressKey(keyCode: Int): ActionResult { calls += "key $keyCode"; return result }
    override suspend fun openApp(packageName: String, cold: Boolean): ActionResult { calls += "open $packageName"; return result }
    override suspend fun waitStable(timeoutMs: Long) = true
    override suspend fun listApps(): List<Pair<String, String>> = emptyList()
    override suspend fun checkScreen() = check

    override suspend fun navigate(url: String, newTab: Boolean): NavResult {
        calls += "navigate $url $newTab"
        if (crash) throw WebTabCrashed(tabId)
        if (handedOver) throw WebTabHandedOver(tabId)
        if (externalLink == null) this.url = url
        return NavResult(TabInfo(tabId, this.url, title, true), true, 200, newTab, externalLink)
    }
    override suspend fun readPage(maxChars: Int, offset: Int, scrollLazy: Boolean): PageText {
        if (handedOver) throw WebTabHandedOver(tabId)
        calls += "readPage $maxChars $offset" + if (scrollLazy) "" else " noscroll"; return page
    }
    /** The quality signal of web_read_page; when reading a URL in the background, a non-empty [readUrlError] means it is treated as unloadable. */
    var quality: ReadQuality? = null
    var readUrlError: String? = null
    override suspend fun read(req: PageRead): PageText {
        if (req.url == null) return readPage(req.maxChars, req.offset, req.lazy).copy(quality = quality)
        calls += "readUrl ${req.url}" + if (req.unfold) " unfold" else ""
        return page.copy(url = req.url, quality = quality, netError = readUrlError)
    }
    /** The arguments the last script read received (the args of a site command). */
    var evalArgs: kotlinx.serialization.json.JsonObject? = null
    override suspend fun evaluate(script: String, timeoutMs: Long, args: kotlinx.serialization.json.JsonObject?): EvalJs {
        if (handedOver) throw WebTabHandedOver(tabId)
        evalArgs = args
        calls += "eval ${script.length}"; return eval
    }
    override suspend fun tabs() = tabList
    override suspend fun switchTab(tabId: String): TabInfo? {
        calls += "switch $tabId"
        if (handedOver) throw WebTabHandedOver(tabId)
        return tabList.firstOrNull { it.tabId == tabId }?.also { this.tabId = it.tabId }
    }
    override suspend fun closeTab(tabId: String): Boolean { calls += "close $tabId"; return tabList.any { it.tabId == tabId } }
    override suspend fun downloads(): List<DownloadInfo> {
        if (!downloadsAvailable) throw UnsupportedOperationException("downloads")
        return downloadList
    }
    /** The snapshotId the last upload received: checks whether a stable id was mapped back to the port's screen. */
    var uploadSnapshotId: String? = null
    override suspend fun upload(ref: String, snapshotId: String, paths: List<String>): ActionResult {
        uploadSnapshotId = snapshotId
        calls += "upload $ref ${paths.joinToString(",")}"; return result
    }
    override suspend fun historyBack(): ActionResult { calls += "historyBack"; return result }
    /** Set when keeping a page open is available (the build that keeps pages); [keptHost] is the host of the page already kept at this moment. */
    var keepAvailable = false
    var keptHost: String? = null
    var usersPage = false
    override suspend fun keepOpen(keep: Boolean, reason: String): KeepOpenResult? {
        if (!keepAvailable) return super.keepOpen(keep, reason)
        calls += "keepOpen $keep $reason"
        if (crash) throw WebTabCrashed(tabId)
        if (usersPage) throw WebTabIsUsers(tabId)
        return KeepOpenResult(keep, tabId, url, title, "shop.example.com", KEEP_OPEN_HOURS, replaces = keptHost)
    }

    override suspend fun setSiteMode(mobile: Boolean): SiteModeResult? {
        val host = siteModeHost ?: return super.setSiteMode(mobile)
        calls += "siteMode ${if (mobile) "mobile" else "desktop"}"
        return SiteModeResult(host, mobile, reloaded = true)
    }

    override suspend fun hover(at: WebPoint): ActionResult { calls += "hover $at"; return result }
    override suspend fun drag(from: WebPoint, to: WebPoint, steps: Int): ActionResult { calls += "drag $from $to $steps"; return result }
    override suspend fun selectOption(ref: String, snapshotId: String, option: String): ActionResult { calls += "select $ref $snapshotId $option"; return result }
    override suspend fun pressCombo(combo: KeyCombo): ActionResult { calls += "combo $combo"; return result }
    override suspend fun captures(urlContains: String?, method: String?, sinceLastAction: Boolean): List<CapturedResponse> {
        if (!devtools) throw DevtoolsUnavailable()
        calls += "captures $urlContains $method $sinceLastAction"; return captured
    }
    override suspend fun capture(id: String): CapturedResponse? {
        if (!devtools) throw DevtoolsUnavailable()
        calls += "capture $id"; return captured.firstOrNull { it.id == id }
    }
    override suspend fun waitFor(kind: WaitKind, value: String?, timeoutMs: Long): WaitOutcome {
        calls += "wait ${kind.wire} $value $timeoutMs"
        if (kind == WaitKind.NETWORK_IDLE && !devtools) throw DevtoolsUnavailable()
        return waitOutcome
    }
}
