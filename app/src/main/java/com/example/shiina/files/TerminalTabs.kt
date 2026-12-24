package com.example.shiina.files

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.files.sandbox.SandboxDirs
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** One terminal tab: its own PTY session bound to [workspace]. */
data class TerminalTab(val id: Int, val workspace: String)

/** Saveable form of the open tabs: restores the tab list (not the live PTYs) after process death. */
val TerminalTabListSaver = listSaver<List<TerminalTab>, String>(
    save = { tabs -> tabs.map { TerminalTabs.encodeTabSpec(it) } },
    restore = { specs -> specs.mapNotNull { TerminalTabs.decodeTabSpec(it) } },
)

/**
 * IMP-173 pure model for multi-tab terminal sessions and the Alpine package
 * sheet: tab cap, world-file and apk-info parsing, safe package names, and
 * the argv the sheet runs through the sandbox port. Host reads (known
 * workspaces, the rootfs world file) go through the existing sandbox gate
 * and workspace-dir mapping, never a raw path walk of reachable trees.
 */
object TerminalTabs {

    /** Concurrent PTY tabs the terminal screen keeps alive at once. */
    const val MAX_TABS = 3

    /** A package name the sheet may hand to apk: no shell or argv tricks. */
    private val SAFE_PACKAGE = Regex("^[A-Za-z0-9][A-Za-z0-9._+\\-]*$")

    fun canAdd(tabCount: Int): Boolean = tabCount < MAX_TABS

    /** Entries of a world file: whitespace-separated, version constraints kept verbatim. */
    fun parseWorld(text: String): List<String> =
        text.split(Regex("\\s+")).filter { it.isNotEmpty() }

    /**
     * Package names from apk info output: first token of each non-blank line
     * (info prints one name or name-version per line), de-duplicated in order.
     */
    fun parseInstalled(output: String): List<String> {
        val seen = linkedSetOf<String>()
        output.lineSequence().forEach { line ->
            val first = line.trim().substringBefore(' ').trim()
            if (first.isNotEmpty()) seen += first
        }
        return seen.toList()
    }

    fun isSafePackageName(name: String): Boolean = SAFE_PACKAGE.matches(name.trim())

    fun apkArgsForInfo(): List<String> = listOf("info")

    fun apkArgsForAdd(pkg: String): List<String> = listOf("add", pkg.trim())

    fun apkArgsForDel(pkg: String): List<String> = listOf("del", pkg.trim())

    fun apkArgsForSearch(query: String): List<String> = listOf("search", query.trim())

    fun apkArgsForUpgrade(): List<String> = listOf("upgrade")

    /** A search query the sheet may hand to apk: name glob characters only, no shell tricks. */
    private val SAFE_SEARCH = Regex("^[A-Za-z0-9][A-Za-z0-9._+\\-*?]{0,63}$")

    fun isSafeSearchQuery(query: String): Boolean = SAFE_SEARCH.matches(query.trim())

    /**
     * Package names from apk search output: first token of each non-blank
     * line (search prints one name-version per line), de-duplicated in order.
     */
    fun parseSearchResults(output: String): List<String> = parseInstalled(output)

    /** One tab as a saveable spec ("id|workspace") so open tabs survive process death. */
    fun encodeTabSpec(tab: TerminalTab): String = "${tab.id}|${tab.workspace}"

    /** Inverse of [encodeTabSpec]; null for a malformed spec. */
    fun decodeTabSpec(spec: String): TerminalTab? {
        val id = spec.substringBefore('|').toIntOrNull() ?: return null
        val ws = spec.substringAfter('|', "")
        if (id <= 0 || ws.isBlank()) return null
        return TerminalTab(id, ws)
    }

    /**
     * Tabs after closing [tabId] from [tabs], plus the id that becomes
     * active: the tab that slid into the closed slot, else the previous
     * one, else (closing the last tab) null. Closing the only tab keeps
     * it open — [TerminalTab] restore always has at least one tab — so a
     * single-tab close returns the same list, which the caller treats as
     * "nothing to do". Pure, so the bar's close behaviour is testable
     * without Compose.
     */
    fun closeTab(tabs: List<TerminalTab>, tabId: Int, activeTabId: Int): Pair<List<TerminalTab>, Int?> {
        if (tabs.size <= 1) return tabs to activeTabId.takeIf { tabs.any { it.id == activeTabId } }
        val closingIndex = tabs.indexOfFirst { it.id == tabId }
        if (closingIndex < 0) return tabs to activeTabId
        val remaining = tabs.filterNot { it.id == tabId }
        val nextActive = if (activeTabId == tabId) {
            (remaining.getOrNull(closingIndex) ?: remaining.lastOrNull())?.id
        } else {
            activeTabId.takeIf { id -> remaining.any { it.id == id } }
                ?: remaining.firstOrNull()?.id
        }
        return remaining to nextActive
    }

