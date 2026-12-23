package com.example.shiina.files.sandbox

import android.content.Context
import com.example.shiina.core.workspace.WorkspaceFileGate
import com.example.shiina.core.workspace.SandboxTree
import com.example.shiina.files.AndroidFdSys
import com.example.shiina.files.SandboxWorkspaceDirs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

// Shiina's SandboxDirs (Apache-2.0) with Shiina layout adaptations,
// because SandboxPortImpl already owns a host layout in files/SandboxPortImpl.kt
// and the executor must bind the SAME workspace directories it does:
//  - work root: Shiina `files/sandbox/work` -> Shiina `files/workspaces`
//    ([SandboxWorkspaceDirs.workspacesRoot]); passed in as [workRoot] so the
//    executor and SandboxPortImpl can never see different /workspace dirs.
//  - dir names: computed by [SandboxWorkspaceDirs.dirNameFor] for both
//    [WorkspaceKey] and raw wire strings (identical to Shiina's rule for every
//    valid id; for a `p:` wire with an invalid project id Shiina's rule wins,
//    which is the rule SandboxPortImpl.workspaceDir already used).
//  - gate: reuses Shiina's existing [AndroidFdSys].gate (files/AndroidFdSys in
//    SandboxPortImpl.kt is Shiina's AndroidFdSys verbatim) instead of a second one.
//  - tree: injected. Shiina read it from SandboxOwner (the Application); Shiina
//    has no SandboxOwner, so the wiring passes SandboxPortImpl.tree in. The
//    Context constructor's default is a fresh standalone tree for executor-only
//    use — a wired SandboxPortImpl MUST pass its own tree (see wiring snippet).

/**
 * Sandbox directories on the host: the root filesystem, skills, and /proc stand-ins under `files/sandbox/`; workspaces live in
 * [workRoot] (Shiina's is `files/workspaces/`); PRoot temp directories are in the cache;
 * executables live only in [nativeDir] (since Android 10, files in the data directory cannot be execve'd).
 */
