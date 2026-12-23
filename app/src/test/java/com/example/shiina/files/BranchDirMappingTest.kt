package com.example.shiina.files

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Cross-workspace branch mapping + store mechanics (no Android runtime):
 * the `br:` wire, the sandbox-port directory rule, and the BranchStore copy
 * all name the SAME directory (`workspaces/.branches/<targetDir>/<slug>/`),
 * so a visitor's sandbox mutation is exactly what the owner reviews/merges.
 */
class BranchDirMappingTest {

    @get:Rule val tmp = TemporaryFolder()

    @Test fun branchWireParsesToTargetDirAndSlug() {
        // Conversation target: c-<id> under .branches, slug = visitor slug.
        assertEquals("c-owner1" to "visitor1", SandboxWorkspaceDirs.branchPath("br:owner1:visitor1"))
        // Project target keeps its p- dir name.
        assertEquals("p-proj1" to "visitor1", SandboxWorkspaceDirs.branchPath("br:p:proj1:visitor1"))
        // Hashed target (non-safe id) still parses.
        val hashed = SandboxWorkspaceDirs.branchPath("br:a/b:visitor1")!!
        assertTrue(hashed.first.startsWith("h-"))
        assertEquals("visitor1", hashed.second)
        // Non-branch wires and malformed branch wires are not branches.
        assertNull(SandboxWorkspaceDirs.branchPath("conv1"))
        assertNull(SandboxWorkspaceDirs.branchPath("p:proj1"))
        assertNull(SandboxWorkspaceDirs.branchPath("br:onlytarget"))
        assertNull(SandboxWorkspaceDirs.branchPath("br::"))
    }

    @Test fun dirInAgreesWithBranchStore() {
        val root = tmp.newFolder("workspaces")
        val wire = BranchStore.branchWire("owner1", "visitor123456")
        // Sandbox port dir for the wire == BranchStore's copy dir.
        assertEquals(
            BranchStore.branchDirIn(root, "owner1", "visitor123456"),
            SandboxWorkspaceDirs.dirIn(root, wire),
        )
        assertEquals(
            File(File(root, SandboxWorkspaceDirs.BRANCHES_DIR), "c-owner1/visitor1"),
            SandboxWorkspaceDirs.dirIn(root, wire),
        )
        // Owner/project dirs stay flat; `.branches` never lists as a workspace.
        assertEquals(File(root, "c-owner1"), SandboxWorkspaceDirs.dirIn(root, "owner1"))
        assertEquals(File(root, "p-proj1"), SandboxWorkspaceDirs.dirIn(root, "p:proj1"))
        assertNull(SandboxWorkspaceDirs.workspaceForDirName(SandboxWorkspaceDirs.BRANCHES_DIR))
        assertEquals("owner1", SandboxWorkspaceDirs.workspaceForDirName("c-owner1"))
        assertEquals("p:proj1", SandboxWorkspaceDirs.workspaceForDirName("p-proj1"))
    }

    @Test fun branchStoreDiffMergeDiscard() {
        val root = tmp.newFolder("workspaces")
        val owner = File(root, "c-owner1").apply { mkdirs() }
        File(owner, "keep.txt").writeText("keep")
        File(owner, "edit.txt").writeText("before")
        File(owner, "gone.txt").writeText("gone")
        File(owner, ".env").writeText("SECRET=1")
        File(owner, ".git").mkdirs()
        File(owner, ".git/config").writeText("[core]")

        // Isolated copy + base manifest beside it (manifest = branch dir's sibling).
        val branchDir = BranchStore.branchDirIn(root, "owner1", "visitor123456")
        branchDir.mkdirs()
        val baseEntries = BranchStore.scan(owner)
        // Secret-shaped and .git content never enters the copy/manifest.
        assertTrue(baseEntries.none { it.path == ".env" || it.path.startsWith(".git") })
        for (e in baseEntries) {
            val dst = File(branchDir, e.path)
            dst.parentFile?.mkdirs()
            File(owner, e.path).inputStream().use { i -> dst.outputStream().use { i.copyTo(it) } }
        }
        BranchStore.writeManifest(BranchStore.manifestFile(branchDir), "owner1", "visitor123456", baseEntries)
        assertTrue(BranchStore.manifestFile(branchDir).isFile)

        // Visitor edits: one modify, one add, one delete.
        File(branchDir, "edit.txt").writeText("after")
        File(branchDir, "new.txt").writeText("new")
        File(branchDir, "gone.txt").delete()

        val diff = BranchStore.diffBranch(branchDir)!!
        assertEquals(listOf("new.txt"), diff.added)
        assertEquals(listOf("edit.txt"), diff.modified)
        assertEquals(listOf("gone.txt"), diff.deleted)
        assertTrue(diff.conflicts.isEmpty())

        // 3-way merge into the untouched owner applies everything.
        val merged = BranchStore.mergeBranchDirs(branchDir, owner)!!
        assertEquals(listOf("new.txt"), merged.added)
        assertEquals(listOf("edit.txt"), merged.modified)
        assertEquals(listOf("gone.txt"), merged.deleted)
        assertTrue(merged.conflicts.isEmpty())
        assertEquals("after", File(owner, "edit.txt").readText())
        assertEquals("new", File(owner, "new.txt").readText())
        assertFalse(File(owner, "gone.txt").exists())
        // Rebased: a second diff against the new base is empty.
        assertTrue(BranchStore.diffBranch(branchDir)!!.isEmpty)

        // Conflict: both sides change the same path since the (new) base.
        File(branchDir, "edit.txt").writeText("visitor again")
        File(owner, "edit.txt").writeText("owner again")
        val conflicted = BranchStore.mergeBranchDirs(branchDir, owner)!!
        assertEquals(listOf("edit.txt"), conflicted.conflicts)
        assertEquals("owner again", File(owner, "edit.txt").readText()) // never overwritten

        // Discard removes copy + manifest.
        BranchStore.discardBranchDir(branchDir)
        assertFalse(branchDir.exists())
        assertFalse(BranchStore.manifestFile(branchDir).exists())
    }

    @Test fun excludedNamesAreNeverCopiedOrMerged() {
        assertTrue(BranchStore.excluded(".git/config"))
        assertTrue(BranchStore.excluded(".shiina-terminal/log.txt"))
        assertTrue(BranchStore.excluded(".shiina-handoffs/x.jsonl"))
        assertTrue(BranchStore.excluded(".env"))
        assertTrue(BranchStore.excluded("sub/.env.local"))
        assertTrue(BranchStore.excluded("id_rsa"))
        assertFalse(BranchStore.excluded("notes.txt"))
        assertFalse(BranchStore.excluded("src/main.kt"))
    }
}
