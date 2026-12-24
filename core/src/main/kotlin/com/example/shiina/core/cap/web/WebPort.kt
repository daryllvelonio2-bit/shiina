package com.example.shiina.core.cap.web

import com.example.shiina.core.screen.uistate.KeyCombo
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.screen.uistate.ScreenPort
import kotlinx.serialization.json.JsonObject
import com.example.shiina.core.screen.uistate.PageDialog

data class TabInfo(val tabId: String, val url: String, val title: String, val current: Boolean)

/**
 * [externalLink]: the page wants to jump to an app (intent:/custom scheme/app store), so it did not jump.
 * [settled]: with DevTools, true when network idle and the page quiet were reached after loading, false when the cap was hit still unsettled; null with no DevTools.
 * [netError]: the browser's error code when the main document did not open (such as net::ERR_NAME_NOT_RESOLVED); null when it opened.
 * [upgradedFrom]: the original http URL when plain http was rejected and retried over https.
 * [download]: the URL turned out to be a file and this open became a download; its download record.
 */
data class NavResult(
    val tab: TabInfo,
    val loaded: Boolean,
    val httpStatus: Int?,
    val newTab: Boolean,
    val externalLink: ExternalLink?,
    val settled: Boolean? = null,
    val netError: String? = null,
    val upgradedFrom: String? = null,
    val download: DownloadInfo? = null,
    /** A dialog popped up while loading and is still awaiting an answer (the load wait stopped when it appeared). */
    val dialog: PageDialog? = null,
)

/**
 * IMP-170: one rendered reader block from the page's PageDigest parts.
 * Pure data (no Compose): the reader overlay styles [heading] blocks
 * larger, omits [folded] nav/link-list markers, and wraps [lines] as
 * paragraphs. Produced by WebPortImpl from the same digest readPage
 * already segments, so reader mode never re-reads the page.
 */
data class ReaderBlock(
    val lines: List<String>,
    val heading: Boolean = false,
    val folded: Boolean = false,
    val kind: String = "",
)

/**
 * One stretch of full-page text; [links] and [images] are (text or description, address); [nextOffset] is the next stretch's start, null when finished.
 * [quality] is the read-quality signal (present when read by [PageRead]); [netError] is the browser error code when opening the URL in a background tab failed.
 * IMP-170: [blocks] carries this read's slice of the structured
 * PageDigest parts for the reader overlay (see PageDigest.readerSegment:
 * same budget as [text] but chained by [blockNextOffset], which is
 * block-aligned and may differ from [nextOffset] when a text cut lands
 * mid-block, so appending slices never repeats a block); empty for
 * non-reader reads (rendered text is unchanged).
 */
data class PageText(
    val url: String,
    val title: String,
    val text: String,
    val links: List<Pair<String, String>>,
    val images: List<Pair<String, String>>,
    val truncated: Boolean,
    val nextOffset: Int?,
    val quality: ReadQuality? = null,
    val netError: String? = null,
    val blocks: List<ReaderBlock> = emptyList(),
    /** IMP-170: next reader-block slice start (block-aligned); null when blocks are exhausted. */
    val blockNextOffset: Int? = null,
)

/** [file] is the sandbox path /workspace/downloads/<name>; [status] is done|failed|running. */
data class DownloadInfo(val file: String, val bytes: Long, val mime: String?, val status: String, val error: String?)

/**
 * Result of web_keep_open: when [keep] is true this page ([tabId], [url], [title], site [host]) stays running in the background after the task ends,
 * for at most [hours] hours; [replaces] is the site of another page kept right now (closed when the task ends), null when none. When [keep] is false this task's kept page is undone.
 */
data class KeepOpenResult(
    val keep: Boolean,
    val tabId: String?,
    val url: String?,
    val title: String?,
    val host: String?,
    val hours: Int,
    val replaces: String? = null,
)

