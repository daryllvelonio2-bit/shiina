package com.example.shiina.settings2

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.BuildConfig
import com.example.shiina.settings.SettingsLinks
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.RadioRow
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType

/**
 * P229 — About parity (Shiina `AboutScreen` + Update/Changelog/Feedback/Group
 * sheets). Links are the real `settings/SettingsLinks.kt` constants (upstream
 * Shiina repo/releases/readme + feedback mailto) — used as-is, never forked.
 * Update check: `update/Updater.kt` now exists (`UpdateRootSection`); this
 * root stays callback-only so the host decides where the check lives, and a
 * null callback shows the honest Releases row instead of a fake check.
 * Feedback/Group/Diagnostics entry points are sheets; diagnostics content
 * itself lives in `diagnostics/DiagnosticsSheetRoot`.
 */
object ShiinaLinks {
    const val UPSTREAM_REPO: String = SettingsLinks.SOURCE_URL
    const val UPSTREAM_RELEASES: String = SettingsLinks.RELEASES_URL
    const val UPSTREAM_ISSUES: String = "https://github.com/daryllvelonio2-bit/shiina/issues/new"
    const val UPSTREAM_README: String = SettingsLinks.GUIDE_URL
    const val LICENSE_URL: String = SettingsLinks.LICENSE_URL

    fun isHttpUrl(url: String): Boolean = SettingsLinks.isHttpUrl(url)
}

@Composable
fun AboutRoot(
    onBack: () -> Unit,
    onCheckUpdates: (() -> Unit)? = null,
    onOpenLicenses: (() -> Unit)? = null,
    onOpenDiagnostics: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var showUpdate by remember { mutableStateOf(false) }
    var showChangelog by remember { mutableStateOf(false) }
    var showFeedback by remember { mutableStateOf(false) }
    var showGroup by remember { mutableStateOf(false) }

    PlainPage(title = "About Shiina", onBack = onBack) {
        GroupCard {
            ListRow(
                title = "Shiina ${BuildConfig.VERSION_NAME}",
                subtitle = "Version ${BuildConfig.VERSION_NAME} · code ${BuildConfig.VERSION_CODE} · build ${BuildConfig.BUILD_TYPE}",
                first = true, chevron = false,
            )
            if (onCheckUpdates != null) {
                ListRow("Check for updates", subtitle = "Tap to check", chevron = true) {
                    onCheckUpdates()
                }
            } else {
                ListRow(
                    "Check for updates",
                    subtitle = "Not wired — check from the Releases page instead.",
                    chevron = true,
                ) { showUpdate = true }
            }
            ListRow("What's new", subtitle = "Changes in this build", chevron = true) {
                showChangelog = true
            }
            ListRow("Groups", subtitle = "Release channels", chevron = true) { showGroup = true }
        }
        GroupCard {
            ListRow("Source code (upstream Shiina)", subtitle = ShiinaLinks.UPSTREAM_REPO, chevron = true) {
                openUrl(context, ShiinaLinks.UPSTREAM_REPO)
            }
            ListRow("Release notes (upstream)", subtitle = ShiinaLinks.UPSTREAM_RELEASES, chevron = true) {
                openUrl(context, ShiinaLinks.UPSTREAM_RELEASES)
            }
            ListRow("Guide (upstream README)", subtitle = ShiinaLinks.UPSTREAM_README, chevron = true) {
                openUrl(context, ShiinaLinks.UPSTREAM_README)
            }
            ListRow("Send feedback", subtitle = "Upstream project issues", chevron = true) {
                showFeedback = true
            }
            if (onOpenDiagnostics != null) {
                ListRow("Diagnostics", subtitle = "Copyable device + log facts", chevron = true) {
                    onOpenDiagnostics()
                }
            }
        }
        GroupCard {
            ListRow(
                "Licenses", subtitle = "Apache-2.0 and library licenses",
                first = true, chevron = onOpenLicenses != null,
            ) { onOpenLicenses?.invoke() }
        }
        FooterNote("Shiina has no servers of its own; what you send goes only to the model provider you set up.")
    }

    if (showUpdate) {
        UpdateSheet(
            onDismiss = { showUpdate = false },
            onOpenReleases = { openUrl(context, ShiinaLinks.UPSTREAM_RELEASES) },
        )
    }
    if (showChangelog) {
        ChangelogSheet(
            onDismiss = { showChangelog = false },
            versionLabel = BuildConfig.VERSION_NAME,
        )
    }
    if (showFeedback) {
        FeedbackSheet(
            onDismiss = { showFeedback = false },
            onOpenIssues = { openUrl(context, ShiinaLinks.UPSTREAM_ISSUES) },
            onOpenDiagnostics = onOpenDiagnostics?.let { cb ->
                { cb(); showFeedback = false }
            },
        )
    }
    if (showGroup) {
        GroupSheet(onDismiss = { showGroup = false })
    }
}

