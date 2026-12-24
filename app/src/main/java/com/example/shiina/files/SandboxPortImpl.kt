package com.example.shiina.files

import android.content.Context
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import com.example.shiina.core.cap.sandbox.CommandResult
import com.example.shiina.core.cap.sandbox.PhoneCommandHandler
import com.example.shiina.core.cap.sandbox.SANDBOX_WORKSPACE_MAX_BYTES
import com.example.shiina.core.cap.sandbox.SandboxPort
import com.example.shiina.core.cap.sandbox.SandboxProcess
import com.example.shiina.core.cap.sandbox.SandboxShell
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.device.DeviceProfiles
import com.example.shiina.core.cap.sandbox.ShareRules
import com.example.shiina.core.learn.knowledge.ScriptEntry
import com.example.shiina.core.workspace.DirQuota
import com.example.shiina.core.workspace.FdStat
import com.example.shiina.core.workspace.FdSys
import com.example.shiina.core.workspace.FdSysException
import com.example.shiina.core.workspace.OpenFd
import com.example.shiina.core.workspace.OpenHow
import com.example.shiina.core.workspace.SandboxError
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.core.workspace.WorkspaceFileGate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

// ---------------------------------------------------------------------------
// AndroidFdSys: the on-device FdSys behind core's WorkspaceFileGate.
//
// Shiina's AndroidFdSys (app/src/main/java/com/example/shiina/cap/
// sandbox/AndroidFdSys.kt, Apache-2.0): every step opens O_NOFOLLOW relative
// to an already-open directory via /proc/self/fd/<dirfd>/<name>, so a symlink
// swapped in mid-walk cannot redirect a read/write outside the workspace.
// Shiina's :core ships only NioFdSys (JVM path approximation for tests).
// ---------------------------------------------------------------------------

object AndroidFdSys : FdSys {
    /** The single gate on the phone. */
    val gate: WorkspaceFileGate by lazy { WorkspaceFileGate(this) }

    private class Fd(val pfd: ParcelFileDescriptor, private val writable: Boolean) : OpenFd {
        private var ch: FileChannel? = null
        val proc: String get() = "/proc/self/fd/${pfd.fd}"

        override fun realPath(): String = errno { Os.readlink(proc) }
        override fun stat(): FdStat = errno { Os.fstat(pfd.fileDescriptor) }.toFdStat()

        // A stream built from a FileDescriptor does not own it; closing the stream does not close the handle, which pfd closes
        override fun channel(): FileChannel = ch ?: (if (writable) FileOutputStream(pfd.fileDescriptor).channel else FileInputStream(pfd.fileDescriptor).channel).also { ch = it }

        override fun truncate(size: Long) = errno { Os.ftruncate(pfd.fileDescriptor, size) }

        override fun close() {
            runCatching { ch?.close() }
            runCatching { pfd.close() }
        }
    }

    private fun fd(dir: OpenFd) = dir as Fd
    private fun at(dir: OpenFd, name: String) = "${fd(dir).proc}/$name"

    private const val DIR_FLAGS = 0 // O_RDONLY
    private val NOFOLLOW_CLOEXEC get() = OsConstants.O_NOFOLLOW or OsConstants.O_CLOEXEC

    private fun open(path: String, flags: Int, mode: Int, writable: Boolean): Fd {
        val raw = errno { Os.open(path, flags, mode) }
        // Need the int fd number to build a /proc path: dup into a ParcelFileDescriptor, then immediately close the original handle
        return try { Fd(ParcelFileDescriptor.dup(raw), writable) } finally { runCatching { Os.close(raw) } }
    }

    private fun dir(path: String): Fd {
        val d = open(path, DIR_FLAGS or OsConstants.O_NONBLOCK or NOFOLLOW_CLOEXEC, 0, writable = false)
        if (d.stat().kind != FdStat.Kind.DIR) { d.close(); throw FdSysException(FdSysException.Kind.NOT_DIR) }
        return d
    }

