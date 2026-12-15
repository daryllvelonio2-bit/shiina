package com.example.shiina.settings2

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.example.shiina.settings.AppFacts
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * P227 Sandbox destination — NEW settings2 root.
 *
 * No app sandbox port is wired in this build (the existing Runtime page says
 * the same from its own reflection check, `settings/FeaturePages.kt:331-333`:
 * `SandboxPort` exists in `:core` but `com.example.shiina.sandbox.AndroidSandboxPort`
 * does not), so this page does not claim a runtime. What it can show truthfully
 * is the real workspace area this build actually uses — `filesDir/workspaces`
 * (and `filesDir/workspace`, the singular folder the Runtime page already
 * reports, `FeaturePages.kt:346`) — listed from disk with real sizes via the
 * public [AppFacts.dirSize] / [AppFacts.formatBytes]. Off the main thread:
 * a recursive walk is not free.
 */
@Composable
fun SandboxRoot(onBack: () -> Unit) {
    val context = LocalContext.current
    var workspaces by remember(context) { mutableStateOf<List<File>?>(null) }
    var workspaceBytes by remember(context) { mutableStateOf<Long?>(null) }

    LaunchedEffect(context) {
        withContext(Dispatchers.IO) {
            val root = File(context.filesDir, "workspaces")
            val entries = root.listFiles()?.sortedBy { it.name }.orEmpty()
            workspaces = entries
            workspaceBytes = AppFacts.dirSize(File(context.filesDir, "workspace"))
        }
    }

    PlainPage(title = "Sandbox", onBack = onBack) {
        GroupLabel("Runtime")
        GroupCard {
            ListRow(
                "Sandbox runtime",
                subtitle = "Not included in this build: no app sandbox port is wired, so scripts do not run yet.",
                value = "Not included",
                first = true, chevron = false,
            )
            ListRow(
                "Workspace (filesDir/workspace)",
                value = workspaceBytes?.let { AppFacts.formatBytes(it) } ?: "Reading…",
                chevron = false,
            )
        }
        GroupLabel("Workspaces (filesDir/workspaces)")
        GroupCard {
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
        FooterNote("Sizes are read from this phone's filesDir. The sandbox runtime itself is not wired in this build.")
    }
}
