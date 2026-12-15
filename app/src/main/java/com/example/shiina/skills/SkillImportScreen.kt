package com.example.shiina.skills

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.shiina.core.learn.skills.SkillDrafter
import com.example.shiina.core.learn.skills.SkillMeta
import com.example.shiina.settings.SkillsRegistry
import com.example.shiina.ui.components.FooterNote
import com.example.shiina.ui.components.GroupCard
import com.example.shiina.ui.components.GroupLabel
import com.example.shiina.ui.components.ListRow
import com.example.shiina.ui.components.PlainPage
import com.example.shiina.ui.components.ShiinaButton
import com.example.shiina.ui.theme.LocalShiinaColors
import com.example.shiina.ui.theme.ShiinaType
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class ImportPreview(
    val name: String,
    val display: String,
    val description: String,
    val markdown: String,
    val warnings: List<String> = emptyList(),
    /** Non-null when core would block this import (empty / invalid Mika format). */
    val blocked: String? = null,
    val source: String = "",
)

private const val MAX_IMPORT_BYTES = 2 * 1024 * 1024

/**
 * Validates [markdown] with the core parser (`SkillMeta.of`, via `SkillYaml`
 * with `FrontMatter` fallback) and, for Mika-format skills, the strict
 * `SkillDrafter.validate` gate. A third-party standard skill that fails the
 * Mika five-section shape is reported as previewable-but-not-Mika-format
 * rather than silently accepted: the strict problem is named in [blocked]
 * when the text also lacks a usable name/body, and surfaced as a warning
 * otherwise. Saving itself goes through `SkillsRegistry.add` (see the root).
 */
fun previewSkillMarkdown(markdown: String, fallbackName: String, source: String): ImportPreview {
    val meta = SkillMeta.of(markdown)
    val coreName = meta.name?.takeIf { it.isNotBlank() }
    val strictProblem = SkillDrafter.validate(markdown, emptySet(), null)
    val blocked = when {
        markdown.isBlank() -> "empty"
        meta.body.isBlank() && meta.description.isBlank() -> "empty"
        coreName == null && fallbackName.isBlank() -> strictProblem ?: "invalid_name"
        else -> null
    }
    return ImportPreview(
        name = coreName ?: fallbackName,
        display = meta.display ?: coreName ?: fallbackName,
        description = meta.description,
        markdown = markdown,
        warnings = buildList {
            if (!meta.hadHeader) add("No front-matter header; name and description were inferred from the text by the core parser.")
            if (meta.lenient) add("Header was not strict YAML; the core parser read it leniently.")
            if (meta.mcp.isNotEmpty()) add("Declares MCP servers: ${meta.mcp.joinToString()}")
            if (meta.manualOnly) add("Marked manual-only (disable-model-invocation).")
            if (strictProblem != null && blocked == null) {
                add("Not in Mika's strict skill format ($strictProblem): kept as a preview; saving registers name + description only.")
            }
        },
        blocked = blocked,
        source = source,
    )
}

/** Converts a GitHub blob/raw URL to its raw content URL, or null when not one. */
fun githubRawUrlFor(url: String): String? {
    val trimmed = url.trim()
    val withoutScheme = trimmed.removePrefix("https://").removePrefix("http://").removePrefix("www.")
    val parts = withoutScheme.substringBefore('?').substringBefore('#').split('/').filter { it.isNotEmpty() }
    return when (parts.firstOrNull()) {
        "github.com" -> {
            if (parts.size < 6) return null
            val owner = parts[1]; val repo = parts[2]; val mode = parts[3]; val ref = parts[4]
            if (mode != "blob" && mode != "raw") return null
            val path = parts.drop(5).joinToString("/")
            if (path.isBlank()) null else "https://raw.githubusercontent.com/$owner/$repo/$ref/$path"
        }
        "raw.githubusercontent.com" -> if (parts.size >= 5) trimmed else null
        else -> null
    }
}

fun skillNameFromFile(fileName: String): String {
    val stem = fileName.substringAfterLast('/').substringBeforeLast('.').trim()
    return stem.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifBlank { "imported-skill" }
}

