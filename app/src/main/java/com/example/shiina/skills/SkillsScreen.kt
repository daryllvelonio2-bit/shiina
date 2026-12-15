package com.example.shiina.skills

import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.shiina.chat.MarkdownText
import com.example.shiina.core.learn.knowledge.FrontMatter
import com.example.shiina.settings.SkillEntry
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.components.ShiinaSwitch
import com.example.shiina.ui.components.ValueTone
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * P145/P146 skills list, backed only by the real store that exists today.
 *
 * Real APIs used: [SkillsRegistry.load], [SkillsRegistry.add] (upsert by name,
 * starts pending-review), [SkillsRegistry.remove], [SkillsRegistry.setEnabled],
 * [SkillsRegistry.approve], [SkillsRegistry.displayName].
 *
 * REPORT — missing registry methods (not ours to add; do not fake them):
 * - No markdown body store or `update(name, markdown)` in SkillsRegistry:
 *   it persists name/description/enabled/pendingReview only. Full-text edit
 *   therefore edits the description via `add()` (upsert, back to pending
 *   review) and the UI says so. Needed: `SkillsRegistry.updateBody(name, markdown)`
 *   plus body persistence, or a real `PersonalSkills` app store.
 * - No version history in SkillsRegistry and no app `PersonalSkills`
 *   implementation of core `revisions()/restore()` (interface defaults are
 *   empty/false). Version/restore UI is omitted.
 * - No per-skill update source stored anywhere: no "check updates" button.
 * - No auto-learned flag, trial/promote API, or import-request API in
 *   SkillsRegistry. Auto-learned rows appear only when the host supplies
 *   core `PersonalSkill`-derived rows via [SkillsRoot]'s `autoLearned`;
 *   promotion only via the `onPromoteTrial` callback when supplied.
 * - `SkillImport.prepare` needs a core `PersonalSkills` store + builtin/tool
 *   name sets; the importer validates with `SkillMeta.of` instead and saves
 *   through `SkillsRegistry.add` (see SkillImportScreen.kt).
 */

/** One auto-learned (core `PersonalSkill`) row, as supplied by the host. */
data class AutoLearnedSkillUi(
    val name: String,
    val description: String = "",
    /** True when core marks it trial (`SkillStatus.trial`). */
    val trial: Boolean = false,
    val markdown: String = "",
)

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

/** Honest note shown wherever full-text editing would need a body store. */
const val NO_BODY_STORE_NOTE =
    "The skills store keeps each skill's name and description only — it has no place for the full text yet, " +
        "so editing here updates the description (the skill goes back to pending review). Full-text editing " +
        "needs a body store in SkillsRegistry."

/** Markdown for a registry entry: a supplied auto-learned body if present, else a generated header. */
fun skillMarkdownOf(entry: SkillEntry, autoLearned: List<AutoLearnedSkillUi>): String {
    autoLearned.firstOrNull { it.name.equals(entry.name, ignoreCase = true) }?.markdown
        ?.takeIf { it.isNotBlank() }?.let { return it }
    return buildString {
        appendLine("---")
        appendLine("name: ${entry.name}")
        if (entry.description.isNotBlank()) appendLine("description: ${entry.description}")
        appendLine("---")
        appendLine()
        appendLine(entry.description.ifBlank { "(No description recorded for this skill.)" })
    }.trimEnd()
}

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
            value = value, onValueChange = onChange, singleLine = singleLine,
            textStyle = ShiinaType.Body.copy(color = c.ink),
            modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp)
                .clip(RoundedCornerShape(10.dp)).background(c.fill)
                .padding(horizontal = 10.dp, vertical = 10.dp),
        )
    }
}

/**
 * Mount contract (agent 1): replace the `Feature.SKILLS` branch in
 * `FeaturePage` with `SkillsRoot(onBack)` (keeping the default `null`
 * callbacks until chat supplies `onDraftFromChat`).
 *
 * @param onDraftFromChat when non-null, "Write this down" invokes it with the
 *   current conversation's last user instruction (chat access is agent 1's).
 *   When null the button is disabled with an honest reason.
 * @param autoLearned core auto-learned skills supplied by the host; default
 *   empty shows the honest empty section (no app `PersonalSkills` store yet).
 * @param onPromoteTrial trial→regular action, only via this callback.
 */