    override fun openRoot(path: File): OpenFd = dir(path.path)

    override fun openDir(dir: OpenFd, name: String, create: Boolean): OpenFd {
        val p = at(dir, name)
        if (create) {
            try { Os.mkdir(p, 448 /* 0700 */) } catch (e: ErrnoException) { if (e.errno != OsConstants.EEXIST) throw map(e) }
        }
        return dir(p)
    }

    override fun openFile(dir: OpenFd, name: String, how: OpenHow): OpenFd {
        val p = at(dir, name)
        // O_NONBLOCK:If swapped for a FIFO, opening will not block forever waiting for the peer; reject it afterwards via fstat
        return when (how) {
            OpenHow.READ -> open(p, OsConstants.O_RDONLY or OsConstants.O_NONBLOCK or NOFOLLOW_CLOEXEC, 0, writable = false)
            OpenHow.CREATE_NEW -> open(p, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL or NOFOLLOW_CLOEXEC, 384 /* 0600 */, writable = true)
            OpenHow.WRITE -> open(p, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_NONBLOCK or NOFOLLOW_CLOEXEC, 384, writable = true)
            OpenHow.APPEND -> open(p, OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_APPEND or OsConstants.O_NONBLOCK or NOFOLLOW_CLOEXEC, 384, writable = true)
        }
    }

    override fun lstat(dir: OpenFd, name: String): FdStat? = try {
        Os.lstat(at(dir, name)).toFdStat()
    } catch (e: ErrnoException) {
        if (e.errno == OsConstants.ENOENT) null else throw map(e)
    }

    override fun readlink(dir: OpenFd, name: String): String? = try { Os.readlink(at(dir, name)) } catch (e: ErrnoException) { null }

    override fun list(dir: OpenFd): List<String> = File(fd(dir).proc).list()?.toList().orEmpty()

    // bionic's remove(): unlink; rmdir when it is a directory; neither follows the final path component's symlink
    override fun remove(dir: OpenFd, name: String) = errno { Os.remove(at(dir, name)) }

    override fun rename(dir: OpenFd, from: String, to: String) = errno { Os.rename(at(dir, from), at(dir, to)) }

    override fun symlink(dir: OpenFd, name: String, target: String) = errno { Os.symlink(target, at(dir, name)) }

    override fun chmod(fd: OpenFd, mode: Int) = errno { Os.fchmod(fd(fd).pfd.fileDescriptor, mode) }

    // The public android.system.Os has no fchmodat/lchmod; before deleting a tree, call it only on entries lstat confirmed are directories,
    // and changing to 0700 here tightens permissions, so the risk of chmod (which follows the last symlink) is acceptable.
    override fun chmodAt(dir: OpenFd, name: String, mode: Int) =
        errno { Os.chmod(at(dir, name), mode) }

    private fun StructStat.toFdStat(): FdStat {
        val kind = when {
            OsConstants.S_ISREG(st_mode) -> FdStat.Kind.FILE
            OsConstants.S_ISDIR(st_mode) -> FdStat.Kind.DIR
            OsConstants.S_ISLNK(st_mode) -> FdStat.Kind.LINK
            else -> FdStat.Kind.OTHER
        }
        return FdStat(kind, st_nlink, st_size, st_dev, st_ino)
    }

    private inline fun <T> errno(block: () -> T): T = try { block() } catch (e: ErrnoException) { throw map(e) }

    private fun map(e: ErrnoException): Exception = when (e.errno) {
        OsConstants.ENOENT -> FdSysException(FdSysException.Kind.NOT_FOUND, e)
        OsConstants.ENOTDIR -> FdSysException(FdSysException.Kind.NOT_DIR, e)
        OsConstants.EEXIST -> FdSysException(FdSysException.Kind.EXISTS, e)
        OsConstants.ELOOP -> FdSysException(FdSysException.Kind.LINK, e)
        OsConstants.EISDIR, OsConstants.ENXIO -> FdSysException(FdSysException.Kind.NOT_FILE, e)
        else -> java.io.IOException(e.message, e)
    }
}

