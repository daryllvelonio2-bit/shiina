package com.example.shiina.settings2

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.files.SandboxPortImpl
import com.example.shiina.settings.AppFacts
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.settingsFocus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P227 Sandbox destination — settings2 root. Mounted by `ShiinaApp` as
 * `Route.Sandbox`; the legacy `Feature.RUNTIME` ->
 * `RuntimePage` in `settings/FeaturePages.kt` stays as the alias door.
 *
 * The sandbox-port presence check below names the real app port class,
 * `com.example.shiina.files.SandboxPortImpl` (`files/SandboxPortImpl.kt`),
 * which `ShiinaApp` constructs and passes to chat — NOT the stale
 * `com.example.shiina.sandbox.AndroidSandboxPort` name the Runtime page's
 * reflection check still probes (host-owned `FeaturePages.kt`, reported,
 * not edited here). What this page shows truthfully is the real workspace
 * area — `filesDir/workspaces` and `filesDir/workspace` — listed from disk
 * with real sizes via the public [AppFacts.dirSize] / [AppFacts.formatBytes].
 * Off the main thread: a recursive walk is not free.
 */
@Composable
fun SandboxRoot(onBack: () -> Unit, focusKey: String? = null) {
    val context = LocalContext.current
    var workspaces by remember(context) { mutableStateOf<List<File>?>(null) }
    var workspaceBytes by remember(context) { mutableStateOf<Long?>(null) }
    // Real presence probe for the app port ShiinaApp actually constructs.
    val sandboxPortPresent = remember {
        runCatching { Class.forName("com.example.shiina.files.SandboxPortImpl") }.isSuccess
    }
    // The networking switch writes the same persisted sandbox-settings.json
    // value every run re-reads (SandboxPortImpl.setNetworkAllowed).
    val sandboxPort = remember(context) { SandboxPortImpl(context.applicationContext) }
    var networkOn by remember(context) { mutableStateOf(sandboxPort.networkAllowed()) }
    val scope = rememberCoroutineScope()
    // Polish (P225 in-page focus): deep-link focus scrolls to the networking row.
    var focusY by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(context) {
        withContext(Dispatchers.IO) {
            val root = File(context.filesDir, "workspaces")
            val entries = root.listFiles()?.sortedBy { it.name }.orEmpty()
            workspaces = entries
            workspaceBytes = AppFacts.dirSize(File(context.filesDir, "workspace"))
        }
    }

    val sandboxFocusRequester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    PlainPage(title = "Sandbox", onBack = onBack, focusKey = focusKey, focusTargetY = focusY, focusRequester = sandboxFocusRequester) {
        GroupLabel("Runtime")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.SANDBOX_NETWORK, focusKey, { focusY = it }, sandboxFocusRequester),
        ) {
            ListRow(
                "Sandbox runtime",
                subtitle = if (sandboxPortPresent) {
                    "App sandbox port present (files/SandboxPortImpl, constructed by ShiinaApp for chat)."
                } else {
                    "Not included in this build: com.example.shiina.files.SandboxPortImpl is absent, so scripts do not run yet."
                },
                value = if (sandboxPortPresent) "Present" else "Not included",
                first = true, chevron = false,
            )
            ListRow(
                "Workspace (filesDir/workspace)",
                value = workspaceBytes?.let { AppFacts.formatBytes(it) } ?: "Reading…",
                chevron = false,
            )
            ListRow(
                title = "Allow sandbox networking",
                subtitle = "Commands in the Linux sandbox can reach the internet (DNS, downloads, APIs).",
                chevron = false,
                trailing = {
                    ShiinaSwitch(
                        checked = networkOn,
                        onCheckedChange = { on ->
                            networkOn = on
                            scope.launch(Dispatchers.IO) { sandboxPort.setNetworkAllowed(on) }
                        },
                    )
                },
            )
        }
        GroupLabel("Workspaces (filesDir/workspaces)")
        GroupCard(
            modifier = Modifier.settingsFocus(SettingsFocusKey.SANDBOX_USAGE, focusKey, { focusY = it }, sandboxFocusRequester),
        ) {
            val entries = workspaces
            when {
                entries == null -> ListRow("Reading…", first = true, chevron = false)
                entries.isEmpty() -> ListRow(
                    "No workspaces yet",
                    subtitle = "Nothing has created a workspace folder on this phone.",
                    first = true, chevron = false,
                )
                else -> entries.forEachIndexed { idx, entry ->
                    ListRow(
                        title = entry.name,
                        value = AppFacts.formatBytes(if (entry.isDirectory) AppFacts.dirSize(entry) else entry.length()),
                        first = idx == 0, chevron = false,
                    )
                }
            }
        }
        FooterNote("Sizes are read from this phone's filesDir. Port presence is probed live (files/SandboxPortImpl); this root is the Sandbox destination (Route.Sandbox). The Runtime page (Feature.RUNTIME) remains reachable for sandbox/workspace facts.")
    }
}
