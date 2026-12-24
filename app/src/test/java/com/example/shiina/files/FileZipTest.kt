package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * IMP-172: zip compress/inspect/extract round trip, zip-slip refusal, and
 * atomic text save - pure java.io, no Android APIs.
 */
class FileZipTest {

    private fun tempDir(): File = Files.createTempDirectory("filezip-test").toFile()

    @Test
    fun compressTwoFilesExtractsIntact() {
        val dir = tempDir()
        val a = File(dir, "a.txt").apply { writeText("alpha") }
        val b = File(dir, "b.txt").apply { writeText("bravo") }
        val zip = FileZip.compressToZip(listOf(a, b), dir)
        assertTrue(zip.isFile)
        assertTrue(zip.name.endsWith(".zip"))
        val entries = FileZip.inspectZip(zip).map { it.first }
        assertEquals(listOf("a.txt", "b.txt"), entries)
        val out = File(dir, "out")
        val written = FileZip.extractZip(zip, out)
        assertEquals(2, written)
        assertEquals("alpha", File(out, "a.txt").readText())
        assertEquals("bravo", File(out, "b.txt").readText())
    }

    @Test
    fun singleFileKeepsBaseNameAndExistsNeverOverwrites() {
        val dir = tempDir()
        val a = File(dir, "note.txt").apply { writeText("one") }
        val first = FileZip.compressToZip(listOf(a), dir)
        assertEquals("note.zip", first.name)
        val second = FileZip.compressToZip(listOf(a), dir)
        assertEquals("note-2.zip", second.name)
        assertTrue(first.isFile)
        assertTrue(second.isFile)
    }

    @Test
    fun slippingEntriesAreSkippedNotWritten() {
        val dir = tempDir()
        val zip = File(dir, "evil.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("../escape.txt"))
            out.write("escaped".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("ok.txt"))
            out.write("fine".toByteArray())
            out.closeEntry()
        }
        val dest = File(dir, "dest")
        val written = FileZip.extractZip(zip, dest)
        assertEquals(1, written)
        assertEquals("fine", File(dest, "ok.txt").readText())
        assertFalse(File(dir, "escape.txt").exists())
    }

    @Test
    fun atomicSavePersistsAndLeavesNoTemp() {
        val dir = tempDir()
        val f = File(dir, "edit.txt").apply { writeText("before") }
        assertTrue(FileZip.saveTextAtomically(f, "after"))
        assertEquals("after", f.readText())
        assertFalse(File(dir, "edit.txt.tmp").exists())
    }

    @Test
    fun classificationHelpers() {
        assertTrue(FileZip.isZipName("a/b.ZIP"))
        assertFalse(FileZip.isZipName("a.txt"))
        assertTrue(FileZip.isEditableTextName("main.kt"))
        assertTrue(FileZip.isEditableTextName("notes.TXT"))
        assertFalse(FileZip.isEditableTextName("photo.png"))
        assertFalse(FileZip.isEditableTextName("archive.zip"))
    }

    @Test
    fun directoryCompressAndDupeEntryNaming() {
        val dir = tempDir()
        val folder = File(dir, "sub").apply { mkdirs() }
        File(folder, "inner.txt").writeText("inner")
        val dupeA = File(dir, "a.txt").apply { writeText("one") }
        val dupeB = File(dir, "a.txt").apply { writeText("two") }
        val zip = FileZip.compressToZip(listOf(folder, dupeA, dupeB), dir)
        val names = FileZip.inspectZip(zip).map { it.first }
        assertEquals(listOf("sub/inner.txt", "a.txt", "a-2.txt"), names)
        val out = File(dir, "out")
        FileZip.extractZip(zip, out)
        assertEquals("inner", File(out, "sub/inner.txt").readText())
        assertEquals("two", File(out, "a-2.txt").readText())
    }

    @Test
    fun destinationAndChildFolderHelpers() {
        val dir = tempDir()
        val other = File(dir, "other").apply { mkdirs() }
        val zip = File(dir, "pack.zip")
        val folders = FileZip.destinationFolders(zip, listOf(File(other, "x.txt")), other)
        // zip's parent is [dir]; x.txt's parent and the downloads dir are both [other].
        assertEquals(listOf(dir, other), folders)
        assertEquals(File(dir, "nested"), FileZip.childFolder(dir, "nested"))
        assertEquals(null, FileZip.childFolder(dir, ".."))
        assertEquals(null, FileZip.childFolder(dir, ""))
        assertEquals("nested", FileZip.childFolder(dir, "a/b/nested")?.name)
        File(dir, "pack").mkdirs()
        assertEquals("pack-2", FileZip.defaultExtractDir(zip).name)
        assertEquals(dir.name, FileZip.folderLabel(dir))
    }

    @Test
    fun extractReportsSkippedAndBytes() {
        val dir = tempDir()
        val zip = File(dir, "evil.zip")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("ok.txt"))
            out.write("fine".toByteArray())
            out.closeEntry()
            out.putNextEntry(ZipEntry("../escape.txt"))
            out.write("no".toByteArray())
            out.closeEntry()
        }
        val progress = mutableListOf<FileZip.ZipProgress>()
        val result = FileZip.extractZipDetailed(zip, File(dir, "dest")) { progress += it }
        assertEquals(1, result.files)
        assertEquals(1, result.skipped)
        assertEquals(4L, result.bytes)
        assertEquals(1, progress.size)
        assertEquals("ok.txt", progress.single().name)
        assertFalse(File(dir, "escape.txt").exists())
    }
}