    /**
     * Switcher seed for the entry [workspace]: [entryWorkspace] while its
     * tab is still open (or before any tab exists, e.g. a fresh screen),
     * null once every tab for [entryWorkspace] has been closed. A restored
     * tab list that never contained [entryWorkspace] also yields null —
     * the screen was resumed into other workspaces, so seeding the entry
     * back in would resurrect a workspace the user left.
     */
    fun finishWorkspaceTabs(entryWorkspace: String, tabs: List<TerminalTab>): String? =
        entryWorkspace.takeIf { ws -> tabs.any { it.workspace == ws } }

    /**
     * Tabs after opening [newWorkspace] (a switcher pick or New tab):
     * the existing tab for that workspace becomes active (never a second
     * copy), else a new tab is appended when under [MAX_TABS]. At the cap
     * the list is returned unchanged with the current active id, so the
     * caller can say so instead of silently doing nothing. [nextId] is
     * the id the new tab would take; it is ignored when no tab is added.
     */
    fun openTab(
        tabs: List<TerminalTab>,
        newWorkspace: String,
        nextId: Int,
        activeTabId: Int,
    ): Triple<List<TerminalTab>, Int, Boolean> {
        tabs.firstOrNull { it.workspace == newWorkspace }?.let { existing ->
            return Triple(tabs, existing.id, true)
        }
        if (!canAdd(tabs.size)) return Triple(tabs, activeTabId, false)
        val tab = TerminalTab(id = nextId, workspace = newWorkspace)
        return Triple(tabs + tab, tab.id, true)
    }

    /**
     * The argv the package sheet runs in the sandbox: the same direct-argv
     * form the rootfs installer uses for apk restores, so package names are
     * never spliced into a shell command string.
     */
    fun shellArgv(apkArgs: List<String>): List<String> =
        listOf("/bin/sh", "-c", "exec apk \"$@\"", "sh") + apkArgs

    private val CONVERSATION_ID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

    /** Short tab label for a workspace wire (conversation ids are long). */
    fun tabLabel(workspace: String): String = when {
        workspace.startsWith("p:") -> "Project ${workspace.removePrefix("p:").take(14)}"
        CONVERSATION_ID.matches(workspace) -> "Chat"
        workspace.length <= 18 -> workspace
        else -> "Chat"
    }

    /**
     * Workspaces that already exist on disk (conversation and project dirs),
     * via the shared dir-name mapping; hashed dirs have no reversible wire
     * and are skipped. The caller always adds the current workspace itself.
     */
    fun knownWorkspaces(context: Context): List<String> = runCatching {
        val root = SandboxWorkspaceDirs.workspacesRoot(context.applicationContext)
        val flat = root.listFiles().orEmpty()
            .filter { it.isDirectory && it.name != SandboxWorkspaceDirs.BRANCHES_DIR }
            .mapNotNull { SandboxWorkspaceDirs.workspaceForDirName(it.name) }
        // Branch copies live one level deeper (workspaces/.branches/<target>/
        // <visitorSlug>/); their visitor slug round-trips back to a br: wire
        // so a branch workspace can be opened as its own tab too. Halting at
        // hashed (h-) names mirrors the flat case: no reversible wire.
        val branches = File(root, SandboxWorkspaceDirs.BRANCHES_DIR).listFiles().orEmpty()
            .filter { it.isDirectory }
            .flatMap { target ->
                target.listFiles().orEmpty()
                    .filter { it.isDirectory }
                    .mapNotNull { visitor ->
                        val targetWire = SandboxWorkspaceDirs.workspaceForDirName(target.name)
                        targetWire?.let { "br:$it:${visitor.name}" }
                    }
            }
        flat + branches
    }.getOrDefault(emptyList())

    /**
     * Packages pinned in the rootfs world file, read through the sandbox
     * gate (the same read the installer makes); empty when unreadable.
     */
    fun worldPackages(context: Context): List<String> {
        val dirs = SandboxDirs(context.applicationContext)
        val text = runCatching {
            dirs.gate.openRead(dirs.rootfs, "etc/apk/world")
                .use { String(it.input().readBytes(), Charsets.UTF_8) }
        }.getOrNull() ?: return emptyList()
        return parseWorld(text)
    }
}