/** The current tab is a page the user is watching in Shiina's own browser (borrowed): it never closes with the task, so keeping it is unnecessary. */
class WebTabIsUsers(val tabId: String) : Exception("tab $tabId is the user's own page")

/** Result of web_site_mode: [host] the current page's site, [mobile] whether the mobile version is in use now, [reloaded] whether the current page was reloaded in the new version. */
data class SiteModeResult(val host: String, val mobile: Boolean, val reloaded: Boolean)

sealed interface EvalJs {
    /** [json] is the redacted, truncated result; [fresh]: this call built a new tab reading world, everything previously in state is gone. */
    data class Ok(val json: String, val truncated: Boolean, val fresh: Boolean = false) : EvalJs

    /**
     * [error] is script_error|timeout|read_only (the script tried to change the page)|invalid_selector|blocked_network|blocked_navigation|
     * limit_exceeded|network_error|too_large|navigated (the page changed document)|devtools_unavailable|no_tab_open.
     */
    data class Failed(val error: String, val message: String) : EvalJs
}

/** Conditions for web_wait_for; [wire] is the spelling in tool arguments. */
enum class WaitKind(val wire: String) {
    TEXT_PRESENT("text_present"), TEXT_ABSENT("text_absent"), NETWORK_IDLE("network_idle"), URL_CONTAINS("url_contains");

    companion object {
        fun of(wire: String): WaitKind? = entries.firstOrNull { it.wire == wire }
    }
}

    /** [met]: the condition held within the time limit; [url] is the address at the end. */
data class WaitOutcome(val met: Boolean, val waitedMs: Long, val url: String?)

    /** The current tab has no DevTools session (unsupported by the system, unreachable): tools needing the network record yield devtools_unavailable. */
class DevtoolsUnavailable : Exception("devtools unavailable")

/** Web tab: on the same interface as phone screen reading/operating, plus web-only navigation, page reading, tabs, download and upload. */
interface WebPort : ScreenPort {
    suspend fun navigate(url: String, newTab: Boolean): NavResult
    /** [scrollLazy]: scroll to trigger lazy-loaded content before reading (moves the page); false for checking evidence, read-only without scrolling. */
    suspend fun readPage(maxChars: Int, offset: Int, scrollLazy: Boolean = true): PageText

    /**
     * How web_read_page reads: with quality signals, folded list blocks; when [PageRead.url] is given, open in a temporary background tab, read, then close, without touching the current tab.
     * When background reading is unsupported and a url is given, throw [UnsupportedOperationException].
     */
    suspend fun read(req: PageRead): PageText =
        if (req.url == null) readPage(req.maxChars, req.offset, req.lazy) else throw UnsupportedOperationException("background reads are not available")
    /**
     * Read scripts: run [script] read-only in the current tab's real-page reading world (see [ReadScriptProtocol]), capped at [timeoutMs];
     * [args] is a site command's arguments (the script's args). Calls on the same tab and document share state.
     * When DevTools is unavailable, report devtools_unavailable; never fall back to another approach.
     */
    suspend fun evaluate(script: String, timeoutMs: Long, args: JsonObject? = null): EvalJs
    suspend fun tabs(): List<TabInfo>
    suspend fun switchTab(tabId: String): TabInfo?
    suspend fun closeTab(tabId: String): Boolean
    /** Throws [UnsupportedOperationException] while downloads are not yet wired in; the tool result is downloads_unavailable. */
    suspend fun downloads(): List<DownloadInfo>
    suspend fun upload(ref: String, snapshotId: String, paths: List<String>): ActionResult
    suspend fun historyBack(): ActionResult
    /**
     * Switch the current tab's site to the mobile or desktop web version (desktop by default), remembered per site, and reload the current page.
     * Null with no open web page; throws [UnsupportedOperationException] when unsupported.
     */
    suspend fun setSiteMode(mobile: Boolean): SiteModeResult? = throw UnsupportedOperationException("site mode is not available")

