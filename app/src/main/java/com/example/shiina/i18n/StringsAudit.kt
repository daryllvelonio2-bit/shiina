package com.example.shiina.i18n

import java.io.File

/**
 * P232 strings audit (groundwork): counts hardcoded `Text("A…")` literals per
 * Kotlin file so the strings.xml migration can be planned file by file.
 * Reports only; migrates nothing. Same grep shape as the baseline audit:
 * `Text\(\s*"[A-Z]`.
 */
object StringsAudit {

    data class FileReport(val path: String, val hardcodedCount: Int) {
        val fileName: String get() = path.substringAfterLast('/')
    }

    private val HARDCODED_TEXT = Regex("""Text\(\s*"[A-Z]""")

    fun audit(sourceRoot: File): List<FileReport> {
        if (!sourceRoot.isDirectory) return emptyList()
        val reports = mutableListOf<FileReport>()
        fun walk(dir: File, prefix: String) {
            val children = dir.listFiles()?.sortedBy { it.name } ?: return
            for (child in children) {
                if (child.name == "build") continue
                val rel = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                when {
                    child.isDirectory -> walk(child, rel)
                    child.isFile && child.name.endsWith(".kt") -> {
                        val count = runCatching { child.readText() }
                            .getOrNull()?.let { HARDCODED_TEXT.findAll(it).count() } ?: 0
                        if (count > 0) reports += FileReport(rel, count)
                    }
                }
            }
        }
        walk(sourceRoot, "")
        return reports.sortedWith(
            compareByDescending<FileReport> { it.hardcodedCount }.thenBy { it.path },
        )
    }

    fun totalCount(reports: List<FileReport>): Int = reports.sumOf { it.hardcodedCount }

    fun summary(reports: List<FileReport>, resStringCount: Int): String =
        "${reports.size} files / ${totalCount(reports)} hardcoded Text literals " +
            "(strings.xml holds $resStringCount resource string(s))"

    /** Counts `<string ` entries in a strings.xml file. Pure enough for diagnostics. */
    fun resStringCount(stringsXml: File): Int = runCatching {
        if (!stringsXml.isFile) 0 else Regex("""<string\s""").findAll(stringsXml.readText()).count()
    }.getOrDefault(0)
}