/**
 * IMP-173 Packages sheet: installed packages (world file union apk info),
 * one-tap add and upgrade, all through the sandbox port in the active
 * tab's workspace. Every action reports its real exit code and output;
 * nothing here claims success the sandbox did not return.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalPackagesSheet(
    port: SandboxPortImpl,
    workspace: String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val c = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var installed by remember(workspace) { mutableStateOf<List<String>?>(null) }
    var world by remember(workspace) { mutableStateOf<List<String>>(emptyList()) }
    var newPkg by remember(workspace) { mutableStateOf("") }
    var busyLabel by remember(workspace) { mutableStateOf<String?>(null) }
    var output by remember(workspace) { mutableStateOf<String?>(null) }
    var searchQuery by remember(workspace) { mutableStateOf("") }
    var searchResults by remember(workspace) { mutableStateOf<List<String>?>(null) }
    var pendingRemove by remember(workspace) { mutableStateOf<String?>(null) }
    // Actions only run against a Ready sandbox; the sheet explains the rest
    // instead of firing apk at a not-installed rootfs and blaming apk.
    val ready = port.status() is com.example.shiina.core.cap.sandbox.SandboxStatus.Ready

    fun refresh() {
        if (!ready) {
            installed = emptyList()
            world = TerminalTabs.worldPackages(context)
            return
        }
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val w = TerminalTabs.worldPackages(context)
                val info = runCatching {
                    port.run(
                        workspace,
                        TerminalTabs.shellArgv(TerminalTabs.apkArgsForInfo()),
                        null, 60_000L,
                    ) {}
                }.getOrNull()
                val names = (TerminalTabs.parseInstalled(info?.output.orEmpty()) + w).distinct()
                w to names
            }
            world = loaded.first
            installed = loaded.second
        }
    }

    LaunchedEffect(workspace) { refresh() }

    fun runApk(label: String, args: List<String>, timeoutMs: Long) {
        if (busyLabel != null) return
        if (!ready) {
            output = "The Linux environment is not ready yet, so $label cannot run."
            return
        }
        busyLabel = label
        output = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    port.run(workspace, TerminalTabs.shellArgv(args), null, timeoutMs) {}
                }
            }
            busyLabel = null
            output = result.fold(
                onSuccess = { r ->
                    buildString {
                        append("$label finished (exit ${r.exitCode}).")
                        val tail = r.output.trim().takeLast(1_500)
                        if (tail.isNotEmpty()) append("\n").append(tail)
                    }
                },
                onFailure = { "$label failed: ${it.message ?: it.javaClass.simpleName}" },
            )
            refresh()
        }
    }

    fun runSearch() {
        val query = searchQuery.trim()
        if (!TerminalTabs.isSafeSearchQuery(query)) {
            output = if (query.isEmpty()) "Enter a package name to search." else "Not a valid search: $query"
            return
        }
        if (busyLabel != null) return
        busyLabel = "apk search $query"
        output = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    port.run(workspace, TerminalTabs.shellArgv(TerminalTabs.apkArgsForSearch(query)), null, 120_000L) {}
                }
            }
            busyLabel = null
            result.fold(
                onSuccess = { r ->
                    searchResults = TerminalTabs.parseSearchResults(r.output)
                    output = if (r.exitCode == 0) {
                        "Search finished (exit 0): ${searchResults!!.size} result(s)."
                    } else {
                        "Search finished (exit ${r.exitCode}).\n" + r.output.trim().takeLast(1_500)
                    }
                },
                onFailure = { e ->
                    searchResults = null
                    output = "Search failed: ${e.message ?: e.javaClass.simpleName}"
                },
            )
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = c.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text("Packages", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(4.dp))
            Text(
                "Alpine packages in workspace ${TerminalTabs.tabLabel(workspace)}. " +
                    "Add, remove, search and upgrade run apk here; nothing is installed on the phone itself." +
                    if (ready) "" else " The Linux environment is not ready yet, so package actions are unavailable.",
                style = ShiinaType.Caption, color = c.ink3,
            )
            Spacer(Modifier.height(12.dp))
            GroupLabel("Installed")
            GroupCard {
                val list = installed
                when {
                    list == null -> ListRow("Loading…", chevron = false, first = true)
                    list.isEmpty() -> ListRow(
                        "No packages listed",
                        subtitle = "The sandbox may not be ready yet, or nothing is installed beyond the base system.",
                        chevron = false, first = true,
                    )
                    else -> list.take(60).forEachIndexed { i, name ->
                        if (pendingRemove == name) {
                            ListRow(
                                title = name,
                                subtitle = "Remove this package? Other packages may be removed too if they depend on it.",
                                chevron = false, first = i == 0,
                                trailing = {
                                    TextButton(
                                        onClick = {
                                            pendingRemove = null
                                            if (TerminalTabs.isSafePackageName(name)) {
                                                runApk("apk del $name", TerminalTabs.apkArgsForDel(name), 300_000L)
                                            } else {
                                                output = "Not a valid package name: $name"
                                            }
                                        },
                                        enabled = busyLabel == null && ready,
                                    ) { Text("Remove") }
                                    TextButton(
                                        onClick = { pendingRemove = null },
                                        enabled = busyLabel == null,
                                    ) { Text("Keep") }
                                },
                            )
                        } else {
                            ListRow(
                                title = name,
                                subtitle = if (name in world) "Pinned in world" else "Installed",
                                chevron = false, first = i == 0,
                                trailing = {
                                    TextButton(
                                        onClick = { pendingRemove = name },
                                        enabled = busyLabel == null && ready,
                                    ) { Text("Remove") }
                                },
                            )
                        }
                    }
                }
            }
            if (installed != null && installed!!.size > 60) {
                Text(
                    "Showing 60 of ${installed!!.size} packages.",
                    style = ShiinaType.Caption, color = c.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Package name", style = ShiinaType.Caption, color = c.ink3)
                    androidx.compose.foundation.text.BasicTextField(
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                        value = newPkg,
                        onValueChange = { newPkg = it },
                        singleLine = true,
                        textStyle = ShiinaType.Body.copy(color = c.ink),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                            .background(c.fill, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                    )
                }
                TextButton(
                    onClick = {
                        val pkg = newPkg.trim()
                        if (!TerminalTabs.isSafePackageName(pkg)) {
                            output = "Not a valid package name: $pkg"
                        } else {
                            runApk("apk add $pkg", TerminalTabs.apkArgsForAdd(pkg), 300_000L)
                        }
                    },
                    enabled = busyLabel == null && ready && newPkg.isNotBlank(),
                ) { Text(if (busyLabel == "apk add ${newPkg.trim()}") "Adding…" else "Add") }
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Search the Alpine repositories", style = ShiinaType.Caption, color = c.ink3)
                    androidx.compose.foundation.text.BasicTextField(
                        cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        singleLine = true,
                        textStyle = ShiinaType.Body.copy(color = c.ink),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                            .background(c.fill, androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                    )
                }
                TextButton(
                    onClick = { runSearch() },
                    enabled = busyLabel == null && ready && searchQuery.isNotBlank(),
                ) { Text(if (busyLabel == "apk search ${searchQuery.trim()}") "Searching…" else "Search") }
            }
            val results = searchResults
            if (results != null) {
                Spacer(Modifier.height(8.dp))
                GroupLabel("Search results")
                GroupCard {
                    if (results.isEmpty()) {
                        ListRow(
                            "No matches",
                            subtitle = "apk found nothing for \"${searchQuery.trim()}\".",
                            chevron = false, first = true,
                        )
                    } else {
                        results.take(60).forEachIndexed { i, name ->
                            ListRow(
                                title = name,
                                subtitle = "Available in the Alpine repositories",
                                chevron = false, first = i == 0,
                                trailing = {
                                    TextButton(
                                        onClick = {
                                            if (TerminalTabs.isSafePackageName(name)) {
                                                runApk("apk add $name", TerminalTabs.apkArgsForAdd(name), 300_000L)
                                            } else {
                                                output = "Not a valid package name: $name"
                                            }
                                        },
                                        enabled = busyLabel == null && ready,
                                    ) { Text("Add") }
                                },
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            ShiinaButton(
                text = if (busyLabel?.startsWith("Upgrade") == true) "Upgrading…" else "Upgrade all packages",
                onClick = { runApk("Upgrade", TerminalTabs.apkArgsForUpgrade(), 600_000L) },
                enabled = busyLabel == null && ready,
                large = false,
            )
            if (busyLabel != null) {
                Text(
                    "$busyLabel running…",
                    style = ShiinaType.Caption, color = c.ink2,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (output != null) {
                Text(
                    output!!, style = ShiinaType.Caption, color = c.ink2,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Spacer(Modifier.height(12.dp))
            TextButton(onClick = onDismiss) { Text("Close") }
            Spacer(Modifier.height(8.dp))
        }
    }
}