@Composable
fun SkillsRoot(
    onBack: () -> Unit,
    onDraftFromChat: ((String) -> Unit)? = null,
    autoLearned: List<AutoLearnedSkillUi> = emptyList(),
    onPromoteTrial: ((String) -> Unit)? = null,
    onOpenImport: (() -> Unit)? = null,
    onOpenTeach: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    var skills by remember { mutableStateOf(SkillsRegistry.load(context)) }
    var selected by remember { mutableStateOf<SkillEntry?>(null) }
    var editing by remember { mutableStateOf<SkillEntry?>(null) }
    var checked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var adding by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newDescription by remember { mutableStateOf("") }
    var note by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<SkillEntry?>(null) }
    var showImport by remember { mutableStateOf(false) }
    var showTeach by remember { mutableStateOf(false) }

    fun refresh() { skills = SkillsRegistry.load(context) }
    fun bodyOf(entry: SkillEntry): String = skillMarkdownOf(entry, autoLearned)

    if (showImport) {
        SkillImportRoot(onBack = { showImport = false; refresh() }, onSaved = { showImport = false; refresh() })
        return
    }
    if (showTeach) {
        TeachRoot(onBack = { showTeach = false }, onSaved = { showTeach = false; refresh() })
        return
    }

    PlainPage(title = "Skills", onBack = onBack) {
        GroupLabel("Device skills · ${skills.size}")
        GroupCard {
            if (skills.isEmpty()) {
                ListRow("No skills yet", subtitle = "Import or write one below", chevron = false, first = true)
            }
            skills.forEachIndexed { idx, s ->
                val isChecked = s.name in checked
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth()
                            .clickable { selected = s }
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
                val entries = skills.filter { it.name in checked }.map { it.name to bodyOf(it) }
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
        GroupLabel("Learned automatically")
        AutoLearnedSection(
            items = autoLearned,
            onDraftFromChat = onDraftFromChat,
            onPromoteTrial = onPromoteTrial,
            onOpen = { name ->
                autoLearned.firstOrNull { it.name == name }?.let {
                    selected = SkillEntry(it.name, it.description, enabled = true, pendingReview = it.trial)
                }
            },
        )

        Spacer(Modifier.height(12.dp))
        ShiinaButton("Import a skill", { if (onOpenImport != null) onOpenImport() else showImport = true }, large = false)
        Spacer(Modifier.height(8.dp))
        ShiinaButton("Write instructions (Teach)", { if (onOpenTeach != null) onOpenTeach() else showTeach = true }, large = false)
        Spacer(Modifier.height(8.dp))
        if (adding) {
            GroupCard {
                SkillTextField("Skill name", newName) { newName = it }
                SkillTextField("What it does (description)", newDescription) { newDescription = it }
            }
            Spacer(Modifier.height(8.dp))
            ShiinaButton("Add skill", {
                if (newName.isNotBlank()) {
                    SkillsRegistry.add(context, newName.trim(), newDescription.trim())
                    newName = ""; newDescription = ""; adding = false; refresh()
                }
            }, large = false)
        } else {
            ShiinaButton("Add skill", { adding = true }, large = false)
        }

        if (note != null) {
            Text(
                note!!, style = ShiinaType.Caption, color = colors.warn,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        FooterNote(
            "Skills are stored on this device. There is no per-skill update check: the store records no " +
                "update source for any skill, so nothing is checked."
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
                val preview = buildString {
                    val (_, body) = FrontMatter.parse(skillMarkdownOf(entry, emptyList()))
                    appendLine("---")
                    appendLine("name: ${entry.name}")
                    if (description.isNotBlank()) appendLine("description: $description")
                    appendLine("---")
                    appendLine()
                    append(body)
                }.trimEnd()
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