private fun openUrl(context: android.content.Context, url: String) {
    if (!ShiinaLinks.isHttpUrl(url)) return
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/** P229 update sheet: points at the real Updater section + Releases page. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpdateSheet(onDismiss: () -> Unit, onOpenReleases: (() -> Unit)? = null) {
    val c = LocalShiinaColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(),
        containerColor = c.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Updates", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(12.dp))
            Text(
                "Checks run through the updater mirrors in order. Use “Check for updates” " +
                    "on the About page to check, download and verify an APK; the Releases " +
                    "page below is the same upstream source list.",
                style = ShiinaType.Body, color = c.ink2,
            )
            Spacer(Modifier.height(16.dp))
            ShiinaButton(
                "Open Releases page",
                onClick = { onOpenReleases?.invoke(); onDismiss() },
                enabled = onOpenReleases != null,
                large = false,
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** P229 changelog sheet: no entries bundled -> honest empty state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangelogSheet(
    onDismiss: () -> Unit,
    versionLabel: String,
    entries: List<String> = emptyList(),
) {
    val c = LocalShiinaColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(),
        containerColor = c.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("What's new", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(8.dp))
            Text(versionLabel, style = ShiinaType.Caption, color = c.ink3)
            Spacer(Modifier.height(12.dp))
            if (entries.isEmpty()) {
                Text(
                    "No changelog entries are bundled with this build.",
                    style = ShiinaType.Body, color = c.ink2,
                )
            } else {
                entries.forEach { entry ->
                    Text(
                        "• $entry", style = ShiinaType.Body, color = c.ink2,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** P229 feedback sheet: GitHub-issues option (Shiina parity) + optional diagnostics. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackSheet(
    onDismiss: () -> Unit,
    onSubmitFeedback: ((String) -> Unit)? = null,
    onOpenIssues: (() -> Unit)? = null,
    onOpenDiagnostics: (() -> Unit)? = null,
) {
    val c = LocalShiinaColors.current
    var text by remember { mutableStateOf("") }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(),
        containerColor = c.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Send feedback", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(12.dp))
            BasicTextField(
                value = text, onValueChange = { text = it }, singleLine = false,
                textStyle = ShiinaType.Body.copy(color = c.ink),
                modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                decorationBox = { inner ->
                    androidx.compose.foundation.layout.Box {
                        if (text.isEmpty()) {
                            Text("What's on your mind?", style = ShiinaType.Body, color = c.ink3)
                        }
                        inner()
                    }
                },
            )
            Spacer(Modifier.height(12.dp))
            ShiinaButton(
                if (onSubmitFeedback == null) "Send (not wired)" else "Send feedback",
                onClick = {
                    if (onSubmitFeedback != null && text.isNotBlank()) {
                        onSubmitFeedback(text.trim())
                        onDismiss()
                    }
                },
                enabled = onSubmitFeedback != null && text.isNotBlank(),
                large = false,
            )
            if (onOpenIssues != null) {
                Spacer(Modifier.height(8.dp))
                ShiinaButton(
                    "Report on GitHub (upstream)",
                    onClick = { onOpenIssues(); onDismiss() },
                    large = false,
                )
            }
            if (onOpenDiagnostics != null) {
                Spacer(Modifier.height(8.dp))
                ShiinaButton(
                    "Copy diagnostics first",
                    onClick = { onOpenDiagnostics() },
                    large = false,
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** P229 group sheet: one channel exists; no group choice is persisted today. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GroupSheet(onDismiss: () -> Unit, onPickGroup: ((String) -> Unit)? = null) {
    val c = LocalShiinaColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = androidx.compose.material3.rememberModalBottomSheetState(),
        containerColor = c.surface,
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
            Text("Release group", style = ShiinaType.Title, color = c.ink)
            Spacer(Modifier.height(12.dp))
            Text(
                "Shiina ships one build channel today; there is no group choice to make.",
                style = ShiinaType.Body, color = c.ink2,
            )
            Spacer(Modifier.height(8.dp))
            RadioRow(
                title = "Stable (this build)",
                subtitle = "The only channel this build ships",
                selected = true,
                enabled = onPickGroup != null,
            ) { onPickGroup?.invoke("stable") }
            Spacer(Modifier.height(24.dp))
        }
    }
}