    /**
     * After the task ends, keep the current tab running ([keep] false undoes this task's kept page). By default all tabs close at task end; the kept page stays at most
     * [KeepOpenResult.hours] hours, one page globally. Null with no open web page; throws [WebTabIsUsers] when the current tab is the user's own page;
     * throws [UnsupportedOperationException] when unsupported.
     */
    suspend fun keepOpen(keep: Boolean, reason: String): KeepOpenResult? = throw UnsupportedOperationException("keeping a page open is not available")

    /** Version the current tab uses now: `mobile` or `desktop`; null with no open web page or unknown. */
    suspend fun siteMode(): String? = null

    /**
     * Run [code] (an async function body) in an isolated world of the current tab's real page; `shiina.*` calls return to Shiina through [bridge]; capped at [timeoutMs].
     * When DevTools is unavailable, report devtools_unavailable; never fall back to another approach.
     */
    suspend fun runScript(code: String, timeoutMs: Long, bridge: ScriptBridge): ScriptRun =
        ScriptRun.Failed(DEVTOOLS_UNAVAILABLE, "Page scripts need the page's DevTools connection, which is not available here.")

    // web_interact: actions needing a DevTools session; when unreachable, return devtools_unavailable, never pretend it was done
    suspend fun hover(at: WebPoint): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    suspend fun drag(from: WebPoint, to: WebPoint, steps: Int): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** Select one item in a native dropdown; [option] is the option's display text or value. */
    suspend fun selectOption(ref: String, snapshotId: String, option: String): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** Answer the page dialog currently awaiting an answer on the current tab (see [PageDialogs]); [text] only for input dialogs. No dialog reports no_dialog. */
    suspend fun answerDialog(accept: Boolean, text: String?): ActionResult = ActionResult.Failed(NO_DIALOG)
    /** Press one key combination on the current focus. */
    suspend fun pressCombo(combo: KeyCombo): ActionResult = ActionResult.Failed(DEVTOOLS_UNAVAILABLE)
    /** XHR/fetch responses recorded on the current tab (without bodies), oldest first. Throws [DevtoolsUnavailable] with no DevTools. */
    suspend fun captures(urlContains: String?, method: String?, sinceLastAction: Boolean): List<CapturedResponse> = throw DevtoolsUnavailable()

    /** Fetch one response, with its body when fetchable (JSON/text, not too large); null when not in the record. Throws [DevtoolsUnavailable] with no DevTools. */
    suspend fun capture(id: String): CapturedResponse? = throw DevtoolsUnavailable()

    /** Wait for [kind] to hold, at most [timeoutMs]. Network-looking conditions throw [DevtoolsUnavailable] with no DevTools. */
    suspend fun waitFor(kind: WaitKind, value: String?, timeoutMs: Long): WaitOutcome = throw DevtoolsUnavailable()

}

/** Landing point for web_interact: a screen-read number, or view-pixel coordinates. */
sealed interface WebPoint {
    data class Ref(val ref: String, val snapshotId: String) : WebPoint
    data class Xy(val x: Int, val y: Int) : WebPoint
}

const val DEVTOOLS_UNAVAILABLE = "devtools_unavailable"
const val NO_DIALOG = "no_dialog"
/** The page has a dialog awaiting an answer: do no other actions, answer it first. */
const val DIALOG_OPEN = "dialog_open"

/** The current tab is handed to the user (takeover in progress); non-ActionResult methods report with it, the tool result being handed_over. */
class WebTabHandedOver(val tabId: String) : Exception("tab $tabId is with the user")

/** A page dialog hangs on the current tab (the page is stopped): methods that must read the page or open URLs report with it, the tool result being dialog_open. */
class WebDialogOpen(val tabId: String) : Exception("tab $tabId has a page dialog open")

/** The tab's renderer crashed (or was reclaimed by the system) and the tab is destroyed; non-ActionResult methods report with it, the tool result being tab_crashed. */
class WebTabCrashed(val tabId: String) : Exception("tab $tabId crashed")
