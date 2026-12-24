package com.example.shiina.skills

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.shiina.chat.MarkdownText
import com.example.shiina.core.assembly.knownToolNames
import com.example.shiina.core.assembly.knownTools
import com.example.shiina.core.agent.DO_STEPS_TOOL
import com.example.shiina.core.learn.knowledge.FrontMatter
import com.example.shiina.core.learn.knowledge.GuideCatalog
import com.example.shiina.core.learn.skills.PersonalSkill
import com.example.shiina.core.learn.skills.PersonalSkills
import com.example.shiina.core.learn.skills.SkillDrafter
import com.example.shiina.core.learn.skills.SkillMeta
import com.example.shiina.core.learn.skills.SkillStatus
import com.example.shiina.core.learn.skills.SkillYaml
import com.example.shiina.core.learn.teach.TeachReplay
import com.example.shiina.core.tool.Verb
import com.example.shiina.memory.MemoryRuntime
import com.example.shiina.settings.SkillEntry
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.SelectChip
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * P145/P146 skills list, backed by the real stores that exist today.
 *
 * Real APIs used: [SkillsRegistry] (name/description/enabled/pendingReview)
 * plus core [PersonalSkills] via its app implementation
 * `AndroidPersonalSkills` (filesDir/skills/personal — the same store the
 * `skill_save`/`skill_import` chat tools write, with full markdown bodies,
 * attached files, revision archive + restore). Personal skills carry the
 * full text: view/rendered reading view, full-text edit (validated with
 * [SkillDrafter.validate] for Shiina-format skills; standard imports stored
 * verbatim + marked edited), enable/pause (suspend/restore with status
 * restored via `restoredStatus()`), share (.md text for own skills, zip
 * via [SkillImportFlow.exportZip] for standard imports), restore previous
 * version (`revisions()`/`restore()`), delete, and upstream update check
 * for link-imported skills (`SkillImportFlow.checkUpdate`/`applyUpdate`).
 *
 * Auto-learned skills (P146) are the personal store's trial/active rows:
 * trial -> regular happens in core when a run using the skill verifies
 * (`SkillOutcomes.record`), off on repeated failure (core suspension rule).
 * This screen only reflects that state (Manual "Make regular" is NOT
 * offered: promotion is earned by a verified use, not a button).
 * "Write this down" stays host-callback-only: it needs the current
 * conversation's last user instruction, which only chat can supply
 * (`onDraftFromChat`); when the host passes none the row says so.
 */

/** One auto-learned (core `PersonalSkill`) row, as supplied by the host. */
data class AutoLearnedSkillUi(
    val name: String,
    val description: String = "",
    /** True when core marks it trial (`SkillStatus.trial`). */
    val trial: Boolean = false,
    val markdown: String = "",
)

/**
 * IMP-068: a personal skill is shown once in "Saved with full text", so the
 * device registry / auto-learned lists must omit names already present there
 * (and auto-learned must not repeat a registry name).
 */
internal fun uniqueDeviceSkills(
    registry: List<SkillEntry>,
    personal: List<PersonalSkill>,
): List<SkillEntry> {
    val shown = personal.map { it.name.lowercase() }.toSet()
    return registry.filterNot { it.name.lowercase() in shown }
}

internal fun uniqueAutoLearnedSkills(
    auto: List<AutoLearnedSkillUi>,
    personal: List<PersonalSkill>,
    registry: List<SkillEntry>,
): List<AutoLearnedSkillUi> {
    val shown = (personal.map { it.name.lowercase() } + registry.map { it.name.lowercase() }).toSet()
    return auto.filterNot { it.name.lowercase() in shown }
}

/** FileProvider authority as declared in the manifest (verified present there). */
fun skillShareAuthority(context: Context): String = context.packageName + ".fileprovider"

fun skillProviderAvailable(context: Context): Boolean =
    runCatching { context.packageManager.resolveContentProvider(skillShareAuthority(context), 0) }
        .getOrNull() != null

/** Writes [markdown] to `cacheDir/skills/<name>.md`; null when no FileProvider. */
fun writeSkillShareFile(context: Context, name: String, markdown: String): File? {
    if (!skillProviderAvailable(context)) return null
    val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "skill" }
    val dir = File(context.cacheDir, "skills").apply { mkdirs() }
    val file = File(dir, "$safe.md")
    file.writeText(markdown, Charsets.UTF_8)
    return file
}

