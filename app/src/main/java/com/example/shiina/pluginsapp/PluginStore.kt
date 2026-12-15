package com.example.shiina.pluginsapp

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream

/**
 * P206–P210: one real plugin directory under filesDir/plugins/.
 *
 * [dirName] is the on-disk directory name (the registry key — enable/pause and
 * delete act on it). Manifest fields are read verbatim from manifest.json with
 * org.json when present; [hasManifest] distinguishes "no manifest" from a
 * manifest with blank fields. Scripts in [entry] are stored as files only —
 * nothing in this package executes them (see PluginRegistryRoot's report note:
 * core `ScriptRunner` has no app implementation, and TaskTools only registers
 * plugin tools when its `pluginScriptRunner` parameter is non-null).
 */
data class PluginEntry(
    val dirName: String,
    val dir: File,
    val name: String,
    val version: String,
    val description: String,
    val entry: String,
    val hasManifest: Boolean,
    val manifestRaw: String? = null,
    val fileCount: Int = 0,
)

/** filesDir/plugins/ui-prefs.json — enable/pause per plugin dir name. */
object PluginPrefs {
    private const val FILE = "ui-prefs.json"

    fun file(context: Context): File = File(File(context.filesDir, "plugins"), FILE)

    fun loadEnabled(context: Context): Map<String, Boolean> {
        val f = file(context)
        if (!f.isFile) return emptyMap()
        return runCatching {
            val o = JSONObject(f.readText())
            val out = linkedMapOf<String, Boolean>()
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = o.optBoolean(k, true)
            }
            out
        }.getOrDefault(emptyMap())
    }

    fun setEnabled(context: Context, dirName: String, enabled: Boolean): Boolean = runCatching {
        val current = loadEnabled(context).toMutableMap()
        current[dirName] = enabled
        val f = file(context)
        f.parentFile?.mkdirs()
        val o = JSONObject()
        current.forEach { (k, v) -> o.put(k, v) }
        f.writeText(o.toString())
        true
    }.getOrDefault(false)

    /** Default is enabled (absent key = on), matching "enable/pause" as an opt-out. */
    fun isEnabled(prefs: Map<String, Boolean>, dirName: String): Boolean = prefs[dirName] ?: true
}

object PluginStore {
    fun pluginsDir(context: Context): File = File(context.filesDir, "plugins").apply { mkdirs() }

    /** Real subdirs only, sorted by directory name. Files at the root are ignored. */
    fun scan(context: Context): List<PluginEntry> {
        val root = pluginsDir(context)
        val dirs = root.listFiles()?.filter { it.isDirectory } ?: return emptyList()
        return dirs.sortedBy { it.name }.map { dir -> entryFor(dir) }
    }

    fun entryFor(dir: File): PluginEntry {
        val manifest = File(dir, "manifest.json")
        var name = dir.name
        var version = ""
        var description = ""
        var entry = ""
        var raw: String? = null
        if (manifest.isFile) {
            raw = runCatching { manifest.readText() }.getOrNull()
            if (raw != null) {
                runCatching {
                    val o = JSONObject(raw)
                    name = o.optString("name").ifBlank { dir.name }
                    version = o.optString("version")
                    description = o.optString("description")
                    entry = o.optString("entry")
                }
            }
        }
        val count = dir.walkTopDown().count { it.isFile }
        return PluginEntry(
            dirName = dir.name,
            dir = dir,
            name = name,
            version = version,
            description = description,
            entry = entry,
            hasManifest = manifest.isFile,
            manifestRaw = raw,
            fileCount = count,
        )
    }

    /** Deletes the plugin directory recursively. Refuses the registry root itself. */
    fun delete(context: Context, dirName: String): Boolean {
        val root = pluginsDir(context)
        val target = File(root, dirName)
        val canonicalRoot = root.canonicalPath
        val canonicalTarget = target.canonicalPath
        if (canonicalTarget == canonicalRoot || !canonicalTarget.startsWith("$canonicalRoot${File.separator}")) {
            return false
        }
        return runCatching { target.deleteRecursively() }.getOrDefault(false)
    }

