package com.example.shiina.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import kotlin.coroutines.resume
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.withContext

/**
 * The browser surface (P128) plus its start page (P129).
 *
 * Mount contract for the host (agent 1): call
 * [BrowserRoot]`(onBack, onOpenInChat?)` from the Browser route; it owns
 * the [BrowserStore] singleton, registers the file chooser, and mounts
 * the current tab's WebView. Replace the `FeaturePage("Browser")` call
 * with `BrowserRoot(onBack = { pop() })`.
 */
@Composable
fun BrowserRoot(
    onBack: () -> Unit,
    store: BrowserStore? = null,
    onOpenInChat: ((url: String, title: String) -> Unit)? = null,
    onAskPage: ((draft: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val browserStore = store ?: remember(context) { BrowserStore.of(context) }
    BrowserSurface(store = browserStore, onBack = onBack, onOpenInChat = onOpenInChat, onAskPage = onAskPage)
}

/** Host callbacks the browser surface needs from whoever mounts it. */
class BrowserHostActions(
    /** Open [url] (with its page [title]) as context in the Shiina chat. Null = omit the menu item. */
    val onOpenInChat: ((url: String, title: String) -> Unit)? = null,
)

@Composable
fun BrowserSurface(
    store: BrowserStore,
    onBack: () -> Unit,
    onOpenInChat: ((url: String, title: String) -> Unit)? = null,
    onAskPage: ((draft: String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val tabs by store.tabs.collectAsState()
    val currentTabId by store.currentTabId.collectAsState()
    val tab = tabs.firstOrNull { it.id == currentTabId } ?: tabs.firstOrNull()
    val fallbackUrlFlow = remember { kotlinx.coroutines.flow.MutableStateFlow("") }
    val currentUrlFlow = remember(tab?.id) { tab?.url }
    val currentUrl by (currentUrlFlow ?: fallbackUrlFlow).collectAsState()
    val onStartPage = tab == null || currentUrl.isBlank()
    var sheet by remember { mutableStateOf<BrowserSheet?>(null) }
    var libraryTab by remember { mutableStateOf(LibraryTab.Tabs) }
    var findVisible by remember { mutableStateOf(false) }
    // IMP-170: reader mode is a full-area distraction-free overlay on the
    // current tab, not a sheet enum: toggling it swaps the live WebView
    // for the reader view while the tab (and its WebView, parked behind
    // the overlay until un-parked) keeps its page, scroll and history.
    var readerActive by remember(tab?.id) { mutableStateOf(false) }
    var readerFontStep by remember {
        mutableStateOf(
            context.getSharedPreferences("shiina_reader_prefs", android.content.Context.MODE_PRIVATE)
                .getInt("font_step", 1).coerceIn(0, 2),
        )
    }
    var readerSerif by remember {
        mutableStateOf(
            context.getSharedPreferences("shiina_reader_prefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("serif", false),
        )
    }
    // A reader is a snapshot of the page it was opened on: if the tab
    // navigates to a different URL (page-initiated or agent-driven) or
    // goes blank while the reader shows, exit to the live page instead
    // of silently re-reading behind the overlay. The first-seen URL is
    // tracked so merely (re)entering reader mode does not self-exit.
    var readerUrl by remember(tab?.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(tab?.id, currentUrl, readerActive) {
        if (!readerActive) {
            readerUrl = null
        } else if (readerUrl == null) {
            readerUrl = currentUrl
        } else if (currentUrl != readerUrl) {
            readerActive = false
        }
    }
    // System Back exits reader mode first (restoring the live page);
    // only a second Back leaves the browser, via the host's onBack.
    BackHandler(enabled = readerActive) { readerActive = false }
    fun saveReaderPrefs() {
        context.getSharedPreferences("shiina_reader_prefs", android.content.Context.MODE_PRIVATE)
            .edit().putInt("font_step", readerFontStep).putBoolean("serif", readerSerif).apply()
    }

    val fileChooser = RememberBrowserFileChooser()
    androidx.compose.runtime.DisposableEffect(fileChooser) {
        BrowserFileChooserRegistry.current = fileChooser
        onDispose {
            if (BrowserFileChooserRegistry.current === fileChooser) {
                BrowserFileChooserRegistry.current = null
            }
        }
    }
    Column(modifier = Modifier.fillMaxSize().background(colors.bg)) {
        // One header row only: exit, (on a page) back/forward, address, reload,
        // tabs and more. The start page keeps its own search field as the
        // address entry, so the row stays slim there - no repeated bars.
        BrowserHeader(
            store = store,
            tab = tab,
            onStartPage = onStartPage,
            tabCount = tabs.size,
            onBack = onBack,
            onOpenTabs = { libraryTab = LibraryTab.Tabs; sheet = BrowserSheet.Library },
            onOpenMore = { sheet = BrowserSheet.More },
            readerActive = readerActive && !onStartPage,
            onToggleReader = { readerActive = !readerActive },
        )

        if (!onStartPage && tabs.size > 1) {
            BrowserTabStrip(store = store)
        }

        if (tab != null) {
            val url by tab.url.collectAsState()
            val progress by tab.progress.collectAsState()
            val loading by tab.loading.collectAsState()
            if (loading && progress in 1..99) {
                LinearProgressIndicator(
                    progress = { progress / 100f },
                    modifier = Modifier.fillMaxWidth().height(2.dp),
                    color = colors.accent,
                    trackColor = colors.fill,
                )
            }
            if (findVisible) {
                FindBar(
                    tab = tab,
                    onClose = {
                        findVisible = false
                        tab.webView?.clearMatches()
                    },
                )
            }
            // IMP-116 login banner: gated inside LoginBanner on a password field.
            LoginBanner(
                tab = tab,
                store = store,
                onOpenSiteSettings = { sheet = BrowserSheet.SiteSettings },
                onOpenUrl = { target ->
                    tab.webView?.loadUrl(target) ?: ensureWebView(context, store, tab).loadUrl(target)
                },
            )
            // P133 ask-about-this-page: paused banner + ask bar + panel.
            val ask by store.askPage.collectAsState()
            // IMP-114: JS alert/confirm/prompt/beforeunload dialogs render
            // here and answer through the port; without this the page froze.
            val pageDialogState by tab.pendingDialogFlow.collectAsState()
            val pageDialog = pageDialogState
            if (pageDialog != null) {
                var promptText by remember(pageDialog) { mutableStateOf(pageDialog.defaultText.orEmpty()) }
                AlertDialog(
                    onDismissRequest = {
                        // IMP-114: answer via the callback (which completes
                        // the JsResult exactly once and clears pendingDialog
                        // itself); clearing pendingDialog first would let a
                        // second answer slip through.
                        pageDialog.callback(false, null)
                    },
                    title = { Text(pageDialog.kind) },
                    text = {
                        Column {
                            if (pageDialog.message.isNotBlank()) Text(pageDialog.message)
                            if (pageDialog.kind == "prompt") {
                                Spacer(Modifier.height(8.dp))
                                BasicTextField(
                                    cursorBrush = androidx.compose.ui.graphics.SolidColor(colors.accent),
                                    value = promptText,
                                    onValueChange = { promptText = it },
                                    singleLine = true,
                                )
                            }
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = {
                            // IMP-114: promptText verbatim - an accepted
                            // empty prompt must answer "" (prompt() returns
                            // ""), not fall back to the field's old default.
                            pageDialog.callback(true, promptText)
                        }) { Text("OK") }
                    },
                    dismissButton = {
                        TextButton(onClick = {
                            pageDialog.callback(false, null)
                        }) { Text("Cancel") }
                    },
                )
            }
            if (ask.paused) {
                AskPausedBanner(
                    title = tab.title.value,
                    onResume = { store.setAskPaused(false) },
                    onClose = { store.setAskPaused(false); store.setAskOpen(false) },
                )
            }
            if (ask.panelOpen) {
                AskPagePanel(
                    title = tab.title.value,
                    url = tab.url.value,
                    draft = ask.draft,
                    onDraftChange = { store.setAskDraft(it) },
                    paused = ask.paused,
                    onTogglePause = { store.setAskPaused(!ask.paused) },
                    onSubmit = {
                        val draft = AskPage.askDraft(tab.title.value, tab.url.value, ask.draft)
                        if (draft.isNotBlank()) {
                            store.clearAskDraft()
                            store.setAskPanelOpen(false)
                            if (onAskPage != null) onAskPage(draft) else onOpenInChat?.invoke(tab.url.value, tab.title.value)
                        }
                    },
                    onDismiss = { store.setAskPanelOpen(false) },
                )
            }
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    readerActive && url.isNotBlank() -> {
                        // IMP-170: the live WebView parks (never destroyed)
                        // while the reader shows; exiting re-mounts the
                        // same WebView with its page and scroll intact.
                        ReaderView(
                            store = store,
                            tab = tab,
                            fontStep = readerFontStep,
                            serif = readerSerif,
                            onFontStepChange = { step ->
                                readerFontStep = step.coerceIn(0, 2); saveReaderPrefs()
                            },
                            onSerifChange = { value ->
                                readerSerif = value; saveReaderPrefs()
                            },
                            onExit = { readerActive = false },
                        )
                    }
                    url.isBlank() -> {
                        BrowserStartPage(
                            store = store,
                            onSubmit = { input ->
                                val target = store.urlOrSearch(input)
                                if (target.isNotBlank()) {
                                    tab.webView?.loadUrl(target)
                                        ?: ensureWebView(context, store, tab).loadUrl(target)
                                }
                            },
                            onOpenUrl = { openUrl ->
                                tab.webView?.loadUrl(openUrl)
                                    ?: ensureWebView(context, store, tab).loadUrl(openUrl)
                            },
                        )
                    }
                    else -> {
                        WebViewHost(
                            store = store,
                            tab = tab,
                            modifier = Modifier.fillMaxSize(),
                            isDark = colors.darkEffective,
                        )
                    }
                }
            }
        } else {
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                BrowserStartPage(
                    store = store,
                    onSubmit = { input ->
                        val target = store.urlOrSearch(input)
                        val t = store.newTab(target)
                        ensureWebView(context, store, t).loadUrl(target)
                    },
                    onOpenUrl = { openUrl ->
                        val t = store.newTab(openUrl)
                        ensureWebView(context, store, t).loadUrl(openUrl)
                    },
                )
            }
        }
    }

    Pendingprompts(store = store)

    when (sheet) {
        BrowserSheet.More -> MoreMenuSheet(
            store = store,
            onDismiss = { sheet = null },
            onOpenInChat = onOpenInChat?.let { cb ->
                {
                    val t = store.currentTab
                    if (t != null) cb(t.url.value, t.title.value)
                }
            },
            onShowLibrary = { t -> libraryTab = t; sheet = BrowserSheet.Library },
            onShowFind = { findVisible = true },
            onShowReader = {
                sheet = null
                readerActive = true
            },
            onAskPage = {
                store.setAskOpen(true)
                store.setAskPanelOpen(true)
            },
            onShowSiteSettings = { sheet = BrowserSheet.SiteSettings },
        )
        BrowserSheet.Library -> LibrarySheet(store = store, initialTab = libraryTab, onDismiss = { sheet = null })
        BrowserSheet.SiteSettings -> SiteSettingsSheet(store = store, onDismiss = { sheet = null })
        null -> Unit
    }
}

private enum class BrowserSheet { More, Library, SiteSettings }

@Composable
private fun BrowserTabStrip(store: BrowserStore) {
    val colors = LocalShiinaColors.current
    val tabs by store.tabs.collectAsState()
    val currentId by store.currentTabId.collectAsState()
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        tabs.forEach { tab ->
            val isCurrent = tab.id == currentId
            val title by tab.title.collectAsState()
            val url by tab.url.collectAsState()
            Row(
                modifier = Modifier.clip(RoundedCornerShape(16.dp))
                    .background(if (isCurrent) colors.accentSoft else colors.fill)
                    .clickable { store.switchTab(tab.id) }
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title.ifBlank { url.ifBlank { "New tab" } },
                    style = ShiinaType.Caption, color = if (isCurrent) colors.ink else colors.ink2,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.width(110.dp),
                )
                if (tabs.size > 1) {
                    IconButton(
                        onClick = {
                            // IMP-114: cancel any open JS dialog first so its
                            // JsResult completes (cancel) instead of hanging
                            // the page being torn down.
                            tab.pendingDialog?.callback(false, null)
                            store.closeTab(tab.id)
                        },
                        modifier = Modifier.size(28.dp),
                    ) {
                        Icon(
                            ShiinaIcons.Close, contentDescription = "Close tab",
                            tint = colors.ink3, modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowserHeader(
    tab: BrowserTab?,
    store: BrowserStore,
    onStartPage: Boolean,
    tabCount: Int,
    onBack: () -> Unit,
    onOpenTabs: () -> Unit,
    onOpenMore: () -> Unit,
    readerActive: Boolean = false,
    onToggleReader: (() -> Unit)? = null,
) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    val fallbackUrl = remember { kotlinx.coroutines.flow.MutableStateFlow("") }
    val fallbackFlag = remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
    val url by (tab?.url ?: fallbackUrl).collectAsState()
    val canBack by (tab?.canGoBack ?: fallbackFlag).collectAsState()
    val canForward by (tab?.canGoForward ?: fallbackFlag).collectAsState()
    var editing by remember(tab?.id) { mutableStateOf(false) }
    var draft by remember(tab?.id, url) { mutableStateOf(url) }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(url) {
        if (!editing) draft = url
    }

    Row(
        modifier = Modifier.fillMaxWidth().statusBarsPadding().height(52.dp).padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // One header row for the whole browser. The start page carries its own
        // search field, so this row stays slim there; on a page it also owns
        // back/forward, the address field and reload.
        IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
            Icon(
                ShiinaIcons.ChevronLeft, contentDescription = "Leave the browser",
                tint = colors.ink, modifier = Modifier.size(21.dp),
            )
        }
        if (!onStartPage) {
            IconButton(
                onClick = { tab?.webView?.goBack() },
                enabled = canBack,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    ShiinaIcons.ArrowBack, contentDescription = "Back",
                    tint = if (canBack) colors.ink else colors.ink3.copy(alpha = 0.4f),
                    modifier = Modifier.size(21.dp),
                )
            }
            IconButton(
                onClick = { tab?.webView?.goForward() },
                enabled = canForward,
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    ShiinaIcons.ArrowForward, contentDescription = "Forward",
                    tint = if (canForward) colors.ink else colors.ink3.copy(alpha = 0.4f),
                    modifier = Modifier.size(21.dp),
                )
            }

            Box(
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(20.dp))
                    .background(colors.fill).padding(horizontal = 12.dp, vertical = 8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
                        cursorBrush = SolidColor(colors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(
                            onGo = {
                                val target = store.urlOrSearch(draft)
                                val page = tab
                                if (page != null && target.isNotBlank()) {
                                    page.webView?.loadUrl(target)
                                        ?: ensureWebView(context, store, page).loadUrl(target)
                                }
                                editing = false
                                focusManager.clearFocus()
                            },
                        ),
                        // IMP-089: while focused, redirects/url updates must not
                        // clobber typed text; LaunchedEffect(url) only syncs
                        // draft when !editing. onGo above (and clearFocus on
                        // blur via this callback) re-enables syncing.
                        modifier = Modifier.weight(1f).onFocusChanged { editing = it.isFocused },
                        decorationBox = { inner ->
                            Box {
                                if (draft.isEmpty() && !editing) {
                                    Text(
                                        "Search or enter address", style = ShiinaType.Body, color = colors.ink3,
                                    )
                                }
                                inner()
                            }
                        },
                    )
                    // IMP-089: trailing clear (×) — clears the draft only;
                    // current page url is untouched until Go/search submits.
                    if (draft.isNotEmpty()) {
                        Icon(
                            ShiinaIcons.Close,
                            contentDescription = "Clear address",
                            tint = colors.ink3,
                            modifier = Modifier.size(18.dp).clickable { draft = "" },
                        )
                    }
                }
            }
            IconButton(onClick = { tab?.webView?.reload() }, modifier = Modifier.size(36.dp)) {
                Icon(
                    ShiinaIcons.Retry, contentDescription = "Reload",
                    tint = colors.ink, modifier = Modifier.size(20.dp),
                )
            }
            // IMP-170: reader toggle in the chrome (book icon, tinted while
            // reader mode is on). Tapping it again restores the live page.
            if (onToggleReader != null) {
                IconButton(onClick = onToggleReader, modifier = Modifier.size(36.dp)) {
                    Box(
                        modifier = Modifier.size(28.dp)
                            .clip(CircleShape)
                            .background(if (readerActive) colors.accentSoft else colors.fill),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            ShiinaIcons.Book, contentDescription = "Reader mode",
                            tint = if (readerActive) colors.accent else colors.ink2,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }
            }
        } else {
            Spacer(Modifier.weight(1f))
        }
        IconButton(onClick = onOpenTabs, modifier = Modifier.size(36.dp)) {
            Box(
                modifier = Modifier.size(26.dp).clip(CircleShape).background(colors.fill),
                contentAlignment = Alignment.Center,
            ) {
                Text("$tabCount", style = ShiinaType.Caption, color = colors.ink)
            }
        }
        IconButton(onClick = onOpenMore, modifier = Modifier.size(36.dp)) {
            Icon(
                ShiinaIcons.MoreDots, contentDescription = "More",
                tint = colors.ink, modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
private fun Pendingprompts(store: BrowserStore) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    val permission by store.pendingPermission.collectAsState()
    val external by store.pendingExternalLink.collectAsState()

    permission?.let { p ->
        AlertDialog(
            onDismissRequest = {
                p.grant(false)
                store.clearPermission()
            },
            title = { Text("Allow site access?", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Text(
                    "${p.host.ifBlank { "This page" }} asked for: ${p.resources.joinToString(", ")}. " +
                        "Allow grants for this visit; Block denies this request. Nothing is saved either way — " +
                        "you will be asked again next time.",
                    style = ShiinaType.Body, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    p.grant(true)
                    store.clearPermission()
                }) { Text("Allow", color = colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = {
                    p.grant(false)
                    store.clearPermission()
                }) { Text("Block", color = colors.ink2) }
            },
            containerColor = colors.surface,
        )
    }

    external?.let { l ->
        AlertDialog(
            onDismissRequest = { store.clearExternalLink() },
            title = { Text("Open in another app?", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Text(
                    "This page wants to open:\n${l.url}",
                    style = ShiinaType.Body, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    launchExternalLink(context, l.url)
                    store.clearExternalLink()
                }) { Text("Open", color = colors.accent) }
            },
            dismissButton = {
                TextButton(onClick = { store.clearExternalLink() }) {
                    Text("Cancel", color = colors.ink2)
                }
            },
            containerColor = colors.surface,
        )
    }
}

@Composable
private fun FindBar(tab: BrowserTab, onClose: () -> Unit) {
    val colors = LocalShiinaColors.current
    var query by remember { mutableStateOf("") }
    var matchInfo by remember { mutableStateOf("") }
    DisposableEffect(tab.webView) {
        tab.webView?.setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
            matchInfo = if (numberOfMatches == 0 && isDoneCounting) "0/0"
            else "$activeMatchOrdinal/$numberOfMatches"
        }
        onDispose { tab.webView?.setFindListener(null) }
    }
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.surface)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(ShiinaIcons.Search, contentDescription = null, tint = colors.ink3)
        Spacer(Modifier.width(8.dp))
        BasicTextField(
            value = query,
            onValueChange = { query = it; tab.webView?.findAllAsync(it) },
            singleLine = true,
            textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
            cursorBrush = SolidColor(colors.accent),
            modifier = Modifier.weight(1f),
            decorationBox = { inner ->
                if (query.isEmpty()) {
                    Text("Find in page", style = ShiinaType.Body, color = colors.ink3)
                }
                inner()
            },
        )
        if (matchInfo.isNotEmpty()) {
            Text(matchInfo, style = ShiinaType.Caption, color = colors.ink3)
            Spacer(Modifier.width(4.dp))
        }
        TextButton(onClick = { tab.webView?.findNext(true) }) {
            Text("Next", color = colors.accent)
        }
        TextButton(onClick = { tab.webView?.findNext(false) }) {
            Text("Prev", color = colors.accent)
        }
        IconButton(onClick = onClose) {
            Icon(ShiinaIcons.Close, contentDescription = "Close find", tint = colors.ink2)
        }
    }
}

// ----------------------------------------------------------------------
// IMP-116 login banner: shown only when the page actually shows a
// password field and the host has no session cookies (no saved-login
// store exists in this repo; cookie presence is the only host signal).
// Dismissal is per host for this composition; "Sign in" scrolls the
// page to its login form via the evaluateJavascript callback, else
// falls back to reloading the current url.

@Composable
private fun LoginBanner(
    tab: BrowserTab,
    store: BrowserStore,
    onOpenSiteSettings: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    val url by tab.url.collectAsState()
    val host = remember(url) { browserHostOf(url) }
    var signedIn by remember(tab.id, host) { mutableStateOf<Boolean?>(null) }
    var hasPasswordField by remember(tab.id, host) { mutableStateOf(false) }
    var dismissed by remember(tab.id, host) { mutableStateOf(false) }
    var checking by remember(tab.id, host) { mutableStateOf(false) }

    LaunchedEffect(tab.id, host, url) {
        if (host.isBlank()) return@LaunchedEffect
        // IMP-116: re-check on every url, same-host navigation included —
        // the old signedIn latch kept the first page's verdict forever.
        checking = true
        hasPasswordField = false
        signedIn = null
        val looksSignedIn = withContext(kotlinx.coroutines.Dispatchers.IO) { browserLooksSignedIn(context, url) }
        val wv = tab.webView
        if (wv == null) {
            // No WebView yet: no password-field signal, banner stays hidden.
            checking = false
            return@LaunchedEffect
        }
        val field = kotlinx.coroutines.suspendCancellableCoroutine<Boolean> { cont ->
            cont.invokeOnCancellation { }
            pageHasPasswordField(wv) { if (cont.isActive) cont.resume(it) }
        }
        hasPasswordField = field
        // IMP-116: without a sign-in form there is nothing to nag about —
        // treat cookie-less pages with no password field as signed-in for
        // banner purposes (banner hidden), never the reverse.
        signedIn = looksSignedIn || !field
        checking = false
    }

    if (host.isBlank() || dismissed || signedIn == true || !hasPasswordField) return
    Row(
        modifier = Modifier.fillMaxWidth().background(colors.accentSoft)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            when {
                checking || signedIn == null -> "Checking sign-in for $host…"
                else -> "You may not be signed in on $host"
            },
            style = ShiinaType.Caption, color = colors.ink,
            modifier = Modifier.weight(1f),
        )
        Text(
            "Sign in", style = ShiinaType.Caption, color = colors.accent,
            modifier = Modifier.clickable {
                val wv = tab.webView
                if (wv != null) {
                    // IMP-116: fall back to reload only from the async JS
                    // callback (false = no password field any more).
                    scrollPageToLogin(wv) { scrolled -> if (!scrolled) onOpenUrl(url) }
                } else {
                    onOpenUrl(url)
                }
            }.padding(horizontal = 8.dp, vertical = 6.dp),
        )
        Text(
            "Settings", style = ShiinaType.Caption, color = colors.ink2,
            modifier = Modifier.clickable { onOpenSiteSettings() }.padding(horizontal = 8.dp, vertical = 6.dp),
        )
        IconButton(onClick = { dismissed = true }, modifier = Modifier.size(28.dp)) {
            Icon(ShiinaIcons.Close, contentDescription = "Dismiss sign-in banner", tint = colors.ink3,
                modifier = Modifier.size(16.dp))
        }
    }
    @Suppress("UNUSED_EXPRESSION") store
}

internal fun browserHostOf(url: String): String =
    runCatching { android.net.Uri.parse(url).host }.getOrNull().orEmpty()

/**
 * True when the host already has session cookies (IMP-116): any cookie
 * for [url] counts as looking signed-in. There is no saved-login host
 * store in this repo, so this cookie check is the only host signal;
 * its absence alone never raises the banner — the caller also requires
 * [pageHasPasswordField] to see a real sign-in form first.
 */
internal fun browserLooksSignedIn(context: android.content.Context, url: String): Boolean {
    val cookies = runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull()
    return !cookies.isNullOrBlank()
}

/** True when the page shows a password field (a real sign-in form). Async:
 *  invokes [onResult] from the evaluateJavascript callback (IMP-116 — the
 *  old synchronous read always saw `false` before the callback ran). */
internal fun pageHasPasswordField(
    webView: android.webkit.WebView,
    onResult: (Boolean) -> Unit,
) {
    webView.evaluateJavascript(
        "(function(){return document.querySelector('input[type=password]')?'1':'0';})()",
    ) { result -> onResult(result?.trim('"') == "1") }
}

/** IMP-116: scrolls the page to its first password field and invokes
 *  [onResult] from the evaluateJavascript callback (true iff a field was
 *  found and scrolled to) — never synchronously, unlike the old helper
 *  that returned false before its callback ran. Callers fall back to
 *  reloading only when [onResult] reports false. */
internal fun scrollPageToLogin(
    webView: android.webkit.WebView,
    onResult: (Boolean) -> Unit,
) {
    webView.evaluateJavascript(
        "(function(){var el=document.querySelector('input[type=password]');if(!el)return '0';" +
            "el.scrollIntoView({block:'center'});return '1';})()",
    ) { result -> onResult(result?.trim('"') == "1") }
}