// ---------------------------------------------------------------------------
// Host layout (all app-private, real directories created with mkdirs):
//   filesDir/workspaces/<dirName>/   per-conversation sandbox /workspace
//   filesDir/sandbox/skills/         read-only mirror of /opt/shiina/skills
//   filesDir/sandbox/rootfs/         extracted Linux rootfs (probe target)
//   filesDir/downloads/              fallback export target
//   filesDir/shared/<ts>/            incoming shares (ShareInHandler)
// <dirName> mirrors Shiina's SandboxDirs: "c-<conversationId>" for a safe id,
// "p-<projectId>" for a "p:<projectId>" workspace, "h-<sha256[:32]>" otherwise.
// ---------------------------------------------------------------------------

object SandboxWorkspaceDirs {
    const val WORKSPACES_DIR = "workspaces"
    const val SANDBOX_DIR = "sandbox"
    const val SKILLS_DIR = "skills"
    const val ROOTFS_DIR = "rootfs"
    const val DOWNLOADS_DIR = "downloads"
    const val SHARED_DIR = "shared"
    /** Cross-workspace branch copies live under `workspaces/.branches/` (see [branchPath]). */
    const val BRANCHES_DIR = ".branches"
    /** Per-workspace terminal log (completed-run record), relative to the workspace dir. */
    const val TERMINAL_LOG_REL = ".shiina-terminal/log.txt"

    private val SAFE_ID = Regex("^[A-Za-z0-9_-]{1,100}$")

    fun workspacesRoot(context: Context): File = File(context.filesDir, WORKSPACES_DIR)

    /** Root-form dir resolution (no Context): branch wires → `.branches/` copy, others → flat dir name. */
    fun dirIn(root: File, workspace: String): File =
        branchPath(workspace)?.let { (targetDir, visitorSlug) ->
            File(File(root, BRANCHES_DIR), "$targetDir/$visitorSlug")
        } ?: File(root, dirNameFor(workspace))
    fun skillsDir(context: Context): File = File(File(context.filesDir, SANDBOX_DIR), SKILLS_DIR)
    fun rootfsDir(context: Context): File = File(File(context.filesDir, SANDBOX_DIR), ROOTFS_DIR)
    fun downloadsDir(context: Context): File = File(context.filesDir, DOWNLOADS_DIR)
    fun sharedDir(context: Context): File = File(context.filesDir, SHARED_DIR)

    /** The host directory backing sandbox [workspace] (`/workspace`); created on demand by callers that write. */
    fun dirFor(context: Context, workspace: String): File =
        branchPath(workspace)?.let { (targetDir, visitorSlug) ->
            File(File(workspacesRoot(context), BRANCHES_DIR), "$targetDir/$visitorSlug")
        } ?: File(workspacesRoot(context), dirNameFor(workspace))

    /**
     * Branch wire `br:<targetWire>:<visitorSlug>` → (target dir name, visitor
     * slug). Single parse shared by [dirFor] and BranchStore so sandbox tools
     * and the reviewed branch copy are the SAME directory:
     * `workspaces/.branches/<targetDir>/<visitorSlug>/`. Null for non-branch
     * wires (or a malformed branch wire with no visitor slug).
     */
    fun branchPath(workspace: String): Pair<String, String>? {
        if (!workspace.startsWith("br:")) return null
        val rest = workspace.removePrefix("br:")
        val slug = rest.substringAfterLast(":")
        val target = rest.substringBeforeLast(":")
        if (target.isBlank() || slug.isBlank() || target == rest) return null
        return dirNameFor(target) to sanitize(slug)
    }

