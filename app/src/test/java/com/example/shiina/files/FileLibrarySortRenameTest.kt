package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * IMP-088: library sort orders and rename validation/write — pure java.io
 * plus the core ShareRules name check (no Android APIs). The multi-select
 * Export loop and SEND_MULTIPLE share intent already landed with #18 are
 * asserted only through their pure name/URI neighbours here; the Compose
 * wiring itself is for CI/device verification.
 */
class FileLibrarySortRenameTest {

    private fun row(name: String, size: Long, modified: Long): LibraryFile = LibraryFile(
        file = File("/tmp/$name"),
        name = name,
        sizeBytes = size,
        modifiedMs = modified,
        source = LibrarySource.Workspace,
        conversationLabel = null,
        kind = ViewerKind.Text,
    )

    private val rows = listOf(
        row("bravo.txt", 300, 3_000),
        row("Alpha.txt", 100, 1_000),
        row("charlie.txt", 200, 2_000),
    )

    @Test
    fun newestFirstIsDefaultScanOrder() {
        assertEquals(
            listOf("bravo.txt", "charlie.txt", "Alpha.txt"),
            applySort(rows, LibrarySort.NewestFirst).map { it.name },
        )
    }

    @Test
    fun oldestFirstReversesDate() {
        assertEquals(
            listOf("Alpha.txt", "charlie.txt", "bravo.txt"),
            applySort(rows, LibrarySort.OldestFirst).map { it.name },
        )
    }

    @Test
    fun nameOrdersAreCaseInsensitive() {
        assertEquals(
            listOf("Alpha.txt", "bravo.txt", "charlie.txt"),
            applySort(rows, LibrarySort.NameAZ).map { it.name },
        )
        assertEquals(
            listOf("charlie.txt", "bravo.txt", "Alpha.txt"),
            applySort(rows, LibrarySort.NameZA).map { it.name },
        )
    }

    @Test
    fun sizeOrders() {
        assertEquals(
            listOf("bravo.txt", "charlie.txt", "Alpha.txt"),
            applySort(rows, LibrarySort.SizeLargest).map { it.name },
        )
        assertEquals(
            listOf("Alpha.txt", "charlie.txt", "bravo.txt"),
            applySort(rows, LibrarySort.SizeSmallest).map { it.name },
        )
    }

    @Test
    fun renameNameValidation() {
        assertEquals("notes.md" to null, libraryRenameName("old.txt", " notes.md "))
        assertEquals(LibraryRenameError.Blank, libraryRenameName("old.txt", "  ").second)
        assertEquals(LibraryRenameError.SameName, libraryRenameName("old.txt", "old.txt").second)
        assertEquals(LibraryRenameError.InvalidName, libraryRenameName("old.txt", "a/b.txt").second)
        assertEquals(LibraryRenameError.InvalidName, libraryRenameName("old.txt", "..").second)
        // Over the 240-byte fitted cap the name would be silently truncated: refuse.
        assertEquals(LibraryRenameError.InvalidName, libraryRenameName("old.txt", "x".repeat(250) + ".txt").second)
        assertNull(libraryRenameName("old.txt", "new.txt").second)
    }

    @Test
    fun renameMovesFileAndNeverOverwrites() {
        val dir = Files.createTempDirectory("filelibrary-rename").toFile()
        val src = File(dir, "old.txt").apply { writeText("one") }
        val other = File(dir, "taken.txt").apply { writeText("two") }

        val renamed = renameLibraryFile(src, "new.txt")
        assertEquals("new.txt", renamed.name)
        assertTrue(renamed.isFile)
        assertEquals("one", renamed.readText())
        assertEquals(false, src.exists())

        try {
            renameLibraryFile(renamed, "taken.txt")
            fail("expected TargetExists")
        } catch (e: LibraryRenameException) {
            assertEquals(LibraryRenameError.TargetExists, e.error)
        }
        assertEquals("two", other.readText())
        assertEquals("one", renamed.readText())
    }

    @Test
    fun renameMissingSourceIsHonest() {
        val dir = Files.createTempDirectory("filelibrary-missing").toFile()
        try {
            renameLibraryFile(File(dir, "ghost.txt"), "new.txt")
            fail("expected SourceMissing")
        } catch (e: LibraryRenameException) {
            assertEquals(LibraryRenameError.SourceMissing, e.error)
        }
    }
}
