package com.example.shiina.skills

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.shiina.R
import com.example.shiina.core.learn.skills.ImportCandidate
import com.example.shiina.core.learn.skills.ImportCandidateNotes
import com.example.shiina.core.learn.skills.SkillMeta
import com.example.shiina.core.learn.skills.SkillOrigin
import com.example.shiina.core.learn.skills.SkillTree
import com.example.shiina.files.TreeBrowser
import com.example.shiina.files.rememberOpenDocumentTreeLauncher
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** What is carried into the import page (P150): prefilled text for the input box, or a file shared from the system. */
data class SkillImportRequest(val text: String? = null, val fileName: String? = null, val bytes: ByteArray? = null)

/**
 * P147 import page over the real [SkillImportFlow]: file / folder / pasted
 * text / GitHub-or-repo link -> candidates ([SkillImportFlow.Loaded]) ->
 * per-candidate preview + reading view -> add on trial into the real
 * `AndroidPersonalSkills` store (same store the chat `skill_import` tool
 * writes). Blocked candidates are listed with their core reason and cannot
 * be added; nothing is downloaded except the one source the user names.
 *
 * Mount contract: `SkillImportRoot(onBack, onSaved)`; [onSaved] fires with
 * the stored names after a successful add so the host can refresh Skills.
 * P150: [request] carries a skill shared into the app (see [SkillImportRequest]):
 * its bytes are loaded straight into the preview below, its text prefills the
 * paste tab — mirroring Shiina's `SkillImportScreen(request=…)`.
 */
