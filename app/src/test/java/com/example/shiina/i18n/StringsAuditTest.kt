package com.example.shiina.i18n

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * JVM tests for [StringsAudit] (P232): the hardcoded-`Text("` scan over a
 * temp source tree, build-dir skipping, ordering and the pure
 * total/summary helpers. This is plain java.io.File work, no Android.
 */
class StringsAuditTest {

    private fun tempRoot(): File = Files.createTempDirectory("strings-audit").toFile()

    @Test
    fun auditCountsUppercaseTextLiteralsAndSkipsBuildDirs() {
        val root = tempRoot()
        try {
            val pkg = File(root, "com/example").apply { mkdirs() }
            File(pkg, "Screen.kt").writeText(
                """
                Text("Hello")
                Text("World")
                Text("lowercase is not counted")
                Text(text = "Named args are not the baseline grep shape")
                val label = "Not a Text call"
                """.trimIndent(),
            )
            File(pkg, "Clean.kt").writeText("val x = 1\n")
            val buildDir = File(pkg, "build").apply { mkdirs() }
            File(buildDir, "Generated.kt").writeText("""Text("Generated")""")

            val reports = StringsAudit.audit(root)
            assertEquals(1, reports.size)
            assertEquals("com/example/Screen.kt", reports.single().path)
            assertEquals("Screen.kt", reports.single().fileName)
            assertEquals(2, reports.single().hardcodedCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun auditSortsByCountDescendingThenPath() {
        val root = tempRoot()
        try {
            File(root, "z.kt").writeText("""Text("A")""")
            File(root, "a.kt").writeText("""Text("A")
Text("B")""")
            File(root, "m.kt").writeText("""Text("A")""")
            val reports = StringsAudit.audit(root)
            assertEquals(listOf("a.kt", "m.kt", "z.kt"), reports.map { it.path })
            assertEquals(listOf(2, 1, 1), reports.map { it.hardcodedCount })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun auditOfMissingOrFileRootIsEmpty() {
        assertTrue(StringsAudit.audit(File("no-such-root-xyz")).isEmpty())
        val root = tempRoot()
        try {
            val file = File(root, "single.kt").apply { writeText("""Text("A")""") }
            assertTrue(StringsAudit.audit(file).isEmpty())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun totalCountAndSummaryArePure() {
        val reports = listOf(
            StringsAudit.FileReport("a.kt", 3),
            StringsAudit.FileReport("dir/b.kt", 4),
        )
        assertEquals(7, StringsAudit.totalCount(reports))
        assertEquals(0, StringsAudit.totalCount(emptyList()))
        assertEquals(
            "2 files / 7 hardcoded Text literals (strings.xml holds 2 resource string(s))",
            StringsAudit.summary(reports, resStringCount = 2),
        )
        assertEquals(
            "0 files / 0 hardcoded Text literals (strings.xml holds 0 resource string(s))",
            StringsAudit.summary(emptyList(), resStringCount = 0),
        )
    }
}