    /**
     * Copies a SAF tree into filesDir/plugins/<rootName>/ recursively using
     * DocumentsContract (androidx.documentfile is not on the classpath — same
     * constraint DeviceFileBrowser documents). Returns the copied entry or null.
     * Every copied file is a real file copy; nothing is executed.
     */
    fun importTree(context: Context, treeUri: Uri): PluginEntry? = runCatching {
        val rootName = com.example.shiina.files.TreeBrowser.rootName(context, treeUri)
            .substringAfterLast('/').ifBlank { "plugin" }
        val dest = File(pluginsDir(context), safeDirName(rootName))
        copyTree(context, treeUri, dest, depth = 0)
        if (dest.isDirectory) entryFor(dest) else null
    }.getOrNull()

    /**
     * Imports a .zip picked via SAF: entries are written under
     * filesDir/plugins/<zipBaseName>/ with zip-slip guards (canonical path must
     * stay inside the destination). If the zip has a single top-level folder,
     * its contents land directly in the plugin dir.
     */
    fun importZip(context: Context, uri: Uri): PluginEntry? = runCatching {
        val display = com.example.shiina.files.TreeBrowser.rootName(context, uri)
        val base = display.substringAfterLast('/').removeSuffix(".zip").removeSuffix(".ZIP")
            .ifBlank { "plugin" }
        val dest = File(pluginsDir(context), safeDirName(base))
        dest.mkdirs()
        val destCanon = dest.canonicalPath
        val resolver = context.contentResolver
        resolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val outFile = File(dest, entry.name)
                    val outCanon = outFile.canonicalPath
                    check(outCanon == destCanon || outCanon.startsWith("$destCanon${File.separator}")) {
                        "zip entry escapes destination: ${entry.name}"
                    }
                    if (entry.isDirectory) {
                        outFile.mkdirs()
                    } else {
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().use { out -> zip.copyTo(out) }
                    }
                    zip.closeEntry()
                    entry = zip.nextEntry
                }
            }
        } ?: return null
        // Single-top-folder zips: unwrap one level so manifest.json sits at the root.
        val effective = unwrapSingleFolder(dest)
        if (effective.isDirectory) entryFor(effective) else null
    }.getOrNull()

    private fun unwrapSingleFolder(dest: File): File {
        val children = dest.listFiles()?.toList().orEmpty()
        val onlyDir = children.singleOrNull()
        if (onlyDir != null && onlyDir.isDirectory && !File(dest, "manifest.json").isFile) {
            val moved = onlyDir.listFiles()?.toList().orEmpty()
            moved.forEach { child ->
                val ok = runCatching { child.renameTo(File(dest, child.name)) }.getOrDefault(false)
                if (!ok && child.exists()) {
                    // renameTo refused (e.g. name collision): copy so the manifest still lands at the root.
                    runCatching {
                        if (child.isDirectory) child.copyRecursively(File(dest, child.name), overwrite = true)
                        else child.copyTo(File(dest, child.name), overwrite = true)
                    }
                }
            }
            runCatching { onlyDir.delete() }
        }
        return dest
    }

    private fun copyTree(context: Context, treeUri: Uri, dest: File, depth: Int) {
        if (depth > 12) return
        dest.mkdirs()
        val children = com.example.shiina.files.TreeBrowser.children(context, treeUri)
        val resolver = context.contentResolver
        for (child in children) {
            val safe = safeEntryName(child.name)
            if (child.isDirectory) {
                copyTree(context, child.uri, File(dest, safe), depth + 1)
            } else {
                val out = File(dest, safe)
                out.parentFile?.mkdirs()
                resolver.openInputStream(child.uri)?.use { input ->
                    out.outputStream().use { o -> input.copyTo(o) }
                }
            }
        }
    }

    internal fun safeDirName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.', '_').ifBlank { "plugin" }
        return cleaned.take(80)
    }

    internal fun safeEntryName(raw: String): String {
        val base = raw.substringAfterLast('/').substringAfterLast('\\')
        return base.ifBlank { "file" }
    }
}