@Composable
fun SkillImportRoot(
    onBack: () -> Unit,
    onSaved: (List<String>) -> Unit = {},
    request: SkillImportRequest? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { personalSkillsStore(context) }
    // Built off the main thread: construction reads the bundled catalog index.
    val flow by produceState<SkillImportFlow?>(null, context) {
        value = withContext(Dispatchers.IO) { runCatching { skillImportFlow(context, store) }.getOrNull() }
    }
    var tab by remember { mutableStateOf(0) } // 0 file, 1 paste, 2 github
    var loaded by remember { mutableStateOf<SkillImportFlow.Loaded?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf(request?.text.orEmpty()) }
    var githubUrl by remember { mutableStateOf("") }
    var savedNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var picks by remember { mutableStateOf<Set<String>>(emptySet()) }
    var expanded by remember { mutableStateOf<String?>(null) }
    var showDetails by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    fun fail(msg: String) {
        busy = false
        error = msg
        loaded = null
    }

    fun runLoad(block: () -> SkillImportFlow.Loaded) {
        val f = flow ?: run {
            error = "The skill catalog is still loading; try again in a moment."
            return
        }
        busy = true; error = null; savedNames = emptyList(); picks = emptySet(); expanded = null; showDetails = emptyMap(); loaded = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block() }
                loaded = result
                picks = result.candidates.filter { it.blocked == null }.map { it.path + "|" + it.name }.toSet()
            } catch (e: IOException) {
                fail(e.message ?: "That source could not be read.")
            } catch (e: IllegalArgumentException) {
                fail(e.message ?: "That is not a skill file, zip, folder, or GitHub link.")
            } catch (e: Exception) {
                fail(e.message ?: "That source could not be read.")
            } finally {
                busy = false
            }
        }
        @Suppress("UNUSED_EXPRESSION") f
    }

    // P150: a shared-in skill (bytes) previews immediately, like Shiina's request handling.
    LaunchedEffect(flow, request) {
        val f = flow ?: return@LaunchedEffect
        val r = request ?: return@LaunchedEffect
        val bytes = r.bytes ?: return@LaunchedEffect
        runLoad { f.loadBytes(r.fileName ?: "SKILL.md", bytes, SkillOrigin.KIND_SHARE) }
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        runLoad {
            val (name, bytes) = SkillImportFlow.readUri(context, uri)
            flow!!.loadBytes(name, bytes, SkillOrigin.KIND_FILE)
        }
    }
    val launchTree = rememberOpenDocumentTreeLauncher { uri ->
        runLoad {
            val (name, files) = SkillImportFlow.readTree(context, uri)
            flow!!.loadFolder(name, files)
        }
    }

    PlainPage(title = "Import skill", onBack = onBack) {
        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("From file", "Paste text", "From GitHub").forEachIndexed { idx, label ->
                Box(
                    Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(17.dp))
                        .background(if (tab == idx) colors.ink else colors.fill)
                        .clickable { tab = idx; error = null },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(label, style = ShiinaType.Caption, color = if (tab == idx) colors.surface else colors.ink2)
                }
            }
        }

        when (tab) {
            0 -> {
                GroupCard {
                    ListRow(
                        if (busy) "Reading…" else "Choose a file",
                        subtitle = "SKILL.md, any .md/.zip/.skill/.tar.gz with one inside",
                        chevron = false, first = true,
                    ) {
                        fileLauncher.launch(arrayOf("*/*"))
                    }
                    ListRow(
                        "Choose a folder",
                        subtitle = "A skill folder picked from this device",
                        chevron = false,
                    ) { launchTree() }
                }
            }
            1 -> {
                GroupCard {
                    SkillTextField("Skill markdown", pasteText, singleLine = false) { pasteText = it }
                }
                Spacer(Modifier.height(8.dp))
                ShiinaButton("Preview pasted skill", {
                    if (pasteText.isBlank()) {
                        error = "Paste a skill's text first."
                    } else {
                        runLoad { flow!!.load(pasteText, SkillOrigin.KIND_PASTE) }
                    }
                }, large = false, enabled = !busy)
            }
            else -> {
                GroupCard {
                    SkillTextField("GitHub repo, folder or file link — or owner/repo", githubUrl, singleLine = false) { githubUrl = it }
                    Text(
                        "github.com/<owner>/<repo>, a /tree/ or /blob/ link, a raw file link, or owner/repo. " +
                            "The repository is downloaded once and every skill in it is listed below.",
                        style = ShiinaType.Hint, color = colors.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                ShiinaButton(if (busy) "Fetching…" else "Fetch from GitHub", {
                    if (githubUrl.isBlank()) {
                        error = "Paste a GitHub link or owner/repo first."
                    } else {
                        runLoad { flow!!.load(githubUrl, SkillOrigin.KIND_GITHUB) }
                    }
                }, large = false, enabled = !busy)
            }
        }

        if (flow == null && error == null) {
            Text("Loading the skill catalog…", style = ShiinaType.Hint, color = colors.ink3,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }
        if (error != null) {
            Text(error!!, style = ShiinaType.Caption, color = colors.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        }

        loaded?.let { l ->
            val f = flow
            val sensitive = ImportCandidateNotes.hasSensitive(l.candidates)
            Spacer(Modifier.height(12.dp))
            if (sensitive) {
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.badSoft)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Column {
                        Text(
                            stringResource(R.string.skill_import_sensitive_banner),
                            style = ShiinaType.Caption, color = colors.bad,
                        )
                        Text(
                            stringResource(R.string.skill_import_sensitive_body),
                            style = ShiinaType.Hint, color = colors.bad,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            GroupLabel("Found ${l.candidates.size} skill(s) · ${l.origin.label()}")
            GroupCard {
                if (l.candidates.isEmpty()) {
                    ListRow("No skills found", subtitle = "Nothing at that source looks like a skill.", chevron = false, first = true)
                }
                l.candidates.forEachIndexed { idx, c ->
                    val key = c.path + "|" + c.name
                    val isOpen = expanded == key
                    Column(Modifier.fillMaxWidth()) {
                        ListRow(
                            title = c.display,
                            subtitle = candidateSubtitle(c),
                            chevron = false, first = idx == 0,
                        ) { expanded = if (isOpen) null else key }
                        if (c.blocked != null) {
                            Text(
                                "Cannot import: ${blockedCopy(c.blocked!!)}",
                                style = ShiinaType.Caption, color = colors.bad,
                                modifier = Modifier.padding(start = 16.dp, bottom = 8.dp),
                            )
                        } else {
                            val picked = key in picks
                            Text(
                                if (picked) "☑ Add this skill" else "☐ Add this skill",
                                style = ShiinaType.Caption, color = colors.accent,
                                modifier = Modifier.clickable {
                                    picks = if (picked) picks - key else picks + key
                                }.padding(start = 16.dp, bottom = 8.dp, top = 2.dp),
                            )
                        }
                        if (c.warnings.isNotEmpty() || c.fixes.isNotEmpty()) {
                            val isSensitive = ImportCandidateNotes.isSensitive(c.warnings)
                            val tone = if (isSensitive) colors.bad else colors.warn
                            val toneSoft = if (isSensitive) colors.badSoft else colors.warnSoft
                            if (c.warnings.isNotEmpty()) {
                                Row(
                                    Modifier.padding(start = 16.dp, bottom = 4.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    c.warnings.forEach { code ->
                                        Box(
                                            Modifier.clip(RoundedCornerShape(50)).background(toneSoft)
                                                .padding(horizontal = 8.dp, vertical = 3.dp),
                                        ) {
                                            Text(warningLabel(code), style = ShiinaType.Caption, color = tone)
                                        }
                                    }
                                }
                            }
                            val detailsOpen = showDetails[key] == true
                            Text(
                                if (detailsOpen) stringResource(R.string.skill_import_hide_details)
                                else stringResource(R.string.skill_import_details),
                                style = ShiinaType.Caption, color = tone,
                                modifier = Modifier.clickable {
                                    showDetails = showDetails + (key to !detailsOpen)
                                }.padding(start = 16.dp, bottom = 8.dp, top = 2.dp),
                            )
                            if (detailsOpen) {
                                Column(Modifier.padding(start = 16.dp, bottom = 8.dp)) {
                                    c.warnings.forEach { code ->
                                        Text(
                                            "• ${warningDetail(code)}",
                                            style = ShiinaType.Hint, color = tone,
                                            modifier = Modifier.padding(bottom = 2.dp),
                                        )
                                    }
                                    if (c.fixes.isNotEmpty()) {
                                        Text(
                                            stringResource(R.string.skill_import_fixes_note),
                                            style = ShiinaType.Caption, color = colors.ink2,
                                            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
                                        )
                                        c.fixes.forEach { code ->
                                            Text(
                                                "• ${fixLabel(code)}",
                                                style = ShiinaType.Hint, color = colors.ink3,
                                                modifier = Modifier.padding(bottom = 2.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        if (isOpen) {
                            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                                SkillReadingView(readingBody(c), Modifier.fillMaxWidth().heightIn(max = 280.dp))
                            }
                        }
                    }
                }
            }
            val chosen = l.candidates.filter { it.blocked == null && (it.path + "|" + it.name) in picks }
            if (f != null && chosen.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                ShiinaButton("Add ${chosen.size} skill(s) on trial", {
                    busy = true; error = null
                    scope.launch {
                        try {
                            val names = withContext(Dispatchers.IO) { f.add(chosen, l.origin) }
                            savedNames = names
                            onSaved(names)
                        } catch (e: Exception) {
                            error = e.message ?: "Those skills could not be saved."
                        } finally {
                            busy = false
                        }
                    }
                }, large = false, enabled = !busy)
                val installs = chosen.flatMap { f.installs(it) }.distinct()
                if (installs.isNotEmpty()) {
                    Text(
                        "First run may need: ${installs.take(12).joinToString()}",
                        style = ShiinaType.Hint, color = colors.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
            }
        }

        if (savedNames.isNotEmpty()) {
            Text(
                "Added on trial: ${savedNames.joinToString { SkillsRegistryName(it) }}. Open Skills to pause, edit or delete them.",
                style = ShiinaType.Caption, color = colors.ok,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        FooterNote("Imports are validated with the core skill parser before saving. Nothing is downloaded except the one source you name.")
    }
}

private fun SkillsRegistryName(name: String): String = name.replace('-', ' ')

private fun candidateSubtitle(c: ImportCandidate): String = buildString {
    append(c.name)
    if (c.meta.description.isNotBlank()) append(" — ").append(c.meta.description)
    if (c.files.isNotEmpty()) append(" · ${c.files.size} attachment(s)")
    if (c.manualOnly) append(" · manual only")
    if (c.mcp.isNotEmpty()) append(" · needs MCP: ${c.mcp.joinToString()}")
}

/**
 * IMP-100: warning/fix/blocked copy for one candidate. Sized by
 * [ImportCandidateNotes]; the `@StringRes` copy lives in `strings.xml`,
 * falling back to the `:core` notes so an unknown/future code still
 * reads plainly.
 */
@Composable
private fun warningLabel(code: String): String = when (code) {
    "sensitive" -> stringResource(R.string.skill_import_warning_secrets)
    "description_long" -> stringResource(R.string.skill_import_warning_long_desc)
    "body_long" -> stringResource(R.string.skill_import_warning_long_body)
    "needs_mcp" -> stringResource(R.string.skill_import_warning_needs_mcp)
    else -> ImportCandidateNotes.warningLabel(code)
}

@Composable
private fun warningDetail(code: String): String = when (code) {
    "sensitive" -> stringResource(R.string.skill_import_warning_secrets_detail)
    "description_long" -> stringResource(R.string.skill_import_warning_long_desc_detail)
    "body_long" -> stringResource(R.string.skill_import_warning_long_body_detail)
    "needs_mcp" -> stringResource(R.string.skill_import_warning_needs_mcp_detail)
    else -> ImportCandidateNotes.warningDetail(code)
}

@Composable
private fun fixLabel(code: String): String = when (code) {
    "line_endings" -> stringResource(R.string.skill_import_fix_line_endings)
    "skill_file_renamed" -> stringResource(R.string.skill_import_fix_skill_file_renamed)
    "name_from_path" -> stringResource(R.string.skill_import_fix_name_from_path)
    "name_normalized" -> stringResource(R.string.skill_import_fix_name_normalized)
    "name_deduplicated" -> stringResource(R.string.skill_import_fix_name_deduplicated)
    "no_header" -> stringResource(R.string.skill_import_fix_no_header)
    "yaml_lenient" -> stringResource(R.string.skill_import_fix_yaml_lenient)
    "field_alias" -> stringResource(R.string.skill_import_fix_field_alias)
    "description_from_body" -> stringResource(R.string.skill_import_fix_description_from_body)
    "when_to_use_joined" -> stringResource(R.string.skill_import_fix_when_to_use_joined)
    "codex_metadata" -> stringResource(R.string.skill_import_fix_codex_metadata)
    "cursor_rule" -> stringResource(R.string.skill_import_fix_cursor_rule)
    "claude_command" -> stringResource(R.string.skill_import_fix_claude_command)
    "claude_agent" -> stringResource(R.string.skill_import_fix_claude_agent)
    "readme_main" -> stringResource(R.string.skill_import_fix_readme_main)
    "single_markdown" -> stringResource(R.string.skill_import_fix_single_markdown)
    else -> ImportCandidateNotes.fixLabel(code)
}

@Composable
private fun blockedCopy(code: String): String = when (code) {
    "too_many_files" -> stringResource(R.string.skill_import_blocked_too_many_files, SkillTree.MAX_FILES)
    "too_large" -> stringResource(
        R.string.skill_import_blocked_too_large,
        (SkillTree.MAX_BYTES / (1024L * 1024L)).toInt(),
    )
    "empty" -> stringResource(R.string.skill_import_blocked_empty)
    else -> ImportCandidateNotes.blockedCopy(code, SkillTree.MAX_FILES, SkillTree.MAX_BYTES)
}

/** Reading-view body: the parsed body when the header parsed cleanly, else the full markdown. */
private fun readingBody(c: ImportCandidate): String =
    c.meta.body.takeIf { it.isNotBlank() && (c.meta.name != null || c.meta.hadHeader) } ?: c.markdown

/**-kept for callers that only have raw markdown (preview helpers/tests). */
fun skillMetaOf(markdown: String): SkillMeta = SkillMeta.of(markdown)