/** Zips [entries] (name → markdown) into `cacheDir/skills/skills.zip` (java.util.zip). */
fun writeSkillsZip(context: Context, entries: List<Pair<String, String>>): File? {
    if (!skillProviderAvailable(context) || entries.isEmpty()) return null
    val dir = File(context.cacheDir, "skills").apply { mkdirs() }
    val zipFile = File(dir, "skills.zip")
    ZipOutputStream(zipFile.outputStream().buffered()).use { zip ->
        entries.forEach { (name, markdown) ->
            val safe = name.replace(Regex("[^A-Za-z0-9._-]"), "_").ifBlank { "skill" }
            zip.putNextEntry(ZipEntry("$safe.md"))
            zip.write(markdown.toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
    }
    return zipFile
}

/** Shares [file] via ACTION_SEND with a FileProvider URI. False when no provider. */
fun shareFile(context: Context, file: File, mime: String): Boolean {
    if (!skillProviderAvailable(context)) return false
    val uri = runCatching { FileProvider.getUriForFile(context, skillShareAuthority(context), file) }
        .getOrNull() ?: return false
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mime
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(intent, "Share skill").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

/** Note shown for registry-only rows (name/description store, no body). */
const val NO_BODY_STORE_NOTE =
    "This row is in the name/description registry only — it has no full text stored here, " +
        "so editing updates the description (the skill goes back to pending review). " +
        "Skills saved with their full text appear under Learned automatically below."

/** Markdown for a registry entry: a supplied auto-learned body if present, else a generated header. */
fun skillMarkdownOf(entry: SkillEntry, autoLearned: List<AutoLearnedSkillUi>): String {
    autoLearned.firstOrNull { it.name.equals(entry.name, ignoreCase = true) }?.markdown
        ?.takeIf { it.isNotBlank() }?.let { return it }
    // IMP-156: rendered through SkillYaml.render — colons, newlines and
    // quotes in the name/description are escaped by the YAML writer
    // instead of breaking (or closing) the front-matter header.
    val fields = linkedMapOf<String, Any?>("name" to entry.name)
    if (entry.description.isNotBlank()) fields["description"] = entry.description
    return SkillYaml.render(
        fields,
        entry.description.ifBlank { "(No description recorded for this skill.)" },
    ).trimEnd()
}

/**
 * IMP-156: single-line front-matter value — newlines and a leading `---`
 * would inject fake front-matter/end markers into the header. Kept for
 * callers that still need a flat one-line value (the preview caption in
 * [SkillEditDialog]); generated headers proper go through
 * `SkillYaml.render` now, which escapes these safely instead of
 * rewriting the user's text.
 */
fun yamlHeaderValue(raw: String): String =
    raw.replace(Regex("[\\r\\n]+"), " ").trim().replace(Regex("^-{3,}\\s*$"), "-")

/**
 * Read-only rendered view of a skill's markdown. `chat/MarkdownText.kt`'s
 * `MarkdownText` is public (verified: top-level `fun MarkdownText`), so it is
 * reused directly — headings/lists/code are distinguished by that renderer.
 */
@Composable
fun SkillReadingView(markdown: String, modifier: Modifier = Modifier) {
    MarkdownText(markdown, modifier = modifier)
}

@Composable
fun SkillTextField(label: String, value: String, singleLine: Boolean = true, onChange: (String) -> Unit) {
    val c = LocalShiinaColors.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(label, style = ShiinaType.Caption, color = c.ink3)
        BasicTextField(
            cursorBrush = androidx.compose.ui.graphics.SolidColor(c.accent),
            value = value, onValueChange = onChange, singleLine = singleLine,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                .clip(RoundedCornerShape(10.dp)).background(c.fill)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        )
    }
}

/**
 * Mount contract: `SkillsRoot(onBack)` from the Skills destination.
 *
 * Reads both real stores: the name/description [SkillsRegistry] (device
 * skills) and the on-device core `PersonalSkills` store (full-text skills
 * saved by chat tools, import, or Teach — listed under "Saved with full
 * text" with view/edit/enable/share/restore/delete/update-check). Pending
 * drafts in the personal store are listed with approve/reject.
 *
 * @param onDraftFromChat when non-null, "Write this down" invokes it with
 *   the current conversation context (chat access is the host's).
 *   When null the button is disabled with an honest reason.
 * @param autoLearned legacy host-supplied rows; when empty the section is
 *   derived from the real personal store instead.
 * @param onPromoteTrial legacy callback, unused: trial->regular is earned
 *   by a verified use in core, never a manual button.
 * @param importRequest P150: a skill shared into the app, opened in the import
 *   preview on entry. When null, a queued `MemoryRuntime.openRequest` import
 *   is consumed the same way (and cleared on exit), so the host only has to
 *   queue the request and push this screen.
 */
@Composable
fun SkillsRoot(
    onBack: () -> Unit,
    onDraftFromChat: ((String) -> Unit)? = null,
    autoLearned: List<AutoLearnedSkillUi> = emptyList(),
    onPromoteTrial: ((String) -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null,
    onOpenTeach: (() -> Unit)? = null,
    importRequest: SkillImportRequest? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    val store = remember(context) { personalSkillsStore(context) }
    // P150: a queued import request (MemoryRuntime.openRequest) opens the import preview.
    val memoryRuntime = remember(context) { MemoryRuntime.of(context) }
    val openRequest by memoryRuntime.openRequest.collectAsState()
    val pendingImport = importRequest ?: openRequest?.import
    var skills by remember { mutableStateOf(SkillsRegistry.load(context)) }
    var personal by remember { mutableStateOf<List<PersonalSkill>>(emptyList()) }
    var drafts by remember { mutableStateOf<Map<String, PersonalSkill>>(emptyMap()) }
    var selected by remember { mutableStateOf<SkillEntry?>(null) }
    var personalSelected by remember { mutableStateOf<PersonalSkill?>(null) }
    var personalEditing by remember { mutableStateOf<PersonalSkill?>(null) }
    var editing by remember { mutableStateOf<SkillEntry?>(null) }
    var checked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var newName by remember { mutableStateOf("") }
    var newDescription by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<SkillEntry?>(null) }
    var confirmPersonalDelete by remember { mutableStateOf<PersonalSkill?>(null) }
    var updateFor by remember { mutableStateOf<PersonalSkill?>(null) }
    var showImport by remember { mutableStateOf(false) }
    var showTeach by remember { mutableStateOf(false) }
    // IMP-073: system Back closes the inline sub-pages instead of popping Skills.
    var showAddSheet by remember { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = showImport || showTeach || showAddSheet) {
        when {
            showAddSheet -> showAddSheet = false
            showImport -> showImport = false
            else -> showTeach = false
        }
    }
    // One Add entry (#27): the sheet below replaces the three stacked
    // Import / Write / Add buttons; each mode keeps its own honest save
    // (import trial-add, Teach trial save, registry pending-review add).
    var addMode by remember { mutableStateOf(SkillAddMode.Import) }

    fun refreshPersonal() {
        personal = runCatching { store.list() }.getOrDefault(emptyList())
        drafts = runCatching { store.drafts() }.getOrDefault(emptyMap())
    }

    LaunchedEffect(store) {
        withContext(Dispatchers.IO) { refreshPersonal() }
    }

    LaunchedEffect(pendingImport) {
        if (pendingImport != null) showImport = true
    }

    // P150: a queued MemoryOpen.draftId opens that pending draft's detail
    // once the drafts load, then clears just the draftId part of the request
    // (an import queued alongside it stays queued for the preview above).
    LaunchedEffect(openRequest, drafts) {
        val draftId = openRequest?.draftId ?: return@LaunchedEffect
        drafts[draftId]?.let { draft ->
            personalSelected = draft
            memoryRuntime.requestOpen(openRequest?.copy(draftId = null))
        }
    }

    fun refresh() { skills = SkillsRegistry.load(context); refreshPersonal() }
    fun bodyOf(entry: SkillEntry): String =
        personal.firstOrNull { it.name.equals(entry.name, ignoreCase = true) }?.markdown
            ?: skillMarkdownOf(entry, autoLearned)

    fun personalByName(name: String): PersonalSkill? =
        personal.firstOrNull { it.name.equals(name, ignoreCase = true) }

    val shownSkills = uniqueDeviceSkills(skills, personal)
    val shownLearned = uniqueAutoLearnedSkills(autoLearned, personal, skills)

    if (showImport) {
        SkillImportRoot(
            onBack = { showImport = false; memoryRuntime.requestOpen(null); refresh() },
            onSaved = { showImport = false; memoryRuntime.requestOpen(null); refresh() },
            request = pendingImport,
        )
        return
    }
    if (showTeach) {
        TeachRoot(onBack = { showTeach = false }, onSaved = { showTeach = false; refresh() })
        return
    }

    PlainPage(title = "Skills", onBack = onBack) {
        GroupLabel("Device skills · ${shownSkills.size}")
        GroupCard {
            if (shownSkills.isEmpty()) {
                ListRow(
                    if (skills.isEmpty()) "No skills yet" else "Full-text skills are listed below",
                    subtitle = if (skills.isEmpty()) "Import or write one below" else "Every device skill here is shown once under Saved with full text",
                    chevron = false, first = true,
                )
            }
            shownSkills.forEachIndexed { idx, s ->
                val isChecked = s.name in checked
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth()
                            // P145: a registry row with a full-text counterpart opens its
                            // detail (view/edit/share/restore/check-updates/delete);
                            // registry-only rows keep the description-only dialog.
                            .clickable {
                                personalByName(s.name)?.let { personalSelected = it }
                                    ?: run { selected = s }
                            }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(SkillsRegistry.displayName(s.name), style = ShiinaType.Body, color = colors.ink)
                            Text(
                                s.description.ifBlank {
                                    when {
                                        s.pendingReview -> "Awaiting review"
                                        s.enabled -> "Enabled skill"
                                        else -> "Paused skill"
                                    }
                                },
                                style = ShiinaType.Caption, color = colors.ink3,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            if (s.pendingReview) {
                                Text(
                                    "Pending review", style = ShiinaType.Caption, color = colors.warn,
                                    modifier = Modifier.padding(top = 2.dp),
                                )
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        if (s.pendingReview) {
                            Text(
                                "Review", style = ShiinaType.Caption, color = colors.warn,
                                modifier = Modifier.clickable {
                                    SkillsRegistry.approve(context, s.name); refresh()
                                }.padding(horizontal = 8.dp, vertical = 10.dp),
                            )
                        } else {
                            ShiinaSwitch(
                                checked = s.enabled,
                                onCheckedChange = { v ->
                                    SkillsRegistry.setEnabled(context, s.name, v); refresh()
                                },
                            )
                        }
                        Text(
                            if (isChecked) "☑" else "☐",
                            style = ShiinaType.Body, color = colors.ink2,
                            modifier = Modifier.clickable {
                                checked = if (isChecked) checked - s.name else checked + s.name
                            }.padding(start = 10.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
                        )
                    }
                    if (idx > 0) {
                        Box(
                            Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp)
                                .background(colors.hair),
                        )
                    }
                }
            }
        }

        if (checked.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Share ${checked.size} as zip", {
                val entries = shownSkills.filter { it.name in checked }.map { it.name to bodyOf(it) }
                val zip = writeSkillsZip(context, entries)
                note = if (zip != null && shareFile(context, zip, "application/zip")) {
                    null
                } else {
                    "Sharing needs the app's file share provider, which is not available right now. " +
                        "The zip was written to the app cache (${zip?.absolutePath ?: "not written"})."
                }
            }, large = false)
        }

        Spacer(Modifier.height(12.dp))
        GroupLabel("Saved with full text · ${personal.size}")
        GroupCard {
            if (personal.isEmpty()) {
                ListRow(
                    "Nothing saved with full text yet",
                    subtitle = "Skills saved by chat, imported, or taught appear here with their full text",
                    chevron = false, first = true,
                )
            }
            personal.forEachIndexed { idx, s ->
                val meta = SkillMeta.of(s.markdown)
                val suspended = s.status == SkillStatus.suspended
                val trial = s.status == SkillStatus.trial
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { personalSelected = s }
                            .padding(horizontal = 16.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                meta.display ?: SkillsRegistry.displayName(s.name),
                                style = ShiinaType.Body, color = colors.ink,
                            )
                            Text(
                                meta.description.ifBlank {
                                    when {
                                        suspended -> "Paused — recent tries did not work"
                                        trial -> "Trial — not verified yet"
                                        s.standardImport -> "Imported, kept as published"
                                        s.createdByUser -> "Written down at your request"
                                        s.learnedFrom != null -> "Learned from a completed task"
                                        else -> "Enabled skill"
                                    }
                                },
                                style = ShiinaType.Caption, color = colors.ink3,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                            val detail = detailLine(s)
                            if (detail.isNotBlank()) {
                                Text(detail, style = ShiinaType.Caption, color = colors.ink3,
                                    modifier = Modifier.padding(top = 2.dp))
                            }
                        }
                        Spacer(Modifier.width(8.dp))
                        ShiinaSwitch(
                            checked = !suspended,
                            onCheckedChange = { on ->
                                scope.launch(Dispatchers.IO) {
                                    runCatching {
                                        if (on) store.update(s.name) {
                                            it.copy(status = it.restoredStatus(), outcomes = emptyList())
                                        } else store.update(s.name) {
                                            it.copy(status = SkillStatus.suspended)
                                        }
                                    }
                                    withContext(Dispatchers.Main) { refreshPersonal() }
                                }
                            },
                        )
                    }
                    if (idx > 0) {
                        Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(0.5.dp).background(colors.hair))
                    }
                }
            }
        }

        if (drafts.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            GroupLabel("Waiting for your approval · ${drafts.size}")
            GroupCard {
                drafts.entries.forEachIndexed { idx, (id, d) ->
                    val meta = SkillMeta.of(d.markdown)
                    Column(Modifier.fillMaxWidth()) {
                        ListRow(
                            title = meta.display ?: SkillsRegistry.displayName(d.name),
                            subtitle = meta.description.ifBlank { "Draft skill" } +
                                (if (d.replacesDraftOf != null) " · updates an existing skill" else ""),
                            chevron = false, first = idx == 0,
                        ) { personalSelected = d }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                            Text(
                                "Approve", style = ShiinaType.Caption, color = colors.accent,
                                modifier = Modifier.clickable {
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { store.approve(id) }
                                        withContext(Dispatchers.Main) { refreshPersonal(); refresh() }
                                    }
                                }.padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                            Text(
                                "Reject", style = ShiinaType.Caption, color = colors.bad,
                                modifier = Modifier.clickable {
                                    scope.launch(Dispatchers.IO) {
                                        runCatching { store.reject(id) }
                                        withContext(Dispatchers.Main) { refreshPersonal() }
                                    }
                                }.padding(horizontal = 8.dp, vertical = 8.dp),
                            )
                        }
                    }
                }
            }
        }

        if (shownLearned.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            GroupLabel("Learned automatically · ${shownLearned.size}")
            AutoLearnedSection(
                items = shownLearned,
                onDraftFromChat = onDraftFromChat,
                onPromoteTrial = null,
                onOpen = { name ->
                    personalByName(name)?.let { personalSelected = it }
                        ?: shownLearned.firstOrNull { it.name == name }?.let {
                            selected = SkillEntry(it.name, it.description, enabled = true, pendingReview = it.trial)
                        }
                },
            )
        }

        Spacer(Modifier.height(12.dp))
        ShiinaButton("Add skill", { showAddSheet = true }, large = false)

        if (showAddSheet) {
            SkillAddSheet(
                mode = addMode,
                onMode = { addMode = it },
                onDismiss = { showAddSheet = false },
                onImport = {
                    showAddSheet = false
                    if (onOpenImport != null) onOpenImport() else showImport = true
                },
                onTeach = {
                    showAddSheet = false
                    if (onOpenTeach != null) onOpenTeach() else showTeach = true
                },
                newName = newName,
                onNewName = { newName = it },
                newDescription = newDescription,
                onNewDescription = { newDescription = it },
                onAddByName = {
                    if (newName.isNotBlank()) {
                        SkillsRegistry.add(context, newName.trim(), newDescription.trim())
                        newName = ""; newDescription = ""; showAddSheet = false; refresh()
                    }
                },
            )
        }

        if (note != null) {
            Text(
                note!!, style = ShiinaType.Caption, color = colors.warn,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        FooterNote(
            "Skills are stored on this device. Link-imported skills can check for updates from their " +
                "source; skills written here have no upstream to check."
        )
    }

    personalSelected?.let { s ->
        val live = personalByName(s.name) ?: s
        PersonalSkillDetailDialog(
            skill = live,
            revisions = sortedSkillRevisions(
                runCatching { store.revisions(live.name) }.getOrDefault(emptyList()),
            ),
            onDismiss = { personalSelected = null },
            onEdit = { personalEditing = live },
            onShare = {
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { sharePersonalSkill(context, store, live) }
                    note = if (ok) null else
                        "Sharing needs the app's file share provider, which is not available right now."
                }
            },
            onRestoreRevision = { revision ->
                scope.launch(Dispatchers.IO) {
                    val done = runCatching { store.restore(revision.id) }.getOrDefault(false)
                    withContext(Dispatchers.Main) {
                        note = if (done) {
                            null
                        } else {
                            "That earlier version could not be restored."
                        }
                        refreshPersonal()
                        personalByName(live.name)?.let { personalSelected = it }
                    }
                }
            },
            onCheckUpdate = if (canCheckUpdate(live)) ({ updateFor = live }) else null,
            onDelete = { confirmPersonalDelete = live },
        )
    }

    personalEditing?.let { s ->
        val live = personalByName(s.name) ?: s
        PersonalSkillEditDialog(
            skill = live,
            onDismiss = { personalEditing = null },
            onSave = { text ->
                scope.launch(Dispatchers.IO) {
                    val problem = editPersonalSkill(store, live, text)
                    withContext(Dispatchers.Main) {
                        if (problem != null) {
                            note = problem
                        } else {
                            personalEditing = null
                            refreshPersonal()
                            personalByName(live.name)?.let { personalSelected = it }
                        }
                    }
                }
            },
        )
    }

    updateFor?.let { s ->
        SkillUpdateDialog(
            skill = s,
            onDismiss = { updateFor = null },
            onApply = { u ->
                scope.launch(Dispatchers.IO) {
                    val failed = runCatching {
                        val f = skillImportFlow(context, store)
                        val current = store.get(s.name) ?: error("skill no longer exists")
                        f.applyUpdate(current, u)
                    }.exceptionOrNull()
                    withContext(Dispatchers.Main) {
                        updateFor = null
                        refreshPersonal()
                        note = if (failed == null) {
                            "Skill updated from its source. The previous version can be restored from its detail."
                        } else {
                            "The update could not be saved (${failed.message ?: "unknown error"}). Your current version is unchanged."
                        }
                    }
                }
            },
        )
    }

    confirmPersonalDelete?.let { s ->
        AlertDialog(
            onDismissRequest = { confirmPersonalDelete = null },
            title = { Text("Delete skill?") },
            text = { Text("\"${SkillsRegistry.displayName(s.name)}\" will be removed from this device. An archived copy stays available for restore.") },
            confirmButton = {
                TextButton(onClick = {
                    scope.launch(Dispatchers.IO) {
                        runCatching { store.remove(s.name) }
                        withContext(Dispatchers.Main) {
                            confirmPersonalDelete = null
                            if (personalSelected?.name == s.name) personalSelected = null
                            refreshPersonal()
                        }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmPersonalDelete = null }) { Text("Cancel") } },
        )
    }

    selected?.let { entry ->
        SkillDetailDialog(
            entry = entry,
            body = bodyOf(entry),
            onDismiss = { selected = null },
            onEdit = { editing = entry },
            onShare = {
                val file = writeSkillShareFile(context, entry.name, bodyOf(entry))
                val ok = file != null && shareFile(context, file, "text/markdown")
                note = if (ok) null else
                    "Sharing needs the app's file share provider, which is not available right now."
            },
            onDelete = { confirmDelete = entry },
        )
    }

    editing?.let { entry ->
        SkillEditDialog(
            entry = entry,
            onDismiss = { editing = null },
            onSaveDescription = { description ->
                // Only public write path today: add() upserts by name and returns the
                // skill to pending review. The dialog states this honestly.
                SkillsRegistry.add(context, entry.name, description)
                editing = null
                refresh()
            },
        )
    }

    confirmDelete?.let { entry ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete skill?") },
            text = { Text("\"${SkillsRegistry.displayName(entry.name)}\" will be removed from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    SkillsRegistry.remove(context, entry.name)
                    confirmDelete = null
                    if (selected?.name == entry.name) selected = null
                    refresh()
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

/**
 * The three ways a skill gets written, behind the one "Add skill" entry
 * (#27). Import and Teach are destinations (their own pages/validation);
 * "Add by name" keeps its former inline form and its honest
 * pending-review registry write — it creates no full text, and the sheet
 * says so. Drafts hoisted in [SkillsRoot] (`newName`/`newDescription`)
 * survive mode switches, as in the mini-app Add sheet (#24).
 */
private enum class SkillAddMode { Import, Teach, ByName }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SkillAddSheet(
    mode: SkillAddMode,
    onMode: (SkillAddMode) -> Unit,
    onDismiss: () -> Unit,
    onImport: () -> Unit,
    onTeach: () -> Unit,
    newName: String,
    onNewName: (String) -> Unit,
    newDescription: String,
    onNewDescription: (String) -> Unit,
    onAddByName: () -> Unit,
) {
    val colors = LocalShiinaColors.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = colors.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = 640.dp).imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text("Add skill", style = ShiinaType.Title, color = colors.ink)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                SkillAddMode.entries.forEachIndexed { i, m ->
                    if (i > 0) Spacer(Modifier.width(8.dp))
                    SelectChip(
                        text = when (m) {
                            SkillAddMode.Import -> "Import"
                            SkillAddMode.Teach -> "Write instructions"
                            SkillAddMode.ByName -> "Add by name"
                        },
                        selected = mode == m,
                        onClick = { onMode(m) },
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            when (mode) {
                SkillAddMode.Import -> Column {
                    Text(
                        "Bring a skill in from a file, folder, pasted text or a GitHub link. " +
                            "Nothing is saved until you preview it and choose Add on trial.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton("Import a skill", onImport, large = false)
                }
                SkillAddMode.Teach -> Column {
                    Text(
                        "Write the instructions yourself, or demonstrate once on screen. " +
                            "The skill is saved on trial and becomes regular after a verified use.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton("Write instructions (Teach)", onTeach, large = false)
                }
                SkillAddMode.ByName -> Column {
                    Text(
                        "Registers a name and description only (no full text) and puts it in " +
                            "pending review, as before. For a skill you can use, import or teach one so its full text is stored.",
                        style = ShiinaType.Caption, color = colors.ink3,
                    )
                    Spacer(Modifier.height(8.dp))
                    GroupCard {
                        SkillTextField("Skill name", newName) { onNewName(it) }
                        SkillTextField("What it does (description)", newDescription) { onNewDescription(it) }
                    }
                    Spacer(Modifier.height(8.dp))
                    ShiinaButton("Add skill", onAddByName, large = false, enabled = newName.isNotBlank())
                }
            }
            Spacer(Modifier.height(20.dp))
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    }
}

@Composable
fun SkillDetailDialog(
    entry: SkillEntry,
    body: String,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(SkillsRegistry.displayName(entry.name)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    entry.description.ifBlank { if (entry.pendingReview) "Awaiting review" else "Enabled skill" },
                    style = ShiinaType.Caption, color = colors.ink3,
                )
                if (entry.pendingReview) {
                    Text(
                        "Pending review — tap Review in the list to approve it.",
                        style = ShiinaType.Caption, color = colors.warn,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                SkillReadingView(body, Modifier.fillMaxWidth().heightIn(max = 320.dp))
                Text(
                    NO_BODY_STORE_NOTE, style = ShiinaType.Hint, color = colors.ink3,
                    modifier = Modifier.padding(top = 8.dp),
                )
                // Registry-only rows live in SkillsRegistry (name/description/
                // enabled only): there is no version archive to restore from
                // and no upstream link to check. Full-text skills below offer both.
                Text(
                    "Earlier versions: none archived for registry-only skills. " +
                        "Updates: no upstream link stored here to check against.",
                    style = ShiinaType.Hint, color = colors.ink3,
                    modifier = Modifier.padding(top = 4.dp),
                )
                if (!skillProviderAvailable(context)) {
                    Text(
                        "File sharing is unavailable: no usable FileProvider is declared for this build.",
                        style = ShiinaType.Hint, color = colors.warn,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(onClick = onShare) { Text("Share .md") }
                TextButton(onClick = onDelete) { Text("Delete") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
fun SkillEditDialog(
    entry: SkillEntry,
    onDismiss: () -> Unit,
    onSaveDescription: (String) -> Unit,
) {
    val colors = LocalShiinaColors.current
    var description by remember(entry.name) { mutableStateOf(entry.description) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${SkillsRegistry.displayName(entry.name)}") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(NO_BODY_STORE_NOTE, style = ShiinaType.Hint, color = colors.ink3)
                Spacer(Modifier.height(8.dp))
                SkillTextField("Description (the text the store keeps)", description, singleLine = false) {
                    description = it
                }
                // IMP-156: the preview header is rendered through
                // SkillYaml.render like the saved markdown — same escaping
                // (colons/newlines/quotes), so what the caption shows is
                // what the store will hold.
                val preview = SkillYaml.render(
                    linkedMapOf<String, Any?>("name" to entry.name).apply {
                        if (description.isNotBlank()) put("description", description)
                    },
                    FrontMatter.parse(skillMarkdownOf(entry, emptyList())).second,
                ).trimEnd()
                Text(
                    "Full-text preview after saving the description:",
                    style = ShiinaType.Caption, color = colors.ink3,
                    modifier = Modifier.padding(top = 4.dp),
                )
                SkillReadingView(preview, Modifier.fillMaxWidth().heightIn(max = 180.dp))
            }
        },
        confirmButton = {
            TextButton(onClick = { onSaveDescription(description.trim()) }) { Text("Save description") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

// ------------------------------------------------------------------ auto-learned (P146)

@Composable
fun AutoLearnedSection(
    items: List<AutoLearnedSkillUi>,
    onDraftFromChat: ((String) -> Unit)? = null,
    onPromoteTrial: ((String) -> Unit)? = null,
    onOpen: (String) -> Unit = {},
) {
    val c = LocalShiinaColors.current
    GroupCard {
        if (items.isEmpty()) {
            ListRow(
                "Nothing learned yet",
                subtitle = "No auto-learned skills are recorded on this device",
                chevron = false, first = true,
            )
        }
        items.forEachIndexed { idx, item ->
            Column(Modifier.fillMaxWidth()) {
                ListRow(
                    title = item.name,
                    subtitle = item.description.ifBlank {
                        if (item.trial) "Trial — not verified yet" else "Learned from a completed task"
                    },
                    value = if (item.trial) "Trial" else "Regular",
                    valueTone = if (item.trial) ValueTone.Warn else ValueTone.Plain,
                    chevron = false, first = idx == 0,
                ) { onOpen(item.name) }
                if (item.trial) {
                    if (onPromoteTrial != null) {
                        Text(
                            "Make regular",
                            style = ShiinaType.Caption, color = c.accent,
                            modifier = Modifier.clickable { onPromoteTrial(item.name) }
                                .padding(start = 16.dp, bottom = 10.dp, top = 2.dp),
                        )
                    } else {
                        Text(
                            "Trial skills become regular after a verified use; there is no manual " +
                                "promote action in the store yet.",
                            style = ShiinaType.Hint, color = c.ink3,
                            modifier = Modifier.padding(start = 16.dp, bottom = 10.dp),
                        )
                    }
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    "Write this down", style = ShiinaType.Body,
                    color = if (onDraftFromChat == null) c.ink3 else c.ink,
                )
                Text(
                    if (onDraftFromChat == null) {
                        "Turn the current conversation's last instruction into a draft skill. " +
                            "Unavailable here: the host did not supply a chat callback."
                    } else {
                        "Turn the current conversation's last instruction into a draft skill."
                    },
                    style = ShiinaType.Caption, color = c.ink3,
                )
            }
            Spacer(Modifier.width(8.dp))
            ShiinaButton(
                "Draft it",
                // The host supplies the current conversation's last user instruction
                // through this callback; this screen has no ChatState access (chat/*).
                { onDraftFromChat?.invoke("") },
                enabled = onDraftFromChat != null, large = false,
                modifier = Modifier.width(110.dp),
            )
        }
    }
}

// ------------------------------------------------------------------ personal skills (P145 full text)

private fun detailLine(s: PersonalSkill): String = buildList {
    s.origin?.label()?.takeIf { it.isNotBlank() }?.let { add("From $it") }
    if (s.origin?.edited == true) add("Edited on this device")
    if (s.outcomes.isNotEmpty()) add("Recent tries: ${s.outcomes.joinToString(" · ")}")
    val files = runCatching { s.name }.getOrNull()
    @Suppress("UNUSED_EXPRESSION") files
}.joinToString(" · ")

/** P145 update check is only possible for link-imported skills (real http(s) origin). */
fun skillCanCheckUpdate(s: PersonalSkill): Boolean {
    val origin = s.origin ?: return false
    return origin.url?.let { it.startsWith("https://") || it.startsWith("http://") } == true
}

private fun canCheckUpdate(s: PersonalSkill): Boolean = skillCanCheckUpdate(s)

/** P145 restore list: newest archived version first, whatever order the store returned. */
fun sortedSkillRevisions(revisions: List<com.example.shiina.core.learn.skills.SkillRevision>): List<com.example.shiina.core.learn.skills.SkillRevision> =
    revisions.sortedByDescending { it.atMs }

/** One restore row's label: what archived it and when (locale date, empty when unknown). */
fun skillRevisionLabel(revision: com.example.shiina.core.learn.skills.SkillRevision): String {
    val what = revision.operation.ifBlank { "Earlier version" }
    if (revision.atMs <= 0L) return what
    val whenText = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(revision.atMs))
    return "$what · $whenText"
}

/** Full-text edit (P145): standard imports stored verbatim + marked edited; Shiina-format validated first. */
private fun editPersonalSkill(store: PersonalSkills, current: PersonalSkill, text: String): String? {
    if (current.standardImport) {
        val updated = store.update(current.name) {
            it.copy(markdown = text, origin = it.origin?.copy(edited = true))
        }
        return if (updated == null) "This skill changed since it was opened; reopen it and try again." else null
    }
    val toolNames = knownToolNames()
    val scriptTool = knownTools().nameOf(Verb.RunBundledScript)
    // Same runnable-script set the import flow validates with (bundled catalog);
    // emptySet() here rejected valid edits of skills using a bundled script.
    val runnable = runCatching { GuideCatalog.loadBundled().runnableScripts() }.getOrDefault(emptySet())
    val problem = SkillDrafter.validate(text, toolNames, scriptTool, runnable, userAsked = true)
    if (problem != null) return editProblemText(problem)
    val updated = store.update(current.name) {
        it.copy(markdown = PersonalSkills.withName(text, current.name))
    }
    return if (updated == null) "This skill changed since it was opened; reopen it and try again." else null
}

private fun editProblemText(code: String): String = when (code) {
    "invalid_name" -> "The skill name in the header is missing or not allowed (lowercase letters, numbers and hyphens)."
    "missing_description" -> "Give the skill a description."
    "missing_section" -> "The skill needs the sections: ${SkillDrafter.SECTIONS.joinToString(", ") { "## $it" }}."
    "too_long" -> "The skill is too long."
    "unknown_tool" -> "The skill mentions a tool Shiina does not have."
    "unrunnable_script" -> "The skill mentions a script that is not marked runnable."
    else -> "That text is not a valid skill ($code)."
}

/** Share (P145): standard imports as a directory zip; own skills as shareable markdown text/file. */
private fun sharePersonalSkill(context: Context, store: PersonalSkills, s: PersonalSkill): Boolean {
    if (s.standardImport) {
        val flow = runCatching { skillImportFlow(context, store) }.getOrNull() ?: return false
        val bytes = runCatching { flow.exportZip(s) }.getOrNull() ?: return false
        val dir = File(context.cacheDir, "skill-share").apply { deleteRecursively(); mkdirs() }
        val file = File(dir, "${s.name}.zip").apply { writeBytes(bytes) }
        return shareFile(context, file, "application/zip")
    }
    val text = com.example.shiina.core.learn.skills.SkillImport.shareable(s.markdown)
    val file = writeSkillShareFile(context, s.name, s.markdown)
    if (file != null && shareFile(context, file, "text/markdown")) return true
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, SkillsRegistry.displayName(s.name))
        putExtra(Intent.EXTRA_TEXT, text)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        context.startActivity(Intent.createChooser(intent, "Share skill").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    }.getOrDefault(false)
}

@Composable
private fun PersonalSkillDetailDialog(
    skill: PersonalSkill,
    revisions: List<com.example.shiina.core.learn.skills.SkillRevision>,
    onDismiss: () -> Unit,
    onEdit: () -> Unit,
    onShare: () -> Unit,
    onRestoreRevision: (com.example.shiina.core.learn.skills.SkillRevision) -> Unit,
    onCheckUpdate: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val meta = SkillMeta.of(skill.markdown)
    val body = meta.body.takeIf { it.isNotBlank() && (meta.name != null || meta.hadHeader) } ?: skill.markdown
    // IMP-185: prompt for each {{name}} this skill declares and dry-run the
    // filled text. Read-only verification — nothing executes and the stored
    // skill is never rewritten here.
    val declaredVars = remember(skill.name, skill.markdown) { TeachReplay.variablesIn(body) }
    var dryValues by remember(skill.name) { mutableStateOf<Map<String, String>>(emptyMap()) }
    var dryReport by remember(skill.name) { mutableStateOf<TeachReplay.Report?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(meta.display ?: SkillsRegistry.displayName(skill.name)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    buildString {
                        append(
                            when (skill.status) {
                                SkillStatus.trial -> "Trial — becomes regular after a verified use"
                                SkillStatus.suspended -> "Paused — recent tries did not work"
                                SkillStatus.pending -> "Waiting for approval"
                                SkillStatus.active -> "Enabled skill"
                            }
                        )
                        skill.origin?.label()?.let { append(" · From $it") }
                        if (skill.origin?.edited == true) append(" · Edited here")
                        if (skill.createdByUser) append(" · Written down at your request")
                        if (skill.imported) append(" · Imported")
                    },
                    style = ShiinaType.Caption, color = colors.ink3,
                )
                if (skill.outcomes.isNotEmpty()) {
                    Text(
                        "Recent tries: ${skill.outcomes.joinToString(" · ")}",
                        style = ShiinaType.Caption, color = colors.ink3,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
                val files = remember(skill.name) {
                    runCatching { personalSkillsStore(context).files(skill.name) }.getOrDefault(emptyList())
                }
                if (files.isNotEmpty()) {
                    Text(
                        "Files: ${files.take(20).joinToString()}" + if (files.size > 20) " …" else "",
                        style = ShiinaType.Hint, color = colors.ink3,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                SkillReadingView(body, Modifier.fillMaxWidth().heightIn(max = 320.dp))
                if (declaredVars.isNotEmpty()) {
                    Text(
                        "Inputs: " + declaredVars.joinToString(", ") { "{{$it}}" } +
                            " — you will be asked for each value when this skill is used.",
                        style = ShiinaType.Hint, color = colors.ink3,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    declaredVars.forEach { name ->
                        var dvalue by remember(skill.name, name) { mutableStateOf(dryValues[name] ?: "") }
                        BasicTextField(
                            value = dvalue,
                            onValueChange = {
                                dvalue = it
                                dryValues = dryValues + (name to it)
                                dryReport = null
                            },
                            singleLine = true,
                            textStyle = ShiinaType.Caption.copy(color = colors.ink),
                            modifier = Modifier.fillMaxWidth()
                                .padding(top = 6.dp, bottom = 2.dp)
                                .horizontalScroll(rememberScrollState()),
                            decorationBox = { inner ->
                                Box {
                                    if (dvalue.isEmpty()) {
                                        Text(
                                            "Test value for {{" + name + "}}",
                                            style = ShiinaType.Caption, color = colors.ink3,
                                        )
                                    }
                                    inner()
                                }
                            },
                        )
                    }
                    TextButton(onClick = { dryReport = TeachReplay.verifyText(body, dryValues) }) {
                        Text("Test replay (dry-run)")
                    }
                    dryReport?.let { report ->
                        if (report.ok) {
                            Text(
                                "Dry-run passed: every variable has a test value. Nothing was executed.",
                                style = ShiinaType.Caption, color = colors.ok,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        } else {
                            Text(
                                "Still missing: " + report.missing.joinToString(", ") { "{{$it}}" } +
                                    ". Fill those in to pass the dry-run.",
                                style = ShiinaType.Caption, color = colors.warn,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Text(
                            "Filled preview:",
                            style = ShiinaType.Hint, color = colors.ink3,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        SkillReadingView(
                            report.lines.joinToString("\n"),
                            Modifier.fillMaxWidth().heightIn(max = 220.dp),
                        )
                    }
                }
                if (revisions.isNotEmpty()) {
                    Text(
                        "Earlier versions (${revisions.size} archived) — tap one to restore it; " +
                            "the current version is archived first, so this can be undone the same way:",
                        style = ShiinaType.Hint, color = colors.ink3,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                    revisions.forEach { revision ->
                        Text(
                            "Restore: ${skillRevisionLabel(revision)}",
                            style = ShiinaType.Caption, color = colors.accent,
                            modifier = Modifier.clickable { onRestoreRevision(revision) }
                                .padding(top = 6.dp, bottom = 2.dp),
                        )
                    }
                }
                // #27: no "Check updates" dead end — when no upstream link is
                // stored there is nothing to offer, so the dialog simply
                // omits the action (the button above is likewise only
                // present when canCheckUpdate passes). Registry-only rows
                // keep their honest no-upstream note in SkillDetailDialog.
                if (!skillProviderAvailable(context)) {
                    Text(
                        "File sharing is unavailable: no usable FileProvider is declared for this build. Sharing as text still works.",
                        style = ShiinaType.Hint, color = colors.warn,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            Row {
                TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(onClick = onShare) { Text("Share") }
                if (onCheckUpdate != null) {
                    TextButton(onClick = onCheckUpdate) { Text("Check updates") }
                }
                TextButton(onClick = onDelete) { Text("Delete") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun PersonalSkillEditDialog(
    skill: PersonalSkill,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember(skill.name, skill.markdown) { mutableStateOf(skill.markdown) }
    var problem by remember(skill.name) { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit ${SkillsRegistry.displayName(skill.name)}") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                if (skill.standardImport) {
                    Text(
                        "Imported skill: edits are stored as written and marked as edited here (an upstream update will replace them).",
                        style = ShiinaType.Hint, color = LocalShiinaColors.current.ink3,
                    )
                }
                SkillTextField("Full text", text, singleLine = false) {
                    text = it; problem = null
                }
                problem?.let {
                    Text(it, style = ShiinaType.Hint, color = LocalShiinaColors.current.bad,
                        modifier = Modifier.padding(top = 4.dp))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(text) },
                enabled = text.isNotBlank(),
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun SkillUpdateDialog(
    skill: PersonalSkill,
    onDismiss: () -> Unit,
    onApply: (SkillImportFlow.Update) -> Unit,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val scope = rememberCoroutineScope()
    var state by remember(skill.name) { mutableStateOf<Any?>(null) }
    LaunchedEffect(skill.name) {
        state = try {
            withContext(Dispatchers.IO) {
                val store = personalSkillsStore(context)
                val current = store.get(skill.name) ?: return@withContext false
                skillImportFlow(context, store).checkUpdate(current) ?: false
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: IllegalArgumentException) {
            "This skill has no link to check."
        } catch (e: IOException) {
            "Update check failed: ${e.message ?: "the source could not be reached"}"
        }
    }
    val update = state as? SkillImportFlow.Update
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Check for updates") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
                when (val st = state) {
                    null -> Text("Checking…", style = ShiinaType.Body, color = colors.ink)
                    false -> Text("No update: the source copy matches this skill.", style = ShiinaType.Body, color = colors.ink)
                    is String -> Text(st, style = ShiinaType.Body, color = colors.bad)
                    is SkillImportFlow.Update -> {
                        Text("An update is available at the source:", style = ShiinaType.Body, color = colors.ink)
                        st.changed.take(200).forEach { line ->
                            Text(
                                line, style = ShiinaType.Caption,
                                color = if (line.startsWith("+")) colors.ok else colors.bad,
                                modifier = Modifier.padding(top = 2.dp),
                            )
                        }
                        if (st.files.isNotEmpty()) {
                            Text(
                                "Files: ${st.files.take(30).joinToString()}",
                                style = ShiinaType.Caption, color = colors.ink2,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                        if (skill.origin?.edited == true) {
                            Text(
                                "You edited this skill here; updating replaces your edits. The previous version stays restorable.",
                                style = ShiinaType.Caption, color = colors.warn,
                                modifier = Modifier.padding(top = 6.dp),
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (update != null) {
                TextButton(onClick = { onApply(update) }) { Text("Update skill") }
            } else {
                TextButton(onClick = onDismiss) { Text("OK") }
            }
        },
        dismissButton = {
            if (update != null) TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
