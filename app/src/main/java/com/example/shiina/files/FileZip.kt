package com.example.shiina.files

import com.example.shiina.core.workspace.AtomicFiles
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * IMP-172 built-in zip for the Files library and viewer: create an archive
 * from the multi-select, inspect and extract a zip in place, and save text
 * edits atomically. Pure java.io and java.util.zip only, so the round trip
 * is JVM-testable without Android APIs.
 *
 * Extraction is zip-slip safe: every entry target is canonical-checked
 * under the destination directory and escaping entries are skipped, never
 * written. Entry count and total inflated bytes are capped so a hostile
 * archive cannot fill the disk (same spirit as the backup engine caps).
 * Saving text goes through [AtomicFiles]: temp file beside the target,
 * fsynced, then moved onto it, so a crash mid-save never leaves a torn file.
 */
object FileZip {

    const val MAX_ENTRIES = 2_000
    const val MAX_TOTAL_BYTES = 1L * 1024 * 1024 * 1024
    const val MAX_ENTRY_BYTES = 512L * 1024 * 1024

    private val EDITABLE_EXTS = setOf(
        "txt", "log", "json", "csv", "xml", "yaml", "yml", "toml", "ini", "cfg", "conf",
        "kt", "kts", "java", "py", "js", "mjs", "ts", "tsx", "sh", "bash", "sql", "css",
        "md", "markdown", "html", "htm", "properties", "text",
    )

    /** True when [name] names a zip archive (extension check, case-insensitive). */
    fun isZipName(name: String): Boolean = name.substringAfterLast('.', "").lowercase() == "zip"

    fun isZipFile(file: File): Boolean = isZipName(file.name)

    /** True when a text or code file with this name may be edited in the viewer. */
    fun isEditableTextName(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in EDITABLE_EXTS

    /** Entry names (and uncompressed sizes) of [zip], capped at [MAX_ENTRIES]; directories included as listed. */
    fun inspectZip(zip: File): List<Pair<String, Long>> {
        val out = mutableListOf<Pair<String, Long>>()
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { input ->
            var entry = input.nextEntry
            while (entry != null && out.size < MAX_ENTRIES) {
                out += entry.name to entry.size.coerceAtLeast(0L)
                entry = input.nextEntry
            }
        }
        return out
    }

    /**
     * Compresses [sources] (files, or directories walked recursively) into a
     * new zip in [destDir]: a single file keeps its base name, anything else
     * becomes archive-N.zip, and an existing target gets a numeric suffix.
     * Duplicate entry names are de-duplicated with a numeric suffix so no
     * file is silently dropped. Returns the created archive; throws on IO
     * failure and removes the partial archive first.
     */
    fun compressToZip(sources: List<File>, destDir: File): File {
        val existing = sources.filter { it.isFile || it.isDirectory }
        require(existing.isNotEmpty()) { "nothing to compress" }
        destDir.mkdirs()
        val base = if (existing.size == 1 && existing.first().isFile) {
            existing.first().name.substringBeforeLast('.', existing.first().name)
        } else {
            "archive-${existing.size}"
        }.ifBlank { "archive" }
        val target = uniqueZipFile(destDir, "$base.zip")
        val tmp = File(destDir, target.name + ".tmp")
        try {
            ZipOutputStream(BufferedOutputStream(FileOutputStream(tmp))).use { zip ->
                val usedNames = mutableSetOf<String>()
                fun putFile(file: File, entryName: String) {
                    val unique = uniqueEntryName(entryName, usedNames)
                    zip.putNextEntry(ZipEntry(unique))
                    BufferedInputStream(FileInputStream(file)).use { it.copyTo(zip) }
                    zip.closeEntry()
                }
                existing.forEach { src ->
                    if (src.isDirectory) {
                        src.walkTopDown().filter { it.isFile }.forEach { f ->
                            val rel = f.toRelativeString(src).replace(File.separatorChar, '/')
                            putFile(f, "${src.name}/$rel")
                        }
                    } else {
                        putFile(src, src.name)
                    }
                }
            }
            if (!tmp.renameTo(target)) {
                tmp.copyTo(target, overwrite = true)
                tmp.delete()
            }
            return target
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    /**
     * Extracts [zip] into [destDir] (created when missing). Entries whose
     * canonical target escapes [destDir] are skipped. Returns the number of
     * files written. Throws on IO failure or when a cap is exceeded.
     */
    fun extractZip(zip: File, destDir: File): Int {
        destDir.mkdirs()
        val root = destDir.canonicalFile
        var files = 0
        var totalBytes = 0L
        ZipInputStream(BufferedInputStream(FileInputStream(zip))).use { input ->
            var entry = input.nextEntry
            var count = 0
            while (entry != null) {
                if (++count > MAX_ENTRIES) throw IllegalStateException("archive has too many entries (max $MAX_ENTRIES)")
                val name = entry.name.replace('\\', '/')
                val target = File(root, name).canonicalFile
                val inside = target.path == root.path || target.path.startsWith(root.path + File.separator)
                if (inside && !name.endsWith("/")) {
                    target.parentFile?.mkdirs()
                    var entryBytes = 0L
                    BufferedOutputStream(FileOutputStream(target)).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            entryBytes += n
                            totalBytes += n
                            if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_TOTAL_BYTES) {
                                throw IllegalStateException("archive inflates beyond the size limit")
                            }
                            out.write(buf, 0, n)
                        }
                    }
                    files++
                } else if (inside) {
                    target.mkdirs()
                }
                // Escaping entries are skipped: they are never written anywhere.
                entry = input.nextEntry
            }
        }
        return files
    }

    /**
     * Saves [text] (UTF-8) onto [file] atomically: temp beside the target,
     * fsync, move over. Returns false when the move could not land (temp is
     * cleaned up) instead of pretending the edit persisted.
     */
    fun saveTextAtomically(file: File, text: String): Boolean {
        val ok = AtomicFiles.write(
            file, text, durable = true,
            move = AtomicFiles.Move.AtomicThenRename,
            fallback = AtomicFiles.Fallback.DeleteAndRetry,
        )
        if (!ok) AtomicFiles.tempFor(file).delete()
        return ok
    }

    private fun uniqueZipFile(dir: File, name: String): File {
        var candidate = File(dir, name)
        var n = 1
        val stem = name.removeSuffix(".zip")
        while (candidate.exists()) {
            candidate = File(dir, "$stem-${++n}.zip")
        }
        return candidate
    }

    private fun uniqueEntryName(name: String, used: MutableSet<String>): String {
        if (used.add(name)) return name
        val dirPart = name.substringBeforeLast('/', "")
        val leaf = name.substringAfterLast('/')
        val stem = leaf.substringBeforeLast('.', leaf)
        val ext = leaf.substringAfterLast('.', "").let { if (it.isEmpty() || it == leaf) "" else ".$it" }
        var n = 1
        while (true) {
            val candidate = (if (dirPart.isEmpty()) "" else "$dirPart/") + "$stem-${++n}$ext"
            if (used.add(candidate)) return candidate
        }
    }
}
