package com.example.shiina.core.cap.web

import com.example.shiina.core.agent.AttachedPage
import com.example.shiina.core.capability.Capability
import com.example.shiina.core.capability.CapabilityKey
import com.example.shiina.core.capability.CapabilityStatus
import com.example.shiina.core.capability.PromptEnv
import com.example.shiina.core.screen.uistate.Surface
import com.example.shiina.core.screen.observation.Look
import com.example.shiina.core.net.UrlHost
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.screen.uistate.ScreenPort
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.screen.uistate.ActionResult
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.workspace.WorkspacePathCheck
import kotlinx.coroutines.CancellationException
import com.example.shiina.core.screen.uistate.sessions
import com.example.shiina.core.screen.uistate.DwellStop
import com.example.shiina.core.screen.uistate.IdleScroll
import com.example.shiina.core.screen.uistate.PlacePace

private const val EVIDENCE_PAGE_CHARS = 3000
private val HOST_RE = Regex("^[a-z0-9-]+(\\.[a-z0-9-]+)+$")

/**
 * Built-in browser: the web set of screen tools, plus opening web pages, reading pages, page scripts, downloads and uploads; tools are offered only with a web port connected ([port]).
 * [workspacePath] is the workspace path check for uploads (normalization and symlink resolution are the app side's job).
 * [pacing] is the page-by-page dwell pace (see [PagePacing]): before a page-changing action, top up this page's dwell; [sitePace] gives site knowledge's browsing-speed wording by host name;
 * with [idle] given, lightly scroll the page during the dwell (see [IdleScroll]).
 */
