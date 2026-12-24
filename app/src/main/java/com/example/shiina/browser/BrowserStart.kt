package com.example.shiina.browser

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.util.Optional
import android.net.Uri
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.shiina.R
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaIcons
import com.example.shiina.ui.theme.ShiinaType
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.files.ShareFileExporter
import com.example.shiina.settings.AppFacts
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The new-tab start page (P129): search field (submits through the
 * WebPort search path — the store's persisted engine), frequent sites,
 * recent history, bookmarks, and the engine picker. Everything shown
 * is real persisted store state.
 */
@Composable
fun BrowserStartPage(
    store: BrowserStore,
    onSubmit: (String) -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    val colors = LocalShiinaColors.current
    val history by store.history.collectAsState()
    val bookmarks by store.bookmarks.collectAsState()
    val engineId by store.searchEngineId.collectAsState()
    var query by remember { mutableStateOf("") }
    var enginePickerVisible by remember { mutableStateOf(false) }
    var editFavorites by remember { mutableStateOf(false) }
    var showLibrary by remember { mutableStateOf(false) }
    var addFavoriteOpen by remember { mutableStateOf(false) }
    var favoriteUrl by remember { mutableStateOf("") }
    val dayFormat = remember { SimpleDateFormat("MMM d", Locale.US) }

    // Favorites: bookmarked pages first, then the most visited, de-duplicated.
    val favoriteUrls = (bookmarks.map { it.url } + store.frequentSites(8).map { it.url })
        .distinct().take(7)
    val favorites = favoriteUrls.mapNotNull { url ->
        bookmarks.firstOrNull { it.url == url }?.let {
            FavoriteTile(favoriteLabel(it.title, it.url), it.url, it.id)
        } ?: history.firstOrNull { it.url == url }?.let {
            FavoriteTile(favoriteLabel(it.title, it.url), it.url, null)
        }
    }
    val tiles = favorites + FavoriteTile("Add", "", null)

    Column(
        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
    ) {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(28.dp))
                .background(colors.surface).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ShiinaIcons.Search, contentDescription = null, tint = colors.ink3, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit(query) }, onGo = { onSubmit(query) }),
                modifier = Modifier.weight(1f),
                decorationBox = { inner ->
                    if (query.isEmpty()) {
                        Text("Search or type a URL", style = ShiinaType.Body, color = colors.ink3)
                    }
                    inner()
                },
            )
        }
        Text(
            "Search with ${store.searchEngine.label}",
            style = ShiinaType.Caption, color = colors.ink3, textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.CenterHorizontally)
                .clickable { enginePickerVisible = true }.padding(horizontal = 12.dp, vertical = 8.dp),
        )
        Spacer(Modifier.height(14.dp))

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Favorites", style = ShiinaType.Label, color = colors.ink3, modifier = Modifier.weight(1f))
            Text(
                if (editFavorites) "Done" else "Edit",
                style = ShiinaType.Body, color = colors.ink,
                modifier = Modifier.clickable { editFavorites = !editFavorites }.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        tiles.chunked(4).forEach { rowTiles ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowTiles.forEach { tile ->
                    val isAdd = tile.url.isEmpty()
                    Column(
                        modifier = Modifier.weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            modifier = Modifier.size(66.dp)
                                .clip(androidx.compose.foundation.shape.RoundedCornerShape(20.dp))
                                .background(colors.surface)
                                .clickable {
                                    when {
                                        // Checklist #20: preselect the newest
                                        // visited page — the common case is
                                        // pinning where you just were, not
                                        // typing a URL from memory.
                                        isAdd -> { favoriteUrl = history.firstOrNull()?.url.orEmpty(); addFavoriteOpen = true }
                                        editFavorites -> Unit
                                        else -> onOpenUrl(tile.url)
                                    }
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isAdd) {
                                Icon(ShiinaIcons.Plus, contentDescription = "Add favorite", tint = colors.ink3, modifier = Modifier.size(26.dp))
                            } else {
                                SiteIcon(tile.url, 36.dp)
                            }
                            if (editFavorites && !isAdd) {
                                Box(
                                    modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                                        .size(20.dp).clip(CircleShape).background(colors.ink)
                                        .clickable {
                                            if (tile.bookmarkId != null) store.deleteBookmark(tile.bookmarkId)
                                            else store.removeHistoryEntry(tile.url)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(ShiinaIcons.Close, contentDescription = "Remove favorite", tint = colors.surface, modifier = Modifier.size(12.dp))
                                }
                            }
                        }
                        Text(
                            tile.label, style = ShiinaType.Caption, color = colors.ink2,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                repeat(4 - rowTiles.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Bookmarks", style = ShiinaType.Label, color = colors.ink3)
        }
        Spacer(Modifier.height(8.dp))
        if (bookmarks.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth()
                    .clip(androidx.compose.foundation.shape.RoundedCornerShape(28.dp))
                    .background(colors.surface).padding(horizontal = 18.dp, vertical = 18.dp),
            ) {
                Text(
                    "Open a page, then tap \"Add bookmark\" under \"More\"",
                    style = ShiinaType.Body, color = colors.ink3,
                )
            }
        } else {
            GroupCard {
                bookmarks.take(20).forEachIndexed { idx, b ->
                    ListRow(
                        title = b.title, subtitle = b.url, first = idx == 0, chevron = false,
                        onClick = { onOpenUrl(b.url) },
                    )
                }
            }
        }
        Spacer(Modifier.height(20.dp))

        val recent = store.recentHistory(20)
        if (recent.isNotEmpty()) {
            Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Recently opened", style = ShiinaType.Label, color = colors.ink3, modifier = Modifier.weight(1f))
                Text(
                    "All", style = ShiinaType.Body, color = colors.ink,
                    modifier = Modifier.clickable { showLibrary = true }.padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            GroupCard {
                recent.take(12).forEachIndexed { idx, e ->
                    Column {
                        if (idx > 0) {
                            Box(
                                Modifier.fillMaxWidth().padding(start = 56.dp)
                                    .height(0.5.dp).background(colors.hair),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().clickable { onOpenUrl(e.url) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                                SiteIcon(e.url, 26.dp)
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    e.title.ifBlank { e.url }, style = ShiinaType.BodyStrong, color = colors.ink,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    browserHostOf(e.url).ifBlank { e.url },
                                    style = ShiinaType.Caption, color = colors.ink3,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                dayFormat.format(Date(e.visitedAt)),
                                style = ShiinaType.Caption, color = colors.ink3,
                            )
                        }
                    }
                }
            }
        }

        if (history.isEmpty() && bookmarks.isEmpty()) {
            FooterNote("Pages you visit, bookmark, and download will show up here.")
        }
        Spacer(Modifier.height(16.dp))
    }

    if (enginePickerVisible) {
        EnginePickerSheet(
            currentId = engineId,
            onPick = { id ->
                store.setSearchEngine(id)
                enginePickerVisible = false
            },
            onDismiss = { enginePickerVisible = false },
        )
    }
    if (showLibrary) {
        LibrarySheet(store = store, initialTab = LibraryTab.History, onDismiss = { showLibrary = false })
    }
    if (addFavoriteOpen) {
        AlertDialog(
            onDismissRequest = { addFavoriteOpen = false },
            title = { Text("Add favorite", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Box(
                    modifier = Modifier.fillMaxWidth()
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .background(colors.fill).padding(horizontal = 14.dp, vertical = 12.dp),
                ) {
                    BasicTextField(
                        value = favoriteUrl, onValueChange = { favoriteUrl = it }, singleLine = true,
                        textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            if (favoriteUrl.isEmpty()) {
                                Text("Site address, e.g. example.com", style = ShiinaType.Body, color = colors.ink3)
                            }
                            inner()
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val raw = favoriteUrl.trim()
                        val url = if (raw.contains("://")) raw else "https://$raw"
                        store.addBookmark(browserHostOf(url).ifBlank { raw }, url)
                        addFavoriteOpen = false
                    },
                    enabled = favoriteUrl.isNotBlank(),
                ) { Text("Save", color = colors.accent) }
            },
            dismissButton = { TextButton(onClick = { addFavoriteOpen = false }) { Text("Cancel", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }
}

private data class FavoriteTile(val label: String, val url: String, val bookmarkId: String?)

private fun favoriteLabel(title: String, url: String): String {
    val host = browserHostOf(url).removePrefix("www.")
    val text = title.ifBlank { host }
    return if (text.length > 26) host.ifBlank { text } else text
}

// IMP-020: bounded LRU with negative caching. A null value (Optional.empty)
// records "this host has no usable icon" so repeat visits do not re-fetch.
// 256 KB cap counts decoded bitmap bytes so retained icons stay small.
private val faviconCache: LruCache<String, Optional<Bitmap>> = object : LruCache<String, Optional<Bitmap>>(256 * 1024) {
    override fun sizeOf(key: String, value: Optional<Bitmap>): Int =
        value.orElse(null)?.let { it.byteCount.coerceAtLeast(1) } ?: 1
}

/** The site's own icon (its /favicon.ico), cached per host; a globe while it loads or when the site has none. */
@Composable
private fun SiteIcon(url: String, size: androidx.compose.ui.unit.Dp) {
    val colors = LocalShiinaColors.current
    val bmp = rememberSiteFavicon(url)
    if (bmp != null) {
        Image(
            bitmap = bmp.asImageBitmap(), contentDescription = null,
            modifier = Modifier.size(size), contentScale = ContentScale.Fit,
        )
    } else {
        Icon(ShiinaIcons.Globe, contentDescription = null, tint = colors.ink2, modifier = Modifier.size(size * 0.8f))
    }
}

@Composable
private fun rememberSiteFavicon(url: String): Bitmap? {
    val host = remember(url) { browserHostOf(url) }
    var icon by remember(url) {
        mutableStateOf(synchronized(faviconCache) { faviconCache.get(host)?.orElse(null) })
    }
    LaunchedEffect(host) {
        if (icon == null && host.isNotBlank()) {
            if (synchronized(faviconCache) { faviconCache.get(host) } != null) return@LaunchedEffect
            val bmp = withContext(Dispatchers.IO) { fetchSiteFavicon(host) }
            synchronized(faviconCache) { faviconCache.put(host, Optional.ofNullable(bmp)) }
            icon = bmp
        }
    }
    return icon
}

private fun fetchSiteFavicon(host: String): Bitmap? = runCatching {
    val conn = (URL("https://$host/favicon.ico").openConnection() as HttpURLConnection).apply {
        connectTimeout = 4_000
        readTimeout = 4_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "Mozilla/5.0")
    }
    try {
        // IMP-020: cap the download before decoding (a hostile icon must not
        // force a full-size decode); downscale below still applies.
        val bytes = conn.inputStream.use { input ->
            val buf = ByteArray(256 * 1024)
            var off = 0
            val tmp = ByteArray(8 * 1024)
            while (off < buf.size) {
                val n = input.read(tmp)
                if (n <= 0) break
                val take = minOf(n, buf.size - off)
                System.arraycopy(tmp, 0, buf, off, take)
                off += take
            }
            if (off == buf.size) buf else buf.copyOf(off)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } finally {
        conn.disconnect()
    }
}.getOrNull()?.let { bmp ->
    if (bmp.width > 96 || bmp.height > 96) Bitmap.createScaledBitmap(bmp, 96, 96, true) else bmp
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EnginePickerSheet(currentId: String, onPick: (String) -> Unit, onDismiss: () -> Unit) {
    val colors = LocalShiinaColors.current
    val sheetState = rememberModalBottomSheetState()
    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = sheetState, containerColor = colors.surface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Search engine", style = ShiinaType.Title, color = colors.ink)
            Spacer(Modifier.height(8.dp))
            SEARCH_ENGINES.forEach { engine ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable { onPick(engine.id) }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(engine.label, style = ShiinaType.Body, color = colors.ink, modifier = Modifier.weight(1f))
                    if (engine.id == currentId) {
                        Icon(ShiinaIcons.Check, contentDescription = "Selected", tint = colors.accent)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

// ----------------------------------------------------------------------
// Page sheets (P130)
// ----------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MoreMenuSheet(
    store: BrowserStore,
    onDismiss: () -> Unit,
    onOpenInChat: (() -> Unit)?,
    onShowLibrary: (LibraryTab) -> Unit,
    onShowFind: () -> Unit,
    onShowReader: (() -> Unit)? = null,
    onAskPage: (() -> Unit)? = null,
    onShowSiteSettings: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val tab = store.currentTab
    val url = tab?.url?.collectAsState()?.value.orEmpty()
    val title = tab?.title?.collectAsState()?.value.orEmpty()
    var confirmClear by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState()

    ModalBottomSheet(
        onDismissRequest = onDismiss, sheetState = sheetState, containerColor = colors.surface,
    ) {
        Column(modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text(title.ifBlank { "Page" }, style = ShiinaType.Title, color = colors.ink, maxLines = 1)
            if (url.isNotBlank()) {
                Text(url, style = ShiinaType.Caption, color = colors.ink3, maxLines = 2)
            }
            Spacer(Modifier.height(8.dp))

            SheetRow("Reload", ShiinaIcons.Retry) {
                tab?.webView?.reload()
                onDismiss()
            }
            SheetRow("Share page link", ShiinaIcons.Share) {
                if (url.isNotBlank()) {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, url)
                        putExtra(Intent.EXTRA_SUBJECT, title)
                    }
                    context.startActivity(Intent.createChooser(intent, "Share page link"))
                }
                onDismiss()
            }
            if (onOpenInChat != null) {
                SheetRow("Open in Shiina chat", ShiinaIcons.Link) {
                    onOpenInChat()
                    onDismiss()
                }
            }
            SheetRow("Add bookmark", ShiinaIcons.Star) {
                if (url.isNotBlank()) store.addBookmark(title, url)
                onDismiss()
            }
            SheetRow("Bookmarks", ShiinaIcons.Star) { onShowLibrary(LibraryTab.Bookmarks) }
            SheetRow("Tabs", ShiinaIcons.Grid) { onShowLibrary(LibraryTab.Tabs) }
            SheetRow("History", ShiinaIcons.Clock) { onShowLibrary(LibraryTab.History) }
            SheetRow("Find in page", ShiinaIcons.Search) {
                onShowFind()
                onDismiss()
            }
            if (onShowReader != null && url.isNotBlank()) {
                SheetRow(stringResource(R.string.reader_view_title), ShiinaIcons.Book) { onShowReader() }
            }
            SheetRow("Downloads", ShiinaIcons.Download) { onShowLibrary(LibraryTab.Downloads) }
            if (onAskPage != null) {
                SheetRow("Ask about this page", ShiinaIcons.Link) { onAskPage() }
            }
            if (onShowSiteSettings != null) {
                SheetRow("Site settings", ShiinaIcons.Shield) { onShowSiteSettings() }
            }
            SheetRow("Clear browsing data", ShiinaIcons.Trash, danger = true) {
                confirmClear = true
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear browsing data?", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Text(
                    "This removes cookies and cached page data for every tab. Bookmarks, history and downloads stay.",
                    style = ShiinaType.Body, color = colors.ink2,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    store.clearBrowsingData()
                    confirmClear = false
                    onDismiss()
                }) { Text("Clear", color = colors.bad) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = colors.ink2) }
            },
            containerColor = colors.surface,
        )
    }
}

@Composable
private fun SheetRow(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalShiinaColors.current
    Row(
        modifier = Modifier.fillMaxWidth().clickable { onClick() }.padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            icon, contentDescription = null,
            tint = if (danger) colors.bad else colors.ink2,
            modifier = Modifier.size(22.dp),
        )
        Spacer(Modifier.width(14.dp))
        Text(label, style = ShiinaType.Body, color = if (danger) colors.bad else colors.ink)
    }
}

/**
 * Checklist #22: the one Library sheet. Bookmarks, History, Downloads and
 * Tabs were four near-identical list sheets behind the More menu; they are
 * now four tabs of this sheet (chip switch on top, MiniAppActivitySheet
 * pattern). Switching tabs only changes [tab] — it never deletes, clears or
 * closes anything; every destructive action keeps its existing confirm
 * dialog inside its section content below. Site settings and Reader stay
 * separate sheets: they act on the current page, not on the library lists.
 */
enum class LibraryTab(val label: String) {
    Bookmarks("Bookmarks"),
    History("History"),
    Downloads("Downloads"),
    Tabs("Tabs"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibrarySheet(store: BrowserStore, initialTab: LibraryTab, onDismiss: () -> Unit) {
    val colors = LocalShiinaColors.current
    var tab by remember(initialTab) { mutableStateOf(initialTab) }
    val sheetState = rememberModalBottomSheetState()
    val bookmarkCount by store.bookmarks.collectAsState()
    val historyCount by store.history.collectAsState()
    val downloadsCount by store.downloads.collectAsState()
    val tabsCount by store.tabs.collectAsState()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = colors.surface) {
        Column(
            modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text("Library", style = ShiinaType.Title, color = colors.ink)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                LibraryTab.entries.forEach { t ->
                    val count = when (t) {
                        LibraryTab.Bookmarks -> bookmarkCount.size
                        LibraryTab.History -> historyCount.size
                        LibraryTab.Downloads -> downloadsCount.size
                        LibraryTab.Tabs -> tabsCount.size
                    }
                    SelectChip(
                        if (count > 0) "${t.label} ($count)" else t.label,
                        selected = tab == t,
                    ) { tab = t }
                }
            }
            when (tab) {
                LibraryTab.Bookmarks -> BookmarksContent(store = store, onDismiss = onDismiss)
                LibraryTab.History -> HistoryContent(store = store, onDismiss = onDismiss)
                LibraryTab.Downloads -> DownloadsContent(store = store)
                LibraryTab.Tabs -> TabsContent(store = store, onDismiss = onDismiss)
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

/** Bookmarks section (was BookmarksSheet): Add current / Rename / Delete confirm unchanged. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BookmarksContent(store: BrowserStore, onDismiss: () -> Unit) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    val bookmarks by store.bookmarks.collectAsState()
    val tab = store.currentTab
    val currentUrl = tab?.url?.collectAsState()?.value.orEmpty()
    val currentTitle = tab?.title?.collectAsState()?.value.orEmpty()
    var addDialog by remember { mutableStateOf(false) }
    var newTitle by remember { mutableStateOf("") }
    var renameTarget by remember { mutableStateOf<Bookmark?>(null) }
    var renameText by remember { mutableStateOf("") }
    var deleteTarget by remember { mutableStateOf<Bookmark?>(null) }
    // IMP-052: headless creation respects an explicit per-site "always
    // darken"; follow-theme defaults to off until WebViewHost syncs the
    // live theme at mount.
    fun darkAllowedFor(url: String): Boolean =
        BrowserSitePrefs.hostOf(url)?.let {
            BrowserSitePrefs.site(context, it).darkenPages
        } ?: false

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { newTitle = currentTitle; addDialog = true }, enabled = currentUrl.isNotBlank()) {
                Text("Add current", color = colors.accent)
            }
        }
        if (bookmarks.isEmpty()) {
            FooterNote("No bookmarks yet. Add the current page from here or the page menu.")
        } else {
            bookmarks.forEach { b ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable {
                        val t = store.currentTab ?: store.newTab()
                        val wv = t.webView ?: ensureWebView(context, store, t)
                        WebViewDarkening.apply(wv, darkAllowedFor(b.url))
                        wv.loadUrl(b.url)
                        onDismiss()
                    }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(b.title, style = ShiinaType.Body, color = colors.ink, maxLines = 1)
                        Text(b.url, style = ShiinaType.Caption, color = colors.ink3, maxLines = 1)
                    }
                    IconButton(onClick = { renameTarget = b; renameText = b.title }) {
                        Icon(ShiinaIcons.Pencil, contentDescription = "Rename", tint = colors.ink3)
                    }
                    IconButton(onClick = { deleteTarget = b }) {
                        Icon(ShiinaIcons.Trash, contentDescription = "Delete", tint = colors.bad)
                    }
                }
            }
        }
    }

    if (addDialog) {
        AlertDialog(
            onDismissRequest = { addDialog = false },
            title = { Text("Bookmark this page", style = ShiinaType.Title, color = colors.ink) },
            text = {
                Column {
                    Text(currentUrl, style = ShiinaType.Caption, color = colors.ink3)
                    Spacer(Modifier.height(10.dp))
                    BasicTextField(
                        value = newTitle, onValueChange = { newTitle = it }, singleLine = true,
                        textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
                        cursorBrush = SolidColor(colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                        decorationBox = { inner ->
                            if (newTitle.isEmpty()) Text("Title", style = ShiinaType.Body, color = colors.ink3)
                            inner()
                        },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    store.addBookmark(newTitle.ifBlank { currentUrl }, currentUrl)
                    addDialog = false
                }) { Text("Save", color = colors.accent) }
            },
            dismissButton = { TextButton(onClick = { addDialog = false }) { Text("Cancel", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }

    renameTarget?.let { b ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename bookmark", style = ShiinaType.Title, color = colors.ink) },
            text = {
                BasicTextField(
                    value = renameText, onValueChange = { renameText = it }, singleLine = true,
                    textStyle = TextStyle(color = colors.ink, fontSize = ShiinaType.Body.fontSize),
                    cursorBrush = SolidColor(colors.accent),
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = { store.renameBookmark(b.id, renameText); renameTarget = null }) {
                    Text("Save", color = colors.accent)
                }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }

    deleteTarget?.let { b ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete bookmark?", style = ShiinaType.Title, color = colors.ink) },
            text = { Text(b.title, style = ShiinaType.Body, color = colors.ink2) },
            confirmButton = {
                TextButton(onClick = { store.deleteBookmark(b.id); deleteTarget = null }) {
                    Text("Delete", color = colors.bad)
                }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }
}

/** Tabs section (was TabsSheet): New tab / switch / close / Close all confirm unchanged. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TabsContent(store: BrowserStore, onDismiss: () -> Unit) {
    val colors = LocalShiinaColors.current
    val tabs by store.tabs.collectAsState()
    val currentId by store.currentTabId.collectAsState()
    var confirmCloseAll by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { confirmCloseAll = true }, enabled = tabs.size > 0) {
                Text("Close all", color = colors.bad)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().clickable {
                val t = store.newTab()
                store.switchTab(t.id)
                onDismiss()
            }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(ShiinaIcons.Plus, contentDescription = null, tint = colors.ink2, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Text("New tab", style = ShiinaType.Body, color = colors.ink)
        }
        tabs.forEach { tab ->
            val title by tab.title.collectAsState()
            val url by tab.url.collectAsState()
            Row(
                modifier = Modifier.fillMaxWidth().clickable {
                    store.switchTab(tab.id); onDismiss()
                }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        title.ifBlank { url.ifBlank { "New tab" } },
                        style = ShiinaType.BodyStrong, color = colors.ink, maxLines = 1,
                    )
                    if (url.isNotBlank()) {
                        Text(url, style = ShiinaType.Caption, color = colors.ink3, maxLines = 1)
                    }
                }
                if (tab.id == currentId) {
                    Icon(ShiinaIcons.Check, contentDescription = "Current tab", tint = colors.accent)
                    Spacer(Modifier.width(4.dp))
                }
                if (tabs.size > 1) {
                    IconButton(onClick = { store.closeTab(tab.id) }) {
                        Icon(ShiinaIcons.Close, contentDescription = "Close tab", tint = colors.ink3)
                    }
                }
            }
        }
    }

    if (confirmCloseAll) {
        AlertDialog(
            onDismissRequest = { confirmCloseAll = false },
            title = { Text("Close all tabs?", style = ShiinaType.Title, color = colors.ink) },
            text = { Text("Every open page will close.", style = ShiinaType.Body, color = colors.ink2) },
            confirmButton = {
                TextButton(onClick = { store.closeAllTabs(); confirmCloseAll = false; onDismiss() }) {
                    Text("Close all", color = colors.bad)
                }
            },
            dismissButton = { TextButton(onClick = { confirmCloseAll = false }) { Text("Cancel", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }
}

/** History section (was HistorySheet): Clear all confirm unchanged. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HistoryContent(store: BrowserStore, onDismiss: () -> Unit) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    val history by store.history.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    // IMP-052: headless creation respects an explicit per-site "always
    // darken"; follow-theme defaults to off until WebViewHost syncs the
    // live theme at mount.
    fun darkAllowedFor(url: String): Boolean =
        BrowserSitePrefs.hostOf(url)?.let {
            BrowserSitePrefs.site(context, it).darkenPages
        } ?: false
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { confirmClear = true }, enabled = history.isNotEmpty()) {
                Text("Clear all", color = colors.bad)
            }
        }
        if (history.isEmpty()) {
            FooterNote("Nothing visited yet.")
        } else {
            store.recentHistory(60).forEach { e ->
                Row(
                    modifier = Modifier.fillMaxWidth().clickable {
                        val t = store.currentTab ?: store.newTab()
                        val wv = t.webView ?: ensureWebView(context, store, t)
                        WebViewDarkening.apply(wv, darkAllowedFor(e.url))
                        wv.loadUrl(e.url)
                        onDismiss()
                    }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(e.title.ifBlank { e.url }, style = ShiinaType.Body, color = colors.ink, maxLines = 1)
                        Text(e.url, style = ShiinaType.Caption, color = colors.ink3, maxLines = 1)
                        Text(dateFormat.format(Date(e.visitedAt)), style = ShiinaType.Micro, color = colors.ink3)
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Clear history?", style = ShiinaType.Title, color = colors.ink) },
            text = { Text("All visited pages will be forgotten.", style = ShiinaType.Body, color = colors.ink2) },
            confirmButton = {
                TextButton(onClick = { store.clearHistory(); confirmClear = false; onDismiss() }) {
                    Text("Clear", color = colors.bad)
                }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel", color = colors.ink2) } },
            containerColor = colors.surface,
        )
    }
}

/** Downloads section (was DownloadsSheet): cancel/resume/open/share/copy unchanged. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadsContent(store: BrowserStore) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    val downloads by store.downloads.collectAsState()

    Column(modifier = Modifier.fillMaxWidth()) {
        Spacer(Modifier.height(8.dp))
        if (downloads.isEmpty()) {
            FooterNote("Nothing downloaded in this browser yet.")
        } else {
            downloads.forEach { d ->
                val file = File(d.path)
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(d.fileName, style = ShiinaType.Body, color = colors.ink, maxLines = 1)
                            Text(
                                when (d.status) {
                                    "done" -> "${AppFacts.formatBytes(d.bytes)} · ${d.path}"
                                    "failed" -> "Failed${d.error?.let { ": $it" }.orEmpty()}"
                                    "cancelled" -> "Cancelled · ${AppFacts.formatBytes(d.bytes)} kept"
                                    else -> "Downloading · ${AppFacts.formatBytes(d.bytes)}" +
                                        if (d.totalBytes > 0L) " of ${AppFacts.formatBytes(d.totalBytes)}" else ""
                                },
                                style = ShiinaType.Caption, color = colors.ink3, maxLines = 2,
                            )
                        }
                        if (d.status == "running") {
                            IconButton(onClick = { store.webPort.cancelDownload(d.id) }) {
                                Icon(ShiinaIcons.Close, contentDescription = "Cancel download", tint = colors.bad)
                            }
                        }
                        if (d.status == "failed" || d.status == "cancelled") {
                            IconButton(onClick = { store.webPort.resumeDownload(d.id) }) {
                                Icon(
                                    if (d.status == "cancelled") ShiinaIcons.Download else ShiinaIcons.Retry,
                                    contentDescription = if (d.status == "cancelled") "Resume download" else "Retry download",
                                    tint = colors.accent,
                                )
                            }
                        }
                        if (d.status == "done" && file.exists()) {
                            IconButton(onClick = {
                                DownloadLocations.openIntent(context, file, d.mime)?.let { intent ->
                                    runCatching { context.startActivity(intent) }
                                }
                            }) {
                                Icon(ShiinaIcons.Link, contentDescription = "Open download", tint = colors.accent)
                            }
                            IconButton(onClick = {
                                DownloadLocations.shareIntent(context, file, d.mime)?.let { intent ->
                                    context.startActivity(Intent.createChooser(intent, "Share download"))
                                }
                            }) {
                                Icon(ShiinaIcons.Share, contentDescription = "Share download", tint = colors.ink2)
                            }
                            IconButton(onClick = {
                                // IMP-118: delegate to the MediaStore exporter
                                // (ShareFileExporter.exportToDownloads) instead
                                // of the silent raw-file copy, and tell the user
                                // where the file landed instead of failing quietly.
                                CoroutineScope(Dispatchers.IO).launch {
                                    val msg = runCatching {
                                        val export = ShareFileExporter.exportToDownloads(
                                            context.applicationContext, file, file.name,
                                        )
                                        "Saved to ${export.savedAs}"
                                    }.getOrElse { e ->
                                        "Could not save ${file.name} to Downloads: ${e.message ?: "export failed"}"
                                    }
                                    withContext(Dispatchers.Main) {
                                        android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show()
                                    }
                                }
                            }) {
                                Icon(ShiinaIcons.Download, contentDescription = "Export to downloads", tint = colors.ink3)
                            }
                        }
                    }
                    // IMP-171 progress bar: determinate when the server
                    // gave a total, indeterminate while unknown. Cancel/
                    // Resume/Retry icons above stay the controls.
                    if (d.status == "running" || d.status == "cancelled" || d.status == "failed") {
                        Spacer(Modifier.height(6.dp))
                        val fraction = d.progressFraction()
                        if (fraction != null) {
                            androidx.compose.material3.LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = colors.accent,
                                trackColor = colors.fill,
                            )
                        } else {
                            androidx.compose.material3.LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().height(4.dp),
                                color = colors.accent,
                                trackColor = colors.fill,
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            DownloadLocations.downloadDirLabel(context),
            style = ShiinaType.Caption, color = colors.ink3,
        )
        Text(
            DownloadLocations.publicDownloadDirLabel(context),
            style = ShiinaType.Caption, color = colors.ink3,
        )
    }
}

/**
 * Per-site settings (P132/P134): persistent logins, this site's pace and
 * desktop/mobile mode. Writes go through [BrowserSitePrefs]; the mode
 * switch also reloads the current tab so the new UA takes effect now.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SiteSettingsSheet(store: BrowserStore, onDismiss: () -> Unit) {
    val colors = LocalShiinaColors.current
    val context = LocalContext.current
    val tab = store.currentTab
    val url = tab?.url?.collectAsState()?.value.orEmpty()
    val host = BrowserSitePrefs.hostOf(url)
    var persistent by remember { mutableStateOf(store.persistentSession()) }
    var pace by remember(url) { mutableStateOf(host?.let { BrowserSitePrefs.paceFor(context, it) } ?: "Standard") }
    var desktop by remember(url) { mutableStateOf(host?.let { BrowserSitePrefs.isDesktop(context, it) } ?: true) }
    // IMP-171 per-site blocker toggle (default on; off = this site's
    // ad/tracker subresources pass through untouched).
    var blockAds by remember(url) {
        mutableStateOf(host?.let { BrowserSitePrefs.isAdBlockingEnabled(context, it) } ?: true)
    }
    val blockedCount by store.blockedCount.collectAsState()
    val sheetState = rememberModalBottomSheetState()

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState, containerColor = colors.surface) {
        Column(modifier = Modifier.fillMaxWidth().heightIn(max = 640.dp)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Site settings", style = ShiinaType.Title, color = colors.ink)
            if (host != null) {
                Text(host, style = ShiinaType.Caption, color = colors.ink3)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Keep me signed in", style = ShiinaType.Body, color = colors.ink)
                    Text(
                        "Logins are shared between your browsing and Shiina's. Turning this off clears cookies and site data.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                }
                androidx.compose.material3.Switch(
                    checked = persistent,
                    onCheckedChange = { persistent = it; store.setPersistentSession(it) },
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Block ads & trackers", style = ShiinaType.Body, color = colors.ink)
                    Text(
                        // IMP-171: when the toggle is off the session count
                        // is stale — show the off wording instead of the
                        // blocked total (blockedSummary is covered by
                        // BrowserBlockerTest).
                        BrowserBlocker.blockedSummary(blockAds, blockedCount),
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                }
                androidx.compose.material3.Switch(
                    checked = blockAds,
                    onCheckedChange = { value ->
                        blockAds = value
                        if (host != null) BrowserSitePrefs.setBlockAds(context, host, value)
                    },
                )
            }
            Spacer(Modifier.height(10.dp))
            Text("Pacing for this site", style = ShiinaType.BodyStrong, color = colors.ink)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BrowserSitePrefs.PACE_LABELS.forEach { label ->
                    TextButton(onClick = {
                        pace = label
                        if (host != null) BrowserSitePrefs.setPace(context, host, label)
                    }) {
                        Text(if (pace == label) "$label ✓" else label, color = colors.accent)
                    }
                }
            }
            if (host != null) {
                TextButton(onClick = {
                    BrowserSitePrefs.setPace(context, host, null)
                    pace = BrowserSitePrefs.getGlobalPace(context)
                }) { Text("Follow global pacing", color = colors.ink2) }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Desktop mode", style = ShiinaType.Body, color = colors.ink)
                    Text(
                        "Desktop by default. Switching reloads this tab with the other user agent.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                }
                androidx.compose.material3.Switch(
                    checked = desktop,
                    onCheckedChange = { value ->
                        desktop = value
                        if (host != null) BrowserSitePrefs.setDesktopMode(context, host, value)
                        // Live UA on the open WebView (IMP-117): set before
                        // reload so the new agent string takes effect now.
                        tab?.webView?.let { wv ->
                            wv.settings.userAgentString =
                                if (value) WebPortImpl.DESKTOP_UA else WebPortImpl.MOBILE_UA
                        }
                        tab?.webView?.reload()
                    },
                )
            }
            Spacer(Modifier.height(10.dp))
            // IMP-052: per-site page-darkening override. "Follow theme"
            // (default) is null: the sheet's initial state mirrors the
            // current app theme so the switch reads correctly; touching it
            // pins an explicit choice for this host.
            val themeDark = colors.darkEffective
            var darken by remember(host, themeDark) {
                mutableStateOf(
                    host?.let { BrowserSitePrefs.isPageDarkeningAllowed(context, it, themeDark) } ?: themeDark,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Darken pages", style = ShiinaType.Body, color = colors.ink)
                    Text(
                        "Darken this site's pages to match Shiina's Dark theme; sites that already ship a dark theme keep theirs. Switching reloads this tab.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                }
                androidx.compose.material3.Switch(
                    checked = darken,
                    onCheckedChange = { value ->
                        darken = value
                        if (host != null) {
                            BrowserSitePrefs.setDarkenPages(context, host, value, tab?.webView, themeDark)
                        }
                        tab?.webView?.reload()
                    },
                )
            }
            if (host != null) {
                TextButton(onClick = {
                    BrowserSitePrefs.setDarkenPages(context, host, null, tab?.webView, themeDark)
                    darken = themeDark
                    tab?.webView?.reload()
                }) { Text("Follow Shiina theme", color = colors.ink2) }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Global pacing: ${BrowserSitePrefs.getGlobalPace(context)}. Sites that slow Shiina down (bots checks, rate limits) hand the page back to you instead of retrying blindly.",
                style = ShiinaType.Caption, color = colors.ink3,
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

/**
 * IMP-170: themed distraction-free article view for the current tab.
 *
 * Extraction reuses the existing page-read path (WebPortImpl.readPage,
 * whose DIGEST_JS collects the page structure and core PageDigest folds
 * nav/link lists): no new JS, no new dependency, and the live page is
 * never reloaded or mutated. The tab color token and ShiinaType styles
 * come from LocalShiinaColors, so light and dark themes both apply.
 * Serif and font-size steps persist per device via the callbacks the
 * host owns (BrowserSurface), keyed shiina_reader_prefs.
 *
 * Exit is the host's job: this view only reports onExit. BrowserSurface
 * clears its readerActive flag, which re-mounts the SAME WebView (it was
 * parked, never destroyed, while the reader showed), so page, scroll
 * position and history survive. System Back exits here too (the host's
 * BackHandler), and the chrome book toggle flips it as well.
 *
 * Pages with no extractable article never enter body rendering: the
 * inline states below show loading, a read error (with retry), or the
 * graceful no-article message with an exit action.
 */
@Composable
fun ReaderView(
    store: BrowserStore,
    tab: BrowserTab,
    fontStep: Int,
    serif: Boolean,
    onFontStepChange: (Int) -> Unit,
    onSerifChange: (Boolean) -> Unit,
    onExit: () -> Unit,
) {
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    // IMP-170: resource strings captured here — stringResource is illegal
    // inside LaunchedEffect/scope.launch/semantics lambdas below.
    val openPageFirstText = stringResource(R.string.reader_open_page_first)
    val readErrorText = stringResource(R.string.reader_read_error)
    val loadMoreErrorText = stringResource(R.string.reader_load_more_error)
    val smallerDesc = stringResource(R.string.reader_smaller)
    val largerDesc = stringResource(R.string.reader_larger)
    val url by tab.url.collectAsState()
    val title by tab.title.collectAsState()
    var loading by remember(tab.id, url) { mutableStateOf(true) }
    var error by remember(tab.id, url) { mutableStateOf<String?>(null) }
    var body by remember(tab.id, url) { mutableStateOf("") }
    var blocks by remember(tab.id, url) {
        mutableStateOf<List<com.example.shiina.core.cap.web.ReaderBlock>>(emptyList())
    }
    var truncated by remember(tab.id, url) { mutableStateOf(false) }
    var nextOffset by remember(tab.id, url) { mutableStateOf<Int?>(null) }
    // IMP-170: blocks chain by their own block-aligned offset (see
    // PageText.blockNextOffset); the text offset can land mid-block.
    var blockNextOffset by remember(tab.id, url) { mutableStateOf<Int?>(null) }
    var loadingMore by remember(tab.id, url) { mutableStateOf(false) }
    var reloadTick by remember(tab.id, url) { mutableStateOf(0) }
    val bodySp = listOf(15.sp, 17.sp, 20.sp)[fontStep.coerceIn(0, 2)]
    val bodyStyle = ShiinaType.Body.copy(
        fontSize = bodySp,
        lineHeight = (bodySp.value * 1.5f).sp,
        fontFamily = if (serif) FontFamily.Serif else FontFamily.SansSerif,
    )
    val headingStyle = bodyStyle.copy(
        fontSize = (bodySp.value * 1.25f).sp,
        fontWeight = FontWeight.SemiBold,
    )

    LaunchedEffect(tab.id, url, reloadTick) {
        if (url.isBlank()) {
            loading = false
            error = openPageFirstText
            return@LaunchedEffect
        }
        loading = true
        error = null
        body = ""
        blocks = emptyList()
        truncated = false
        nextOffset = null
        blockNextOffset = null
        runCatching {
            val page = store.webPort.readPage(READER_PAGE_CHARS, 0, scrollLazy = true)
            body = page.text
            blocks = page.blocks
            truncated = page.truncated
            nextOffset = page.nextOffset
            blockNextOffset = page.blockNextOffset
            if (page.netError != null) error = page.netError
        }.onFailure { throwable ->
            error = throwable.message ?: readErrorText
        }
        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.surface)
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onExit, modifier = Modifier.size(36.dp)) {
                Icon(
                    ShiinaIcons.ChevronLeft, contentDescription = stringResource(R.string.reader_exit_description),
                    tint = colors.ink, modifier = Modifier.size(21.dp),
                )
            }
            Spacer(Modifier.width(4.dp))
            Text(stringResource(R.string.reader_view_title), style = ShiinaType.BodyStrong, color = colors.ink2)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            title.ifBlank { stringResource(R.string.reader_title_fallback) },
            style = ShiinaType.Title,
            color = colors.ink,
            maxLines = 2,
        )
        if (url.isNotBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(url, style = ShiinaType.Caption, color = colors.ink3, maxLines = 1)
        }
            // IMP-170 font controls: smaller / larger steps + serif toggle.
            // The host persists these (shiina_reader_prefs) on every change;
            // the active font is the tinted one, the other stays muted.
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    enabled = fontStep > 0,
                    onClick = { onFontStepChange(fontStep - 1) },
                ) {
                    Text(
                        "A\u2212",
                        color = if (fontStep > 0) colors.accent else colors.ink3,
                        style = ShiinaType.BodyStrong,
                        modifier = Modifier.semantics { contentDescription = smallerDesc },
                    )
                }
                TextButton(
                    enabled = fontStep < 2,
                    onClick = { onFontStepChange(fontStep + 1) },
                ) {
                    Text(
                        "A+",
                        color = if (fontStep < 2) colors.accent else colors.ink3,
                        style = ShiinaType.BodyStrong,
                        modifier = Modifier.semantics { contentDescription = largerDesc },
                    )
                }
                TextButton(onClick = { onSerifChange(true) }) {
                    Text(
                        stringResource(R.string.reader_serif),
                        color = if (serif) colors.accent else colors.ink3,
                        style = if (serif) ShiinaType.BodyStrong else ShiinaType.Body,
                    )
                }
                TextButton(onClick = { onSerifChange(false) }) {
                    Text(
                        stringResource(R.string.reader_sans),
                        color = if (!serif) colors.accent else colors.ink3,
                        style = if (!serif) ShiinaType.BodyStrong else ShiinaType.Body,
                    )
                }
            }
        Spacer(Modifier.height(4.dp))
        when {
            loading -> {
                Text(stringResource(R.string.reader_reading), style = ShiinaType.Body, color = colors.ink2)
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onExit) { Text(stringResource(R.string.reader_exit), color = colors.accent) }
            }
            error != null && body.isBlank() -> {
                Text(error!!, style = ShiinaType.Body, color = colors.bad)
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { reloadTick++ }) {
                        Text(stringResource(R.string.reader_try_again), color = colors.accent)
                    }
                    TextButton(onClick = onExit) { Text(stringResource(R.string.reader_exit), color = colors.ink2) }
                }
            }
            body.isBlank() -> {
                Text(
                    stringResource(R.string.reader_no_article),
                    style = ShiinaType.Body,
                    color = colors.ink2,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.reader_no_article_hint),
                    style = ShiinaType.Caption,
                    color = colors.ink3,
                )
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = onExit) { Text(stringResource(R.string.reader_exit), color = colors.accent) }
            }
            else -> {
                Column(modifier = Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    val visibleBlocks = blocks.filter { !it.folded }
                    if (visibleBlocks.isNotEmpty()) {
                        // IMP-170: PageDigest blocks - headings styled,
                        // each block's lines joined as one paragraph.
                        visibleBlocks.forEach { block ->
                            Text(
                                block.lines.joinToString("\n").trim(),
                                style = if (block.heading) headingStyle else bodyStyle,
                                color = colors.ink,
                            )
                            Spacer(Modifier.height(12.dp))
                        }
                    } else {
                        Text(body, style = bodyStyle, color = colors.ink)
                    }
                    // IMP-170 verify: Continue gates on the block chain,
                    // not the text chain. A deferred straddling block can
                    // leave blockNextOffset set after the text window has
                    // ended (truncated == false); gating on truncated hid
                    // that tail block. The text-fallback path (no visible
                    // blocks yet) still continues on the text offset.
                    if (blockNextOffset != null || (visibleBlocks.isEmpty() && nextOffset != null)) {
                        Spacer(Modifier.height(16.dp))
                        TextButton(
                            enabled = !loadingMore,
                            onClick = {
                                val bOffset = blockNextOffset ?: nextOffset ?: return@TextButton
                                val offset = nextOffset ?: bOffset
                                loadingMore = true
                                scope.launch {
                                    runCatching {
                                        val page = store.webPort.readPage(
                                            READER_PAGE_CHARS,
                                            offset,
                                            bOffset,
                                            scrollLazy = true,
                                        )
                                        withContext(Dispatchers.Main) {
                                            body += "\n\n" + page.text
                                            if (page.blocks.isNotEmpty()) {
                                                blocks = blocks.filter { !it.folded } + page.blocks.filter { !it.folded }
                                            }
                                            truncated = page.truncated
                                            nextOffset = page.nextOffset
                                            blockNextOffset = page.blockNextOffset
                                            loadingMore = false
                                        }
                                    }.onFailure {
                                        withContext(Dispatchers.Main) {
                                            error = it.message ?: loadMoreErrorText
                                            loadingMore = false
                                        }
                                    }
                                }
                            },
                        ) {
                            Text(if (loadingMore) stringResource(R.string.reader_loading_more) else stringResource(R.string.reader_continue), color = colors.accent)
                        }
                    }
                    if (error != null) {
                        Spacer(Modifier.height(12.dp))
                        Text(error!!, style = ShiinaType.Caption, color = colors.bad)
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

private const val READER_PAGE_CHARS = 12_000