class SandboxDirs internal constructor(
    val root: File, val tmp: File, val nativeDir: File,
    /** Host-side reads/writes of these directories (reachable from the sandbox) all go through it; on the phone it is [AndroidFdSys.gate], in JVM tests the path-based one. */
    val gate: WorkspaceFileGate,
    /** Every write into this tree first takes its permission; wiring passes SandboxPortImpl.tree so commands/cleanup/install are mutually exclusive. */
    val tree: SandboxTree,
    /** Workspace root (the parent of the `files/workspaces/`-style roots on the host side); by default the `workspaces/` sibling of [root] (Shiina layout). */
    val workRoot: File = File(requireNotNull(root.parentFile) { "sandbox root has no parent: $root" }, SandboxWorkspaceDirs.WORKSPACES_DIR),
) {
    constructor(context: Context, tree: SandboxTree = SandboxTree()) : this(
        File(requireNotNull(context.filesDir) { "filesDir is unavailable" }, SandboxWorkspaceDirs.SANDBOX_DIR),
        File(requireNotNull(context.cacheDir) { "cacheDir is unavailable" }, "proot-tmp"),
        File(requireNotNull(context.applicationInfo.nativeLibraryDir) { "nativeLibraryDir is unavailable" }),
        AndroidFdSys.gate, tree, SandboxWorkspaceDirs.workspacesRoot(context),
    )

    val rootfs: File get() = File(root, "rootfs")
    /** Shiina's workspace root: `files/workspaces/` (Shiina's is `files/sandbox/work/`; see the file-header notes). */
    val work: File get() = workRoot
    val skills: File get() = File(root, "skills")
    val procStandIns: File get() = File(root, "proc")
    /** MCP package cache shared by all workspaces and writable from the sandbox (installed npm/pypi packages, not user data). */
    val mcpCache: File get() = File(root, "mcp-cache")
    /** The user's home directory (the sandbox's /root): outside the root filesystem, untouched when the runtime is swapped; deleted with `files/sandbox/` on reset. */
    val home: File get() = File(root, "home")

    /** One directory per workspace: `p-<ID>` for a project, `c-<ID>` or `h-<hash>` for a conversation (never colliding with `p-`). */
    fun workspace(key: WorkspaceKey): File = File(work, dirName(key))

    /** Wire-string form (the workspace parameter of [com.example.shiina.core.cap.sandbox.SandboxPort]); same rule as SandboxPortImpl.workspaceDir. */
    fun workspace(workspace: String): File = File(work, SandboxWorkspaceDirs.dirNameFor(workspace))

    fun lib(name: String): File = File(nativeDir, name)

    /**
     * Deleting or swapping whole directories the sandbox's commands can write to (workspaces, the runtime) all goes through here: take [tree]'s exclusive permission on an IO thread,
     * start only after running commands and other writes finish, and new commands/imports also wait until it is done, so nobody writes while a deletion is underway.
     * Cost: however long deleting a large directory takes, every conversation's sandbox commands wait that long. Conditions may have changed while waiting for permission (e.g. the conversation has a task again),
     * so re-check conditions inside [block] after acquiring permission.
     */
    suspend fun <T> exclusiveWrite(block: suspend () -> T): T = tree.exclusive { withContext(Dispatchers.IO) { block() } }

    /** Delete the whole workspace for [key] (by handle, not following links; see [exclusiveWrite]). */
    suspend fun deleteWorkspace(key: WorkspaceKey) = deleteWorkDir(workspace(key).name)

    /**
     * Delete the workspace named [dirName] under `work/`. Return directly when there was never anything (nothing was ever written), without taking exclusive permission:
     * exclusive permission would reclaim every lease ([SandboxTree.lease]) and stop other conversations' open terminals and running stdio MCP servers, when here there is nothing to delete.
     * This check is outside the permission: a write that already holds shared permission but has not created the directory yet (a command, an import, a saved screen) no longer waits for it to finish,
     * and the workspace it creates is left behind, listed in Settings' "Used space" as a "deleted conversation", where it can be cleared.
     */
    suspend fun deleteWorkDir(dirName: String) {
        if (withContext(Dispatchers.IO) { !Files.exists(File(work, dirName).toPath(), LinkOption.NOFOLLOW_LINKS) }) return
        exclusiveWrite { gate.deleteTree(work, dirName) }
    }

    /**
     * Create every directory to be bound before binding: when the source directory does not exist PRoot writes a warning to standard error,
     * and standard error is merged into the command output, which the model would see. An empty directory when skills have not been synced yet.
     */
    fun ensureBindSources(workspace: File) {
        for (d in listOf(workspace, skills, tmp, mcpCache)) d.mkdirs()
        ensureHome()
    }

    /**
     * Create [home] if absent yet: move the whole existing /root out of the root filesystem (rename within the same partition, only this once), leaving an empty directory there as the mount point.
     * If the move fails, leave things as they are and do not block commands: when [home] does not exist [ProcRunner.argv] does not bind it, and commands keep using /root in the root filesystem.
     */
    internal fun ensureHome() {
        if (Files.isDirectory(home.toPath(), LinkOption.NOFOLLOW_LINKS) || !rootfs.isDirectory) return
        val inRootfs = File(rootfs, "root").toPath()
        try {
            if (Files.isDirectory(inRootfs, LinkOption.NOFOLLOW_LINKS)) {
                Files.move(inRootfs, home.toPath(), StandardCopyOption.ATOMIC_MOVE)
                Files.createDirectory(inRootfs)
            } else {
                Files.createDirectory(home.toPath())
            }
        } catch (_: IOException) {
            // Another concurrent command moved it first, or the move failed: proceed with whatever is on disk now
        }
    }

    private fun dirName(key: WorkspaceKey): String = SandboxWorkspaceDirs.dirNameFor(key.wire)
}