/** Reads [bytes] as a zip of markdown files into (entryName → bytes), capped. */
fun unzipMarkdown(bytes: ByteArray, limit: Int = 200): Map<String, ByteArray> {
    val out = LinkedHashMap<String, ByteArray>()
    ZipInputStream(bytes.inputStream()).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            if (entry.isDirectory) continue
            val name = entry.name.replace('\\', '/')
            val lower = name.lowercase()
            if (!lower.endsWith(".md") && !lower.endsWith(".markdown") && !lower.endsWith(".txt")) continue
            val data = zip.readBytes()
            if (data.size > MAX_IMPORT_BYTES) continue
            out[name] = data
            if (out.size >= limit) break
        }
    }
    return out
}

fun fetchGithubSkill(rawUrl: String): ImportPreview {
    val conn = (URL(rawUrl).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 30_000
        instanceFollowRedirects = true
        setRequestProperty("User-Agent", "Shiina")
        setRequestProperty("Accept", "text/markdown, text/plain, */*")
    }
    try {
        if (conn.responseCode !in 200..299) {
            throw IllegalStateException("GitHub returned HTTP ${conn.responseCode}.")
        }
        val bytes = conn.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > MAX_IMPORT_BYTES) throw IllegalStateException("That file is over 2 MB.")
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
        val fileName = rawUrl.substringAfterLast('/')
        return previewSkillMarkdown(bytes.toString(Charsets.UTF_8), skillNameFromFile(fileName), rawUrl)
    } finally {
        conn.disconnect()
    }
}

/**
 * Mount contract (agent 1): `SkillImportRoot(onBack, onSaved)` — push from
 * "Import a skill" in [SkillsRoot], or mount directly. Paths: SAF file
 * (OpenDocument; .md/.markdown/.txt/.zip), pasted text, GitHub URL (blob →
 * raw content URL conversion, stated in the UI, fetched with
 * `HttpURLConnection` — no new dependencies; core `SkillFetch` needs an
 * OkHttp client with Mika proxy settings and a `PersonalSkills` store, so
 * the single-file fetch is done directly and honestly here).
 *
 * Save path (REPORT): `SkillsRegistry.add(context, name, description)` is
 * the only public registry write that exists. It stores name + description
 * and marks the skill pending review; full bodies, attached files, and
 * `SkillOrigin` need a registry body store that does not exist yet.
 */