    fun dirNameFor(workspace: String): String = when {
        workspace.startsWith("p:") -> "p-" + sanitize(workspace.removePrefix("p:"))
        // Branch wires resolve to the .branches copy via dirFor()/branchPath();
        // a bare name is only a fallback for callers that need a flat name.
        workspace.startsWith("br:") -> "br-" + sanitize(workspace.removePrefix("br:").replace(":", "-"))
        SAFE_ID.matches(workspace) -> "c-$workspace"
        else -> "h-" + sha256Hex(workspace.toByteArray(Charsets.UTF_8)).take(32)
    }

    /** Inverse of [dirNameFor] for the reversible forms; null for hashed names. */
    fun workspaceForDirName(dirName: String): String? = when {
        dirName.startsWith("c-") -> dirName.removePrefix("c-")
        dirName.startsWith("p-") -> "p:" + dirName.removePrefix("p-")
        else -> null
    }

    /** `workspaces/.branches/<targetDir>/<visitorSlug>` for a branch wire. */
    fun branchDirFor(context: Context, workspace: String): File? =
        branchPath(workspace)?.let { (targetDir, slug) ->
            File(File(workspacesRoot(context), BRANCHES_DIR), "$targetDir/$slug")
        }

    fun terminalLogFile(context: Context, workspace: String): File =
        File(dirFor(context, workspace), TERMINAL_LOG_REL)

    internal fun sanitize(raw: String): String =
        raw.replace(Regex("[^A-Za-z0-9_-]"), "_").take(100).ifEmpty { "workspace" }

    internal fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

// ---------------------------------------------------------------------------
// Runtime probe: what :core's SandboxPort contract needs on device.
//
// :core is pure Kotlin/JVM and ships NO Linux executor: no proot/shiinarun
// native libraries, no launcher, no rootfs asset, no installer (only the
// RootfsExtractor tar helper and the FakeSandbox test double). Shiina's app
// side (AndroidSandbox + ProcRunner + RootfsInstaller + BundledRuntime)
// is what supplies those there; none of it exists in this repo yet. So the
// probe below checks exactly Shiina's readiness inputs — ABI, the three
// native libraries in nativeLibraryDir, the bundled rootfs asset and the
// extracted rootfs/bin/sh — and status() reports what it actually finds.
// ---------------------------------------------------------------------------

object SandboxRuntimeProbe {
    /** Shiina's readiness rule (SandboxState.read): arm64-v8a only. */
    const val REQUIRED_ABI = "arm64-v8a"
    /** Native libraries ProcRunner expects in nativeLibraryDir (dirs.lib(...)). */
    val LIBRARIES = listOf("libshiinarun.so", "libproot.so", "libproot_loader.so")
    /** BundledRuntime.ASSET in Shiina. */
    const val ROOTFS_ASSET = "runtime/rootfs.tar.xz"

    data class Result(
        val abiSupported: Boolean,
        val presentLibs: List<String>,
        val missingLibs: List<String>,
        val rootfsAssetPresent: Boolean,
        val rootfsShellPresent: Boolean,
    ) {
        /** Every on-disk input the executor needs is really here. */
        val fullyPresent: Boolean
            get() = abiSupported && missingLibs.isEmpty() && rootfsAssetPresent && rootfsShellPresent

        /** Nothing usable is bundled at all (the honest Unsupported case). */
        val nothingPresent: Boolean
            get() = presentLibs.isEmpty() && !rootfsAssetPresent && !rootfsShellPresent

        fun missingDescription(): String = buildList {
            if (!abiSupported) add("this device has no $REQUIRED_ABI ABI")
            if (missingLibs.isNotEmpty()) add("missing native libraries: ${missingLibs.joinToString(", ")}")
            if (!rootfsAssetPresent) add("missing bundled rootfs asset assets/$ROOTFS_ASSET")
            if (!rootfsShellPresent) add("no extracted rootfs (files/sandbox/rootfs/bin/sh)")
        }.joinToString("; ")
    }

