package com.example.shiina.exporting

import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * P222 — bundles rendered exports plus `manifest.json` into a zip written to
 * a caller-supplied [File] (java.util.zip only). Unavailable formats (PDF)
 * are skipped by [entriesFor] and refused by [writeSingleFile].
 */
object ExportPackage {

    const val MANIFEST_NAME = "manifest.json"

    /** Renders one entry per available [formats] entry (PDF filtered out). */
    fun entriesFor(
        messages: List<ExportMessage>,
        options: ExportOptions,
        formats: List<ExportFileFormat>,
        baseName: String = "conversation",
    ): List<Pair<String, ByteArray>> = formats
        .filter { it.available }
        .distinct()
        .map { format ->
            ExportDocumentBuilder.fileName(baseName, format) to
                ExportDocumentBuilder.bytes(format, messages, options)
        }

    fun manifestFor(
        messages: List<ExportMessage>,
        options: ExportOptions,
        entries: List<Pair<String, ByteArray>>,
        generatedAtEpochMs: Long = System.currentTimeMillis(),
    ): ExportManifest = buildExportManifest(
        messages = messages,
        options = options,
        files = entries.map { (name, bytes) ->
            ExportFileEntry(
                name = name,
                formatId = name.substringAfterLast('.', ""),
                sizeBytes = bytes.size.toLong(),
                sha256 = sha256Hex(bytes),
            )
        },
        generatedAtEpochMs = generatedAtEpochMs,
    )

    /** Writes all [formats] files + `manifest.json` into a zip at [target]; returns [target]. */
    fun writeZip(
        target: File,
        messages: List<ExportMessage>,
        options: ExportOptions,
        formats: List<ExportFileFormat>,
        baseName: String = "conversation",
        generatedAtEpochMs: Long = System.currentTimeMillis(),
    ): File {
        val entries = entriesFor(messages, options, formats, baseName)
        val manifestBytes = manifestFor(messages, options, entries, generatedAtEpochMs)
            .toJson().toByteArray(StandardCharsets.UTF_8)
        target.parentFile?.mkdirs()
        ZipOutputStream(FileOutputStream(target)).use { zip ->
            for ((name, bytes) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            zip.putNextEntry(ZipEntry(MANIFEST_NAME))
            zip.write(manifestBytes)
            zip.closeEntry()
        }
        return target
    }

    /** Writes exactly one rendered format to `dir/<baseName>.<ext>`; returns the real file. */
    fun writeSingleFile(
        dir: File,
        baseName: String,
        format: ExportFileFormat,
        messages: List<ExportMessage>,
        options: ExportOptions,
    ): File {
        require(format.available) { format.unavailableReason ?: ExportFileFormat.PDF_UNAVAILABLE_REASON }
        dir.mkdirs()
        val file = File(dir, ExportDocumentBuilder.fileName(baseName, format))
        file.writeBytes(ExportDocumentBuilder.bytes(format, messages, options))
        return file
    }
}