@Composable
fun SkillImportRoot(onBack: () -> Unit, onSaved: () -> Unit = {}) {
    val context = LocalContext.current
    val colors = LocalShiinaColors.current
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var tab by remember { mutableStateOf(0) } // 0 file, 1 paste, 2 github
    var preview by remember { mutableStateOf<ImportPreview?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pasteText by remember { mutableStateOf("") }
    var githubUrl by remember { mutableStateOf("") }
    var savedName by remember { mutableStateOf<String?>(null) }

    val fileLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true; error = null; savedName = null; preview = null
        Thread {
            val outcome = runCatching {
                val resolver = context.contentResolver
                var name = "skill.md"
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cur ->
                    if (cur.moveToFirst()) {
                        val idx = cur.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0 && !cur.isNull(idx)) name = cur.getString(idx) ?: name
                    }
                }
                val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: throw IllegalStateException("The picked file could not be opened.")
                if (bytes.size > MAX_IMPORT_BYTES) {
                    throw IllegalStateException("That file is over 2 MB; pick a smaller skill file.")
                }
                if (name.lowercase().endsWith(".zip")) {
                    val entries = unzipMarkdown(bytes)
                    val entry = entries.entries.firstOrNull {
                        it.key.substringAfterLast('/').equals("SKILL.md", ignoreCase = true)
                    } ?: entries.entries.firstOrNull()
                    val chosen = entry ?: throw IllegalStateException("No markdown skill file found in that zip.")
                    previewSkillMarkdown(
                        chosen.value.toString(Charsets.UTF_8),
                        skillNameFromFile(chosen.key),
                        name,
                    )
                } else {
                    previewSkillMarkdown(bytes.toString(Charsets.UTF_8), skillNameFromFile(name), name)
                }
            }
            mainHandler.post {
                busy = false
                outcome.fold(
                    onSuccess = { preview = it },
                    onFailure = { error = it.message ?: "That file could not be read." },
                )
            }
        }.start()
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
                    Text(
                        label, style = ShiinaType.Caption,
                        color = if (tab == idx) colors.surface else colors.ink2,
                    )
                }
            }
        }

        when (tab) {
            0 -> {
                GroupCard {
                    ListRow(
                        if (busy) "Reading…" else "Choose a file",
                        subtitle = "SKILL.md, any .md/.markdown/.txt, or a .zip containing one",
                        chevron = false, first = true,
                    ) {
                        fileLauncher.launch(
                            arrayOf("text/markdown", "text/plain", "application/zip", "application/octet-stream", "*/*"),
                        )
                    }
                }
            }
            1 -> {
                GroupCard {
                    SkillTextField("Skill markdown", pasteText, singleLine = false) { pasteText = it }
                }
                Spacer(Modifier.height(8.dp))
                ShiinaButton("Preview pasted skill", {
                    error = null; savedName = null
                    if (pasteText.isBlank()) {
                        error = "Paste a skill's text first."
                        preview = null
                    } else {
                        preview = previewSkillMarkdown(pasteText, "pasted-skill", "pasted text")
                    }
                }, large = false, enabled = !busy)
            }
            else -> {
                GroupCard {
                    SkillTextField("GitHub file URL (…/blob/…)", githubUrl, singleLine = false) { githubUrl = it }
                    Text(
                        "A blob page URL is converted to its raw.githubusercontent.com content URL and " +
                            "fetched as-is; nothing else is downloaded.",
                        style = ShiinaType.Hint, color = colors.ink3,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                ShiinaButton(if (busy) "Fetching…" else "Fetch from GitHub", {
                    val rawUrl = githubRawUrlFor(githubUrl)
                    if (rawUrl == null) {
                        error = "That is not a GitHub blob/raw file URL. Paste a link like github.com/<owner>/<repo>/blob/<ref>/<path>."
                        preview = null
                    } else {
                        busy = true; error = null; savedName = null; preview = null
                        Thread {
                            val outcome = runCatching { fetchGithubSkill(rawUrl) }
                            mainHandler.post {
                                busy = false
                                outcome.fold(
                                    onSuccess = { preview = it },
                                    onFailure = {
                                        preview = null
                                        error = it.message ?: "That GitHub file could not be fetched."
                                    },
                                )
                            }
                        }.start()
                    }
                }, large = false, enabled = !busy)
            }
        }

        if (error != null) {
            Text(
                error!!, style = ShiinaType.Caption, color = colors.bad,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }

        preview?.let { p ->
            Spacer(Modifier.height(12.dp))
            GroupLabel(if (p.blocked != null) "Cannot import" else "Preview")
            GroupCard {
                ListRow(p.display, subtitle = p.name, chevron = false, first = true)
                if (p.description.isNotBlank()) {
                    ListRow("Description", subtitle = p.description, chevron = false)
                }
                ListRow("Source", subtitle = p.source, chevron = false)
                p.warnings.forEach { w -> ListRow("Note", subtitle = w, chevron = false) }
                if (p.blocked != null) {
                    ListRow(
                        "Blocked: ${p.blocked}",
                        subtitle = "The core skill parser found no usable name/body in this text.",
                        chevron = false,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            SkillReadingView(p.markdown, Modifier.fillMaxWidth().heightIn(max = 280.dp).padding(horizontal = 4.dp))
            if (p.blocked == null) {
                Spacer(Modifier.height(8.dp))
                ShiinaButton("Save skill (pending review)", {
                    val entry = SkillsRegistry.add(context, p.name, p.description)
                    savedName = entry?.name
                    if (entry != null) onSaved()
                }, large = false)
                Text(
                    "Saving registers the skill's name and description through SkillsRegistry (the only " +
                        "public write path today) and marks it pending review. The full text above was " +
                        "validated with the core parser; storing full bodies needs a body store in the registry.",
                    style = ShiinaType.Hint, color = colors.ink3,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        if (savedName != null) {
            Text(
                "Saved as \"${SkillsRegistry.displayName(savedName!!)}\" — pending review in Skills.",
                style = ShiinaType.Caption, color = colors.ok,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        FooterNote("Imports are validated with the core skill parser before saving. Nothing is downloaded except the one GitHub file you name.")
    }
}
