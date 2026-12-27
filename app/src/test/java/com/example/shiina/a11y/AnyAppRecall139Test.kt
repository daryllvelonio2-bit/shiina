package com.example.shiina.a11y

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * IMP-139 — AccessibilityNodeInfo use-after-recycle / double-recycle pins.
 *
 * On API <=33 reading a recycled node throws IllegalStateException, which
 * emptied `windows` in snapshot(). The contract enforced here:
 *  - treeNode()/walk() read every property before their single
 *    `finally { node.recycle() }`, and never read `node.` after it;
 *  - snapshot() does not recycle the root again after walk() (walk owns it)
 *    and reuses the rootNode captured before the walk;
 *  - buildWindows reads w.root once (no second-instance leak).
 *
 * Pure source scan (app/ is the test working directory) in the style of
 * ProactiveLockedPollTest; no Android runtime needed.
 */
class AnyAppRecall139Test {

    private val srcFile = File("src/main/java/com/example/shiina/a11y/AnyAppScreenPort.kt")

    /** Code portion of a block: whole-line comments stripped. */
    private fun codeOnly(block: String): String =
        block.lines().filter { line ->
            val t = line.trim()
            !(t.startsWith("//") || t.startsWith("*") || t.startsWith("/*"))
        }.joinToString("\n")

    private fun blockOf(name: String, fromMarker: String): String {
        val src = srcFile.readText()
        val start = src.indexOf(fromMarker)
        assertTrue("$name not found", start >= 0)
        val next = src.indexOf("\n    private fun ", start + fromMarker.length)
        val next2 = src.indexOf("\n    override ", start + fromMarker.length)
        val end = listOf(next, next2).filter { it > start }.minOrNull() ?: src.length
        return codeOnly(src.substring(start, end))
    }

    @Test fun sourcesAreFound() {
        assertTrue("app main source not found (working directory should be app/)", srcFile.isFile)
    }

    @Test fun treeNodeReadsBeforeSingleRecycle() {
        val block = blockOf("treeNode", "private fun treeNode(")
        // Single-owner: exactly one recycle, in finally.
        assertTrue("treeNode must recycle in finally:\n$block", "finally" in block)
        assertTrue("treeNode must recycle the owned node once:\n$block", "node.recycle()" in block)
        val reads = listOf("node.isPassword", "node.viewIdResourceName", "node.isClickable",
            "node.isEditable", "node.isScrollable", "node.isCheckable", "node.isChecked",
            "node.isSelected", "node.isEnabled", "node.isFocused", "node.isLongClickable")
        val recycleIdx = block.indexOf("node.recycle()")
        reads.forEach { r ->
            assertTrue("property $r must be read before recycle:\n$block",
                block.indexOf(r) >= 0 && block.indexOf(r) < recycleIdx)
        }
        assertTrue("wheel must be evaluated before recycle:\n$block",
            block.indexOf("isWheelNode(node)") in 0 until recycleIdx)
        assertTrue("role must be evaluated before recycle:\n$block",
            block.indexOf("roleOf(node)") in 0 until recycleIdx)
        // No reads after the recycle line (recycle is the last node access).
        val after = block.substring(recycleIdx + "node.recycle()".length)
        assertFalse("no node.* reads allowed after recycle:\n$after", Regex("""\bnode\.""").containsMatchIn(after))
    }

    @Test fun walkSingleOwnerAndSnapshotDoesNotDoubleRecycle() {
        val walkBlock = blockOf("walk", "private fun walk(")
        assertTrue("walk must recycle in finally:\n$walkBlock", "finally" in walkBlock)
        val src = srcFile.readText()
        val snapStart = src.indexOf("override suspend fun snapshot()")
        val snapEnd = src.indexOf("private fun buildWindows", snapStart)
        val snap = codeOnly(src.substring(snapStart, snapEnd))
        assertFalse("snapshot must not recycle root after walk() owns it:\n$snap", "root.recycle()" in snap)
        assertTrue("snapshot must capture root package before walk:\n$snap",
            snap.indexOf("root.packageName") in 0 until snap.indexOf("walk(root"))
        assertFalse("snapshot must reuse captured package, not re-read root:\n$snap",
            "rootPackage(svc)" in snap)
    }

    @Test fun buildWindowsReadsRootOnce() {
        val block = blockOf("buildWindows", "private fun buildWindows(")
        val rootReads = Regex("""\bw\.root\b""").findAll(block).count()
        assertTrue("buildWindows must read w.root exactly once, was $rootReads:\n$block", rootReads == 1)
        assertTrue("packageName must come from the single captured root:\n$block", "winPkg" in block)
    }
}