    fun probe(context: Context): Result {
        val nativeDir = context.applicationInfo.nativeLibraryDir?.let { File(it) }
        val present = LIBRARIES.filter { nativeDir != null && File(nativeDir, it).isFile }
        val assetPresent = runCatching {
            context.assets.open(ROOTFS_ASSET).use { true }
        }.getOrDefault(false)
        // Alpine's /bin/sh is a symlink to /bin/busybox; on the host that target
        // does not resolve, so check the link itself (same rule as Shiina).
        val shellPresent = Files.exists(
            File(SandboxWorkspaceDirs.rootfsDir(context), "bin/sh").toPath(),
            LinkOption.NOFOLLOW_LINKS,
        )
        return Result(
            abiSupported = DeviceProfiles.identity.abis.contains(REQUIRED_ABI),
            presentLibs = present,
            missingLibs = LIBRARIES - present.toSet(),
            rootfsAssetPresent = assetPresent,
            rootfsShellPresent = shellPresent,
        )
    }
}

// ---------------------------------------------------------------------------
// SandboxPortImpl: app-side SandboxPort.
//
// File side is REAL: hostPath/hostRoot/files/freeBytes/workspaceBytes/
// saveOutput/scriptManifest/share all operate on the directories above,
// through core's WorkspaceFileGate on the Android FdSys, exactly like
// core's FakeSandbox but on real app-private storage.
//
// Execution side: files/sandbox/ShiinaRunExecutor (the Shiina proot/shiinarun
// executor port) runs commands against the bundled runtime. status() is
// the probe AND the executor's SandboxState: Unsupported when the runtime
// is not bundled, Broken when only partly present, state-driven
// (NotInstalled/Installing/Broken) until the first-run install finishes,
// Ready only when state is Ready and every runtime input is on disk.
// SandboxTools gates all 13 sandbox tools on Ready and turns Unsupported
// into core's own "sandbox_unavailable / not supported on this device"
// failure, so nothing here invents its own error dialect.
// ---------------------------------------------------------------------------

class SandboxPortImpl(
    context: Context,
    /**
     * Fallback for the sandbox-networking switch only when Settings has never
     * stored one (defaults on, see [com.example.shiina.files.sandbox.SandboxState]);
     * once stored, the persisted value in sandbox-settings.json wins everywhere.
     */
    private val allowNetwork: () -> Boolean = { true },
    /** Per-workspace cap (Settings owns this tier); when null use the core default [SANDBOX_WORKSPACE_MAX_BYTES]. */
    private val workspaceMax: () -> Long = { SANDBOX_WORKSPACE_MAX_BYTES },
) : SandboxPort {

    private val appContext = context.applicationContext

    /** Real probe result; re-probed only when [refreshProbe] is called (install waves). */
    @Volatile var runtimeProbe: SandboxRuntimeProbe.Result = SandboxRuntimeProbe.probe(appContext)
        private set

    fun refreshProbe(): SandboxRuntimeProbe.Result =
        SandboxRuntimeProbe.probe(appContext).also { runtimeProbe = it }

    /**
     * P138 clear one conversation workspace (all of its files, then an empty
     * dir). Other workspaces are untouched. The cached size is dropped so
     * quota readings don't report the pre-clear total.
     */
    fun clearWorkspace(workspace: String): Boolean {
        // Branch wires clear only the isolated copy (how it was created);
        // an owner workspace clear also drops its visitors' branch copies,
        // manifests and handoff journals so nothing reviewed survives it.
        val branchDir = SandboxWorkspaceDirs.branchDirFor(appContext, workspace)
        val target = (branchDir ?: SandboxWorkspaceDirs.dirFor(appContext, workspace)).canonicalFile
        // IMP-122 guard: never delete outside the workspaces root (a crafted
        // workspace name must not escape via ../ segments).
        val root = SandboxWorkspaceDirs.workspacesRoot(appContext).canonicalFile
        if (!target.path.startsWith(root.path + File.separator) && target != root) return false
        // IMP-122: serialize with the sandbox tree (this instance's tree, the
        // same one SandboxDirs/executor use) so a clear never races a run
        // writing into the tree being deleted. clearWorkspace is a sync API;
        // runBlocking on the exclusive lock is the minimal bridge (callers
        // are Settings IO paths, never the sandbox worker).
        val gone = kotlinx.coroutines.runBlocking {
            tree.exclusive {
                // IMP-122: delete through the fd gate (handle-relative,
                // never follows symlinks swapped in by sandbox commands)
                // instead of File.deleteRecursively, which would follow a
                // planted symlink and delete outside the workspaces root.
                // `rel` is confined under root by the guard above; split
                // it as (root, rel-under-root) for gate.deleteTree.
                val rel = target.path.removePrefix(root.path + File.separator)
                val cleared = runCatching {
                    files.deleteTree(root, rel)
                    !target.exists()
                }.getOrDefault(false)
                if (branchDir == null) {
                    runCatching {
                        files.deleteTree(root, "${SandboxWorkspaceDirs.BRANCHES_DIR}/${SandboxWorkspaceDirs.dirNameFor(workspace)}")
                    }
                } else {
                    runCatching { BranchStore.manifestFile(target).delete() }
                }
                legitimizeEmptyWorkDir(target)
                cleared
            }
        }
        sizes.remove(workspace)
        return gone
    }

    /** After a clear the workspace dir is recreated empty (P138 contract), inside the tree lock. */
    private fun legitimizeEmptyWorkDir(target: File) {
        runCatching { target.mkdirs() }
    }

    /** P138 clear every conversation workspace under the workspaces root. */
    fun clearAllWorkspaces(): Boolean {
        // IMP-122: same guard as clearWorkspace - take the shared singleton
        // tree's exclusive lock for the whole delete, and delete via the fd
        // gate (never File.deleteRecursively, which follows symlinks a
        // sandbox command may have planted inside a workspace).
        val root = SandboxWorkspaceDirs.workspacesRoot(appContext).canonicalFile
        val gone = kotlinx.coroutines.runBlocking {
            tree.exclusive {
                val cleared = runCatching {
                    // gate.deleteTree refuses an empty rel (it would name the
                    // root itself); delete each child of the root instead,
                    // then the now-empty root by name so nothing survives.
                    root.listFiles().orEmpty().forEach { child ->
                        files.deleteTree(root, child.name)
                    }
                    !root.exists() || root.listFiles().orEmpty().isEmpty()
                }.getOrDefault(false)
                runCatching { root.mkdirs() }
                cleared
            }
        }
        sizes.clear()
        return gone
    }

    // IMP-122: ONE process-wide tree shared by every SandboxPortImpl instance
    // (and the SandboxState.get singleton), so a clear on any instance
    // serializes against runs/installs on any other instance. Previously
    // each instance minted its own tree and the exclusive lock in
    // clearWorkspace only excluded writers on that same instance.
    override val tree = sharedTree

    // P138: the ShiinaRunExecutor port (files/sandbox) over the same tree and
    // directories this port already owns, so installs, leases and clears
    // stay mutually exclusive per instance.
    private val sandboxDirs = com.example.shiina.files.sandbox.SandboxDirs(appContext, tree)

    // IMP-122: go through SandboxState.get so this instance and the process
    // singleton share ONE state/dirs/tree. Constructing SandboxState directly
    // here minted a second tree, so an install via the singleton path was not
    // mutually exclusive with this port's runs/clears.
    private val sandboxState = com.example.shiina.files.sandbox.SandboxState.get(
        appContext, tree, defaultNetworkAllowed = allowNetwork,
    )

    private val executor = com.example.shiina.files.sandbox.ShiinaRunExecutor(
        appContext, sandboxDirs, sandboxState,
        // The persisted switch is authoritative (read fresh from
        // sandbox-settings.json on every run); allowNetwork only supplies
        // the absent-setting fallback inside SandboxState.
        allowNetwork = { sandboxState.networkAllowed },
        workspaceMaxBytes = workspaceMax,
        onRunFinished = { workspace -> sizes.remove(workspace) },
    )

    override fun status(): SandboxStatus {
        // Re-read the install record: another SandboxPortImpl instance may
        // have finished the install (its own state flow is the only one it
        // updates), and this cached flow would stay NotInstalled forever.
        sandboxState.refresh()
        val s = sandboxState.status.value
        // The cached probe dates from this instance's construction: the
        // app-start awaitReady refreshes the Application's own instance,
        // not this one, so a rootfs extracted after we were created would
        // read as missing forever. Once the state says Ready, re-probe
        // before reporting the probe's missing-rootfs Broken below.
        if (s is SandboxStatus.Ready && !runtimeProbe.fullyPresent) refreshProbe()
        val p = runtimeProbe
        return when {
            !p.abiSupported -> SandboxStatus.Unsupported(
                "The Linux sandbox needs a ${SandboxRuntimeProbe.REQUIRED_ABI} device (this device reports ${DeviceProfiles.identity.abis.joinToString(", ")}).")
            p.missingLibs.isNotEmpty() || !p.rootfsAssetPresent -> when {
                p.nothingPresent -> SandboxStatus.Unsupported(
                    "No Linux runtime is bundled with this build (${p.missingDescription()}).")
                else -> SandboxStatus.Broken(
                    "The Linux runtime is only partly present on this device (${p.missingDescription()}).")
            }
            s is SandboxStatus.Ready && p.fullyPresent -> SandboxStatus.Ready(network = sandboxState.networkAllowed)
            s is SandboxStatus.Ready -> SandboxStatus.Broken(p.missingDescription())
            else -> s // Installing / NotInstalled / Broken from SandboxState
        }
    }

    override fun networkAllowed(): Boolean = sandboxState.networkAllowed

    /** Persist the sandbox-networking switch (Settings > Sandbox); every run re-reads it, so it applies without a restart. */
    fun setNetworkAllowed(value: Boolean) {
        sandboxState.networkAllowed = value
    }

    override suspend fun run(
        workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit,
    ): CommandResult = runWithPhone(workspace, argv, cwd, timeoutMs, onProgress, null)

    override suspend fun runWithPhone(
        workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?,
    ): CommandResult {
        val line = "run ${argv.joinToString(" ")} cwd=${cwd ?: "/workspace"} timeoutMs=$timeoutMs"
        return try {
            executor.runWithPhone(workspace, argv, cwd, timeoutMs, onProgress, phone).also { r ->
                appendTerminalLog(workspace, "$line -> exit=${r.exitCode} ${r.durationMs}ms${if (r.timedOut) " TIMED OUT" else ""}")
            }
        } catch (e: SandboxError) {
            appendTerminalLog(workspace, "$line -> ${e.code}: ${e.message}")
            throw e
        }
    }

    override suspend fun openProcess(
        workspace: String, argv: List<String>, cwd: String?, environment: Map<String, String>,
    ): SandboxProcess = executor.openProcess(workspace, argv, cwd, environment)
        .also { appendTerminalLog(workspace, "openProcess ${argv.joinToString(" ")} -> started") }

    override suspend fun openShell(workspace: String, cols: Int, rows: Int): SandboxShell =
        executor.openShell(workspace, cols, rows)
            .also { appendTerminalLog(workspace, "openShell cols=$cols rows=$rows -> started") }

    override suspend fun awaitReady(timeoutMs: Long): SandboxStatus {
        refreshProbe()
        executor.awaitReady(timeoutMs)
        refreshProbe()
        return status()
    }

    /** P138: kick (or join) the first-run rootfs install; see ShiinaRunExecutor.prepare. */
    override suspend fun prepare() = executor.prepare()

    override suspend fun verifyScript(skillPath: String, file: String): Boolean =
        executor.verifyScript(skillPath, file)

    override fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File? {
        val normalized = SandboxPaths.normalize(sandboxPath) ?: return null
        val (root, rel) = hostRoot(workspace, normalized, forWrite) ?: return null
        return SandboxPaths.resolveHost(root, rel)
    }

    override val files: WorkspaceFileGate get() = AndroidFdSys.gate

    override fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>? = when {
        SandboxPaths.isWritable(normalized) -> workspaceDir(workspace) to
            normalized.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        forWrite -> null
        else -> skillsDir() to normalized.removePrefix(SandboxPaths.SKILLS).trimStart('/')
    }

    override suspend fun share(file: File, name: String): String =
        ShareFileExporter.exportToDownloads(appContext, file, name).savedAs

    override fun freeBytes(): Long = appContext.filesDir.usableSpace

    private class SizeEntry(val bytes: Long, val at: Long)

    private val sizes = ConcurrentHashMap<String, SizeEntry>()

    override fun workspaceBytes(workspace: String): Long {
        val now = System.currentTimeMillis()
        sizes[workspace]?.let { if (now - it.at < SIZE_CACHE_MS) return it.bytes }
        val bytes = DirQuota.sizeOf(workspaceDir(workspace))
        sizes[workspace] = SizeEntry(bytes, now)
        return bytes
    }

    override fun workspaceMaxBytes(): Long =
        runCatching { workspaceMax() }.getOrDefault(SANDBOX_WORKSPACE_MAX_BYTES).coerceAtLeast(1L)

    private val outputCounter = AtomicInteger(0)

    override fun saveOutput(workspace: String, text: String): String {
        val root = workspaceDir(workspace)
        while (true) {
            val n = outputCounter.incrementAndGet()
            val rel = ".shiina/out-$n.txt"
            try {
                files.createNew(root, rel).use { it.write(text.toByteArray(Charsets.UTF_8)) }
                return "${SandboxPaths.WORKSPACE}/.shiina/out-$n.txt"
            } catch (e: SandboxError) {
                if (e.code != WorkspaceFileGate.FILE_EXISTS) throw e
                // name taken (e.g. by an earlier process): take the next number
            }
        }
    }

    // P138: manifest from the bundled skill files (ShiinaRunExecutor), the
    // same source verifyScript checks against — not the host skills dir copy.
    override fun scriptManifest(skillPath: String): List<ScriptEntry> =
        executor.scriptManifest(skillPath)

    /** Created before opening the skills directory; skills sync (a separate pass) writes the bundled copy in, and no fake scripts are placed here. */
    private fun skillsDir(): File = SandboxWorkspaceDirs.skillsDir(appContext).apply { mkdirs() }

    val skillsRoot: File get() = skillsDir()

    fun workspaceDir(workspace: String): File =
        SandboxWorkspaceDirs.dirFor(appContext, workspace).apply { mkdirs() }

    /** The completed-run terminal log for [workspace], or "" when nothing ran yet. */
    fun terminalLog(workspace: String): String = withContextLogText(workspace)

    private fun withContextLogText(workspace: String): String {
        val f = SandboxWorkspaceDirs.terminalLogFile(appContext, workspace)
        return if (f.isFile) runCatching { f.readText() }.getOrDefault("") else ""
    }

    /** Records one finished/refused run in the workspace log the terminal screen shows. */
    internal fun appendTerminalLog(workspace: String, line: String) {
        runCatching {
            val root = workspaceDir(workspace)
            files.openWrite(root, SandboxWorkspaceDirs.TERMINAL_LOG_REL, append = true).use { g ->
                val stamp = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(java.util.Date(System.currentTimeMillis()))
                g.write("[$stamp] $line\n".toByteArray(Charsets.UTF_8))
            }
        }
    }

    companion object {
        private const val SIZE_CACHE_MS = 60_000L

        /** IMP-122: the single sandbox tree for the whole process (see [tree]). */
        val sharedTree = com.example.shiina.core.workspace.SandboxTree()
    }
}