internal class WebCapability(
    val port: WebPort?,
    val workspacePath: ((String) -> WorkspacePathCheck)?,
    pacing: PagePacing = PagePacing.Off,
    sitePace: (String) -> PlacePace = { PlacePace.NORMAL },
    idle: IdleScroll? = null,
) : Capability {
    override val id = WEB

    val dwell = PageDwell(pacing, sitePace, idle)

    override val folds = true

    override fun status(): CapabilityStatus = if (port != null) CapabilityStatus.Available else CapabilityStatus.Unavailable("no browser")

    override fun tools(): List<AgentTool> = WebGroup.tools

    /** This turn was asked facing a page from a browser page (carrying an [AttachedPage] explanation): that page is already the current tab, so expand the web group from the start. */
    override fun preload(task: String): Boolean = port != null && AttachedPage.has(task)

    /** Title, URL and selected text in the page explanation come from the web page; removing them leaves what the user typed. */
    override fun userWords(text: String): String = AttachedPage.words(text)

    override val family = WEB_FAMILY

    override val surface = port?.let { p ->
        Surface(WEB_FAMILY, WebScreen(p, dwell), declaredTarget = ::declaredHost, targetNote = "the site host shown as currentSite (e.g. shop.example.com)",
            mode = { siteMode(p) })
    }

    /** Not offered while the web group is folded away. */
    override fun sections(env: PromptEnv): List<String> =
        if (env.isOpen(id) && WebGroup.tools.any { it.name in env.offered }) listOf(env.gate(Prompts.capability(WEB))) else emptyList()

    override fun onTaskStart(ctx: ToolContext) {
        ctx[KEY] = this
        dwell.onWait = { ctx.pacedWaitMs += it }
        dwell.onIdleScroll = { ctx.idleScrolls += it }
        dwell.afterIdle = { ctx.sessions[id]?.reprobe() }
    }

    /** The user has answered: recount this site's page cap (the user agreed to keep reading). */
    override fun onUserAnswered(ctx: ToolContext) = dwell.userAnswered()

    /** Outward actions on web pages: the action just performed is not blocked by the page cap; after it succeeds this site's page cap no longer counts (batch contact or applications run to the site's own cap). */
    override fun onOutwardStart(ctx: ToolContext, site: String) = dwell.outwardStart(site)

    override fun onOutwardEnd(ctx: ToolContext, site: String, done: Boolean) = dwell.outwardEnd(site, done)

    /** One more look: this page's UI state right now, plus the start of the full-page text (UI state covers viewport elements only). */
    override suspend fun freshLook(ctx: ToolContext, withImage: Boolean): Look? {
        val p = port ?: return null
        return ctx.sessions[id]?.freshLook(withImage) { pageStart(p)?.let { webRead(it, null) } }
    }

    /** The declared app on the web is the site's host name (internationalized domains in ASCII form), matching the web screen read's packageName. */
    private fun declaredHost(app: String): String {
        val host = app.takeIf { it.isNotEmpty() && it.none { c -> c in "/:?#@\\ " } }?.let { UrlHost.of("https://$it") }
        if (host == null || !HOST_RE.matches(host))
            throw ArgError("app", "on the web surface, must be the site host shown as currentSite, e.g. shop.example.com")
        return host
    }

    /** The start of the full-page text. */
    private suspend fun pageStart(p: WebPort): String? {
        val text = try { p.readPage(EVIDENCE_PAGE_CHARS, 0, scrollLazy = false).text } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        return text?.takeIf { it.isNotBlank() }?.let { "Web page text (start):\n$it" }
    }

    /** Version the current tab uses now (mobile / desktop); null when unreadable. */
    private suspend fun siteMode(p: WebPort): String? = try { p.siteMode() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    /**
     * The web screen tools' screen reads and actions go through this: back is the page's back; the read's package name becomes the site's host name
     * (the confirmation gate checks against it "is what was declared what is in front of me"). When reading, hand the address to [dwell] to recognize a new page;
     * before a possibly page-changing action (tap, back, key press, scroll down, swipe), first top up this page's dwell; typing, clearing and scrolling up do not wait.
     * Taps by number, back, key presses and scrolling down are not done by screen coordinates, so the page may be lightly scrolled during the dwell; coordinate taps and swipes do not scroll during the dwell (coordinates would stop matching).
     * When this task's pages on this site reach the cap, none of these actions except scrolling down are done; report page_limit.
     */
    private class WebScreen(private val port: WebPort, private val dwell: PageDwell) : ScreenPort by port {
        override suspend fun back(): ActionResult = paced(idle = true) { port.historyBack() }
        override suspend fun snapshot() = port.snapshot().withSite()
        override suspend fun peek() = port.peek().withSite()
        override suspend fun tapRef(ref: String, snapshotId: String): ActionResult = paced(idle = true) { port.tapRef(ref, snapshotId) }
        override suspend fun tapXY(x: Int, y: Int): ActionResult = paced(idle = false) { port.tapXY(x, y) }
        override suspend fun doubleTapRef(ref: String, snapshotId: String): ActionResult = paced(idle = true) { port.doubleTapRef(ref, snapshotId) }
        override suspend fun doubleTapXY(x: Int, y: Int): ActionResult = paced(idle = false) { port.doubleTapXY(x, y) }
        override suspend fun longPressRef(ref: String, snapshotId: String, holdMs: Long): ActionResult =
            paced(idle = true) { port.longPressRef(ref, snapshotId, holdMs) }
        override suspend fun longPressXY(x: Int, y: Int, holdMs: Long): ActionResult = paced(idle = false) { port.longPressXY(x, y, holdMs) }
        override suspend fun pressKey(keyCode: Int): ActionResult = paced(idle = true) { port.pressKey(keyCode) }
        override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): ActionResult =
            paced(idle = false) { port.swipe(x1, y1, x2, y2, durationMs) }

        override suspend fun scroll(ref: String?, snapshotId: String?, down: Boolean): ActionResult {
            if (!down) return port.scroll(ref, snapshotId, false)
            // Scrolling down reads the rest of this page: scroll even at the page cap; if the user interjected during the dwell, do not scroll
            try { dwell.before(port = port, gate = false) } catch (e: DwellStop) { return ActionResult.Failed(e.code, e.detail) }
            val mark = dwell.scrollMark(port)
            return port.scroll(ref, snapshotId, true).also { dwell.afterScroll(port, mark) }
        }

        /** First top up the dwell (at the page cap, or when the user interjected during the dwell, do not act; report page_limit or skipped_for_new_message), then do [action]. */
        private suspend fun paced(idle: Boolean, action: suspend () -> ActionResult): ActionResult {
            try {
                dwell.before(port = port.takeIf { idle })
            } catch (e: DwellStop) {
                return ActionResult.Failed(e.code, e.detail)
            }
            return action()
        }

        private fun ScreenSnapshot.withSite() = web?.let { w ->
            dwell.seen(w.url)
            copy(packageName = UrlHost.of(w.url) ?: packageName)
        } ?: this
    }

    companion object {
        val KEY = CapabilityKey<WebCapability>(WEB)
    }
}

/** This task's web port; null when there is no web. */
internal val ToolContext.web: WebPort? get() = this[WebCapability.KEY]?.port

/** This task's page-by-page dwell; null with no web capability. */
internal val ToolContext.dwell: PageDwell? get() = this[WebCapability.KEY]?.dwell

internal val ToolContext.workspacePath: ((String) -> WorkspacePathCheck)? get() = this[WebCapability.KEY]?.workspacePath
