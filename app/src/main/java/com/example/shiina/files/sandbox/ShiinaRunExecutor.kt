package com.example.shiina.files.sandbox

import com.example.shiina.diagnostics.DiagLog

import android.content.Context
import android.net.ConnectivityManager
import com.example.shiina.cap.OutputCollector
import com.example.shiina.chat.ProjectStore
import com.example.shiina.core.cap.sandbox.CommandResult
import com.example.shiina.core.cap.sandbox.PhoneCommandHandler
import com.example.shiina.core.cap.sandbox.SANDBOX_WORKSPACE_MAX_BYTES
import com.example.shiina.core.cap.sandbox.SandboxProcess
import com.example.shiina.core.cap.sandbox.SandboxShell
import com.example.shiina.core.cap.sandbox.SandboxStatus
import com.example.shiina.core.learn.knowledge.ScriptEntry
import com.example.shiina.core.learn.knowledge.ScriptManifest
import com.example.shiina.core.workspace.SandboxError
import com.example.shiina.core.workspace.SandboxPaths
import com.example.shiina.settings.SettingsPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

// ShiinaRunExecutor is the EXECUTION delegate only: SandboxPortImpl already
// implements the file side of SandboxPort
// (hostPath/hostRoot/files/share/saveOutput/workspaceBytes/freeBytes) on real
// directories, so those methods are deliberately NOT duplicated here.
//
// Omitted pieces (honest gaps, never faked):
//  - Phone bridge (SandboxBridge/BridgeProtocol + ShareExporter): not included.
//    runWithPhone below runs the command with NO bridge session (no
//    SHIINA_BRIDGE/SHIINA_TOKEN env), so an in-sandbox `shiina phone/share/progress`
//    call fails inside the sandbox instead of reaching the phone; core's
//    SandboxPort contract explicitly allows this ("an old implementation may still implement only [run]").
//    A non-null phone handler is logged, not silently swallowed.
//  - folderFiles (granted folders): SandboxPort.folderFiles stays null.
//  - uploadCheck/share/workspaceOf/ShareQuota: SandboxPortImpl.share is the
//    one share path (files/ShareFileExporter).
// Adaptations: SettingsPrefs proxy instead of NetProxyStore, ProjectStore env
// instead of ShiinaApp.workspaceEnv, explicit dirs/state/tree instead of
// SandboxOwner, no FeatureFlags.workspaceMaxBytes (Shiina's setting has no
// such tier yet — the supplier defaults to core's SANDBOX_WORKSPACE_MAX_BYTES
// and SandboxPortImpl passes its own workspaceMax lambda through).

private const val EXIT_TIMEOUT = 124
private const val EXIT_LAUNCHER_ERROR = 125
private const val EXIT_SIGKILL = 128 + 9
/** The launcher has its own time limit; if it still has not finished after this extra wait on the Kotlin side, kill it. */
private const val FALLBACK_GRACE_MS = 10_000L
private const val DESTROY_GRACE_MS = 3_000L
private const val READER_GRACE_MS = 2_000L
private const val TIMEOUT_SLACK_MS = 500L
internal val FALLBACK_DNS = listOf("1.1.1.1", "8.8.8.8")
private const val TAG = "ShiinaRunExecutor"
/** Minimum free space required before opening the user's terminal (the same as run_command). */
private const val MIN_FREE_BYTES = 500L shl 20

/**
 * A dedicated thread for starting sandbox processes, alive for as long as the process is. The launcher sets PR_SET_PDEATHSIG,
 * and it follows the thread that forked it: when a thread pool reclaims an idle thread, commands started from that thread are killed as if "Shiina died".
 * The coroutine dispatcher hands start()'s exception back to the caller; the thread itself never exits because of an exception.
 */
private val launcherThread = Executors.newSingleThreadExecutor { r -> Thread(r, "shiina-sandbox-launcher").apply { isDaemon = true } }
    .asCoroutineDispatcher()

/**
 * The execution half of [com.example.shiina.core.cap.sandbox.SandboxPort]: the launcher plus PRoot run commands
 * (run/runWithPhone/openProcess/openShell), runtime state and preparation, and skill sync/verification.
 * File operations still belong to SandboxPortImpl (see the file header).
 */
class ShiinaRunExecutor internal constructor(
    private val dirs: SandboxDirs,
    private val currentStatus: () -> SandboxStatus,
    private val dnsServers: () -> List<String>,
    /** Preparation done before every run (bring the skill directory in line with the bundled copy). */
    private val sync: suspend () -> Unit = {},
    /** Skill scripts bundled with the app (relative path under the skill directory -> content); both the manifest and the scripts follow it. */
    private val skillFiles: () -> Map<String, ByteArray> = { emptyMap() },
    /** Starts (or returns the in-flight) runtime preparation; null when no preparation is needed. */
    private val startPreparing: () -> Job? = { null },
    /** The user's network setting; when absent, the one in the ready state is used. */
    private val allowNetwork: (() -> Boolean)? = null,
    /** Network proxy (Settings > Network proxy); an empty string means none. Only passed to commands allowed to use the network. */
    private val proxy: () -> String = { "" },
    /** Bridge client script (installed to /usr/local/bin/shiina); when the APK does not have it, the one shipped in the rootfs is kept (see syncClientScript). */
    private val clientScript: () -> ByteArray? = { null },
    /** How much each workspace may take at most; a single file a command writes is capped by the same number. Read fresh on every run. */
    private val workspaceMax: () -> Long = { SANDBOX_WORKSPACE_MAX_BYTES },
    /** Environment variables carried by every command in this workspace (project level, see ProjectStore's env); they reach the sandbox only through the process environment. */
    private val workspaceEnv: (workspace: String) -> Map<String, String> = { emptyMap() },
    /** Called after a run finishes (the wiring uses it to invalidate the byte cache); openProcess/openShell do not call it. */
    private val onRunFinished: (workspace: String) -> Unit = {},
) {
    /**
     * Real-device wiring constructor: the directory and state are given by the caller (sharing the same [com.example.shiina.core.workspace.SandboxTree] with SandboxPortImpl).
     * When [allowNetwork] is absent it is taken from [SandboxState.networkAllowed] (whose default in turn falls back to the switch injected when the state was built).
     */
    constructor(
        context: Context,
        dirs: SandboxDirs,
        state: SandboxState,
        allowNetwork: (() -> Boolean)? = null,
        workspaceMaxBytes: () -> Long = { SANDBOX_WORKSPACE_MAX_BYTES },
        onRunFinished: (workspace: String) -> Unit = {},
    ) : this(
        // Refresh before reading: another instance may have finished the
        // install; its state flow is the only one it updates.
        dirs, { state.refresh(); state.status.value }, { dns(context) },
        sync = { SkillsSync.sync(dirs) { state.status.value is SandboxStatus.Ready } },
        skillFiles = { SkillsSync.bundled },
        startPreparing = { RuntimePreparer.ensure(context, retryFailed = true, dirs = dirs, state = state) },
        allowNetwork = allowNetwork ?: { state.networkAllowed },
        proxy = { SettingsPrefs.getNetworkProxy(context.applicationContext) ?: "" },
        workspaceMax = workspaceMaxBytes,
        clientScript = {
            try {
                context.applicationContext.assets.open("sandbox/shiina").use { it.readBytes() }
            } catch (e: Exception) {
                null
            }
        },
        workspaceEnv = { ws ->
            val store = try {
                ProjectStore.of(context.applicationContext)
            } catch (e: Exception) {
                null
            }
            when {
                store == null -> emptyMap()
                ws.startsWith("p:") -> store.find(ws.removePrefix("p:"))?.env.orEmpty()
                else -> store.projectOf(ws)?.let { store.find(it)?.env }.orEmpty()
            }
        },
        onRunFinished = onRunFinished,
    )

    fun workspaceMaxBytes(): Long =
        runCatching { workspaceMax() }.getOrDefault(SANDBOX_WORKSPACE_MAX_BYTES).coerceAtLeast(1L)

    /** The launcher's RLIMIT_FSIZE (per-file limit, MB); it matches the workspace limit, so one file can fill the whole workspace. */
    private fun maxFileMb(): Long = (workspaceMaxBytes() shr 20).coerceIn(1L, 1_048_576L)

    private fun dir(workspace: String): File = dirs.workspace(workspace)

    /** Environment variables carried by the workspace itself; when they cannot be read none are passed, and commands are not blocked. */
    private fun envOf(workspace: String): Map<String, String> = runCatching { workspaceEnv(workspace) }.getOrDefault(emptyMap())

    fun status(): SandboxStatus = currentStatus()

    fun networkAllowed(): Boolean = allowNetwork?.invoke() ?: (status() as? SandboxStatus.Ready)?.network == true

    suspend fun awaitReady(timeoutMs: Long): SandboxStatus {
        val s = status()
        if (s is SandboxStatus.Ready || s is SandboxStatus.Unsupported) return s
        val job = startPreparing() ?: return status()
        withTimeoutOrNull(timeoutMs) { job.join() }
        return status()
    }

    suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit): CommandResult = runWithPhone(workspace, argv, cwd, timeoutMs, onProgress, null)

    /**
     * A one-shot command. When [phone] is not null this implementation still runs it as-is, only without the phone bridge (see the file header: the bridge is not ported),
     * and logs one line; `shiina phone` inside the sandbox then fails for lack of the bridge environment variables rather than pretending to succeed.
     * [onProgress] is therefore never called (the progress channel exists only on the bridge).
     */
    suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit,
        phone: PhoneCommandHandler?): CommandResult {
        if (phone != null) {
            DiagLog.warn(TAG, "phone commands via the sandbox bridge are not available in this build; running without the bridge")
        }
        val network = (status() as? SandboxStatus.Ready)?.network == true
        // Re-check the caller's cwd: after normalisation it must still be inside the workspace
        val rel = cwd?.takeIf { it.isNotEmpty() }?.let { c ->
            val n = SandboxPaths.normalize(c)?.takeIf(SandboxPaths::isWritable)
                ?: throw SandboxError("path_outside_workspace", "cwd must be a directory inside /workspace.", recoverable = true)
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        }.orEmpty()
        // A skill script that failed to sync does not block the command: when it cannot run, run_bundled_script reports it as it is
        prepare()
        val timeoutSec = ((timeoutMs + 999) / 1000).coerceIn(1, 3600).toInt()
        // The permit is held from creating the directory until the command ends: the command writes into the workspace too, so a reset has to wait for it before deleting
        val o = dirs.tree.shared {
            val ws = withContext(Dispatchers.IO) {
                dir(workspace).also {
                    dirs.ensureBindSources(it)
                    syncClientScript()
                    // Create the cwd inside the workspace when missing (segment by segment, not following links); when it cannot be created, let PRoot report the error
                    rel.takeIf { c -> c.isNotEmpty() }?.let { c -> runCatching { dirs.gate.mkdirs(it, c) } }
                    if (network) writeResolvConf()
                }
            }
            val cmd = ProcRunner.argv(dirs, ws, rel, timeoutSec, network, standIns(), argv, maxFileMb = maxFileMb())
            // No bridge (ShiinaRunExecutor does not open SandboxBridge): SHIINA_BRIDGE/SHIINA_TOKEN are not passed, so there is no session to close when the command ends.
            launch(cmd, ProcRunner.env(dirs, null, null, workspace, if (network) proxy() else "", extra = envOf(workspace)), timeoutSec * 1000L + FALLBACK_GRACE_MS)
        }
        onRunFinished(workspace)
        val text = String(o.output, Charsets.UTF_8)
        if (o.exitCode == EXIT_LAUNCHER_ERROR) {
            val reason = text.trimEnd().lineSequence().lastOrNull().orEmpty()
            if (reason.startsWith("shiinarun: network isolation unavailable")) {
                throw SandboxError("sandbox_network_isolation_unavailable",
                    "The sandbox cannot cut off the network on this device, so commands are refused while network access is off. ($reason)")
            }
        }
        val timedOut = o.timedOut || launcherTimedOut(o.exitCode, o.durationMs, timeoutSec)
        return CommandResult(
            exitCode = if (o.timedOut) EXIT_TIMEOUT else o.exitCode, timedOut = timedOut,
            killedBySystem = !timedOut && o.exitCode == EXIT_SIGKILL, durationMs = o.durationMs,
            output = text, droppedBytes = o.droppedBytes, network = network,
        )
    }

    /**
     * Starts a long-lived stdio process in the sandbox. Like a one-shot command it prepares the runtime, creates the workspace and writes resolv.conf first; it offers no phone tool bridge
     * (a stdio server only gets its own stdin/stdout).
     *
     * While the process lives it holds a lease on the tree ([com.example.shiina.core.workspace.SandboxTree.lease]), not an ordinary shared one: operations that need exclusivity (swapping the rootfs, reset, clearing the workspace)
     * stop the process and reclaim the permit first, instead of being blocked for an hour by a server left open in one task; calling that process afterwards reports the connection as gone.
     * Creating the directory through start takes a short shared permit again, so an exclusive operation waits for that to finish before deleting, and after starting the permit is checked once more for revocation.
     */
    suspend fun openProcess(workspace: String, argv: List<String>, cwd: String?, environment: Map<String, String>): SandboxProcess {
        val network = (status() as? SandboxStatus.Ready)?.network == true
        val rel = cwd?.takeIf { it.isNotEmpty() }?.let { c ->
            val n = SandboxPaths.normalize(c)?.takeIf(SandboxPaths::isWritable)
                ?: throw SandboxError("path_outside_workspace", "cwd must be a directory inside /workspace.", recoverable = true)
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/')
        }.orEmpty()
        prepare()
        val started = java.util.concurrent.atomic.AtomicReference<Process?>(null)
        val lease = dirs.tree.lease(onRevoke = { started.get()?.let(::stopNow) })
        try {
            val process = dirs.tree.shared {
                val ws = withContext(Dispatchers.IO) {
                    dir(workspace).also {
                        dirs.ensureBindSources(it)
                        syncClientScript()
                        rel.takeIf { c -> c.isNotEmpty() }?.let { c -> runCatching { dirs.gate.mkdirs(it, c) } }
                        if (network) writeResolvConf()
                    }
                }
                val cmd = ProcRunner.argv(dirs, ws, rel, 3600, network, standIns(), argv, maxFileMb = maxFileMb())
                val env = ProcRunner.env(dirs, null, null, workspace, if (network) proxy() else "", extra = envOf(workspace) + environment)
                val p = withContext(launcherThread + NonCancellable) {
                    sandboxProcess(cmd, env, mergeStderr = false).start()
                }
                started.set(p)
                // When revocation lands between taking the lease and registering the process, onRevoke never saw it: stop it here
                if (lease.revoked) {
                    stopNow(p)
                    throw SandboxError("sandbox_busy", "The sandbox is being reset; try again later.", recoverable = true)
                }
                p
            }
            return SandboxProcessHandle(process, lease)
        } catch (e: Throwable) {
            started.get()?.let(::stopNow)
            lease.close()
            throw e
        }
    }

    suspend fun openShell(key: WorkspaceKey, cols: Int = 80, rows: Int = 24): SandboxShell = openShell(key.wire, cols, rows)

    /**
     * The terminal the user opens: a `/bin/sh` with a pseudo-terminal started in [workspace]. Same launcher as a one-shot command,
     * same workspace, same network state; no phone bridge and no time limit, ending when the user closes it or the tree lock is reclaimed.
     */
    suspend fun openShell(workspace: String, cols: Int, rows: Int): SandboxShell {
        val ready = status() as? SandboxStatus.Ready
            ?: throw SandboxError("sandbox_unavailable", "The Linux environment is not ready yet.", recoverable = true)
        if (freeBytes() < MIN_FREE_BYTES) {
            throw SandboxError("storage_low", "The phone has less than 500 MB free, so the terminal cannot open.", recoverable = false)
        }
        val network = ready.network
        val c = cols.coerceIn(1, 1000)
        val r = rows.coerceIn(1, 1000)
        prepare()
        val sizeFile = File(dirs.tmp, "pty-${java.util.UUID.randomUUID()}.size")
        val started = java.util.concurrent.atomic.AtomicReference<Process?>(null)
        val revoked = MutableStateFlow(false)
        val exited = CompletableDeferred<Int>()
        val lease = dirs.tree.lease(onRevoke = {
            revoked.value = true
            started.get()?.let(::stopNow)
        })
        try {
            val process = dirs.tree.shared {
                val ws = withContext(Dispatchers.IO) {
                    sizeFile.parentFile?.mkdirs()
                    sizeFile.writeText("$c $r")
                    dir(workspace).also {
                        dirs.ensureBindSources(it)
                        syncClientScript()
                        if (network) writeResolvConf()
                    }
                }
                val cmd = ProcRunner.argv(
                    dirs, ws, "", 0, network, standIns(), listOf("/bin/sh"),
                    pty = true, ptyCols = c, ptyRows = r, ptySizePath = sizeFile, maxFileMb = maxFileMb(),
                )
                val env = ProcRunner.env(dirs, null, null, workspace, if (network) proxy() else "", pty = true, extra = envOf(workspace))
                val p = withContext(launcherThread + NonCancellable) {
                    sandboxProcess(cmd, env, mergeStderr = true).start().also(started::set)
                }
                if (lease.revoked) {
                    stopNow(p)
                    throw SandboxError("sandbox_busy", "The sandbox is being reset; try again later.", recoverable = true)
                }
                p
            }
            thread(isDaemon = true, name = "shiina-terminal-wait") {
                val code = runCatching { process.waitFor() }.getOrDefault(-1)
                lease.close()
                synchronized(sizeFile) { runCatching { sizeFile.delete() } }
                exited.complete(code)
            }
            return SandboxShellHandle(process, exited, revoked.asStateFlow(), sizeFile)
        } catch (e: Throwable) {
            started.get()?.let(::stopNow)
            lease.close()
            runCatching { sizeFile.delete() }
            throw e
        }
    }

    private fun freeBytes(): Long = dirs.root.takeIf { it.exists() }?.usableSpace ?: dirs.root.parentFile?.usableSpace ?: 0L

    suspend fun prepare() {
        try { sync() } catch (e: CancellationException) { throw e } catch (e: Exception) { DiagLog.warn(TAG, "skill sync failed", e) }
    }

    private val bundledClient: ByteArray? by lazy(clientScript)

    /** The installed runtime version may not have changed even though the bridge client in the APK is newer. When the APK lacks this script, the one shipped in the rootfs is left untouched. */
    private fun syncClientScript() {
        val expected = bundledClient ?: return
        val rel = "usr/local/bin/shiina"
        val matches = runCatching {
            dirs.gate.openRead(dirs.rootfs, rel).use { it.size == expected.size.toLong() && it.read(0, expected.size).contentEquals(expected) }
        }.getOrDefault(false)
        if (!matches || !File(dirs.rootfs, rel).canExecute()) dirs.gate.replace(dirs.rootfs, rel, expected, mode = 493 /* 0755 */)
    }

    suspend fun verifyScript(skillPath: String, file: String): Boolean {
        val rel = "$skillPath/$file"
        val expected = skillFiles()[rel] ?: return false
        if (withContext(Dispatchers.IO) { SkillsSync.matches(dirs, rel, expected) }) return true
        prepare()
        return withContext(Dispatchers.IO) { SkillsSync.matches(dirs, rel, expected) }
    }

    /** Read the manifest bundled with the app: the copy inside the sandbox can be changed by commands and must not be trusted. */
    fun scriptManifest(skillPath: String): List<ScriptEntry> {
        val bytes = skillFiles()["$skillPath/scripts/manifest.json"] ?: return emptyList()
        return ScriptManifest.parse(bytes.toString(Charsets.UTF_8))
    }

    /**
     * The launcher's timeout exit code is 124, but the command itself may also exit with 124 and the launcher adds no mark of its own.
     * So only a 124 that ran out the whole limit (allowing for [TIMEOUT_SLACK_MS]) counts as a timeout; an early 124 is taken as the command's own exit code.
     */
    internal fun launcherTimedOut(exitCode: Int, durationMs: Long, timeoutSec: Int): Boolean =
        exitCode == EXIT_TIMEOUT && durationMs >= timeoutSec * 1000L - TIMEOUT_SLACK_MS

    private fun standIns(): List<String> = dirs.procStandIns.list()?.sorted().orEmpty()

    /** With networking on, write the current network's DNS into the rootfs: replace it wholesale through the gateway (anything in the rootfs can be changed by commands, so a symlink is simply replaced too). */
    private fun writeResolvConf() {
        val servers = runCatching(dnsServers).getOrNull().orEmpty().ifEmpty { FALLBACK_DNS }
        dirs.gate.replace(dirs.rootfs, "etc/resolv.conf", servers.joinToString("") { "nameserver $it\n" }.toByteArray())
    }

    internal companion object {
        internal fun dns(context: Context): List<String> {
            val cm = context.getSystemService(ConnectivityManager::class.java) ?: return emptyList()
            val lp = cm.getLinkProperties(cm.activeNetwork ?: return emptyList()) ?: return emptyList()
            return lp.dnsServers.mapNotNull { it.hostAddress }
        }

        /**
         * start() runs on the dedicated thread, everything else on IO threads: read output (1 MB cap) and wait for the end. Kill it if it is still running at [limitMs].
         * On coroutine cancellation send SIGTERM first (the launcher then clears the whole process tree), and SIGKILL when it is still there after [DESTROY_GRACE_MS].
         */
        internal suspend fun launch(
            cmd: List<String>, env: Map<String, String>, limitMs: Long,
            start: (ProcessBuilder) -> Process = ProcessBuilder::start,
        ): ProcOutcome {
            val begin = System.nanoTime()
            // Starting itself cannot be cancelled. When withContext hands the result back to an already-cancelled coroutine the result is dropped,
            // so the process is recorded inside the block: even a dropped result still knows what to kill
            var started: Process? = null
            try {
                withContext(launcherThread + NonCancellable) {
                    started = start(sandboxProcess(cmd, env, mergeStderr = true))
                }
            } catch (e: CancellationException) {
                started?.let(::abandon)
                throw e
            }
            val p = started!!
            // Read output on an ordinary thread: a blocking read cannot be cancelled, and inside a coroutine it would make cancellation wait forever
            val collector = OutputCollector(ProcRunner.OUTPUT_LIMIT)
            val reader = thread(isDaemon = true, name = "shiina-sandbox-output") { runCatching { p.inputStream.use(collector::drain) } }
            try {
                // Cancelled while starting: throw here so the catch below kills the process just started
                currentCoroutineContext().ensureActive()
                p.outputStream.close()
                val finished = runInterruptible(Dispatchers.IO) { p.waitFor(limitMs, TimeUnit.MILLISECONDS) }
                if (!finished) p.destroyForcibly()
                val code = runInterruptible(Dispatchers.IO) { p.waitFor() }
                // Normally the launcher clears the whole process tree before exiting and the pipes close; if descendants still hold a pipe, do not wait forever
                runInterruptible(Dispatchers.IO) { reader.join(READER_GRACE_MS) }
                // Descendants still hold a pipe: close our end so the reader thread ends too
                if (reader.isAlive) runCatching { p.inputStream.close() }
                val (bytes, dropped) = collector.snapshot()
                return ProcOutcome(code, bytes, dropped, !finished, (System.nanoTime() - begin) / 1_000_000)
            } catch (e: CancellationException) {
                abandon(p)
                throw e
            }
        }

        /** SIGTERM first (the launcher then clears the whole process tree), SIGKILL when it is still there after [DESTROY_GRACE_MS]. */
        private fun abandon(p: Process) {
            p.destroy()
            reapAsync(p, "shiina-sandbox-reaper")
        }
    }
}

/** ProcessBuilder for sandbox processes: it uses only [env] (Shiina's own is not inherited); with [mergeStderr] stderr is merged into stdout. */
private fun sandboxProcess(cmd: List<String>, env: Map<String, String>, mergeStderr: Boolean): ProcessBuilder =
    ProcessBuilder(cmd).redirectErrorStream(mergeStderr).apply {
        environment().clear()
        environment().putAll(env)
    }

/**
 * A separate daemon thread [name] backs it up: SIGKILL if [p] has not exited within [DESTROY_GRACE_MS], then call [after] (on success or failure).
 * No SIGTERM is sent: the caller decides the order (the terminal arms the backstop before destroying).
 */
private fun reapAsync(p: Process, name: String, after: () -> Unit = {}) {
    thread(isDaemon = true, name = name) {
        try {
            if (!p.waitFor(DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)) p.destroyForcibly()
        } finally {
            after()
        }
    }
}

/** SIGTERM the launcher first (it clears the whole process tree), SIGKILL if it has not exited within [DESTROY_GRACE_MS]; block until the process is gone. */
private fun stopNow(p: Process) {
    runCatching { p.outputStream.close() }
    p.destroy()
    if (!p.waitFor(DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)) {
        p.destroyForcibly()
        p.waitFor(DESTROY_GRACE_MS, TimeUnit.MILLISECONDS)
    }
}

/** The long-lived process of [ShiinaRunExecutor.openProcess]: on close SIGTERM the launcher first (it clears the whole process tree), then a backstop SIGKILL, and hand the lease back. */
private class SandboxProcessHandle(
    private val process: Process,
    private val lease: com.example.shiina.core.workspace.SandboxTree.Lease,
) : SandboxProcess {
    override val stdin: java.io.OutputStream get() = process.outputStream
    override val stdout: java.io.InputStream get() = process.inputStream
    override val stderr: java.io.InputStream get() = process.errorStream

    override fun awaitExit(timeoutMs: Long): Int? =
        if (process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) process.exitValue() else null

    override fun close() {
        runCatching { process.outputStream.close() }
        runCatching { process.destroy() }
        // Hand the lease back only once the process tree has fully exited: a process still writing the workspace must not collide with a reset (a reset reclaims first and stops the process itself, without waiting here)
        reapAsync(process, "shiina-sandbox-stdio-reaper") { lease.close() }
        runCatching { process.inputStream.close() }
        runCatching { process.errorStream.close() }
    }
}

/** On close SIGTERM the launcher, then a backstop SIGKILL. The waiting thread hands the lease back once the process exits. */
private class SandboxShellHandle(
    private val process: Process,
    override val exited: Deferred<Int>,
    override val revoked: StateFlow<Boolean>,
    private val sizeFile: File,
) : SandboxShell {
    override val input: java.io.OutputStream get() = process.outputStream
    override val output: java.io.InputStream get() = process.inputStream

    override fun resize(cols: Int, rows: Int) {
        if (cols !in 1..1000 || rows !in 1..1000) return
        synchronized(sizeFile) {
            if (process.isAlive) runCatching { sizeFile.writeText("$cols $rows") }
        }
    }

    override fun close() {
        // Android's destroy() signals the process before closing its pipes, but it can
        // still wait on a writer during stream cleanup. Arm the watchdog before calling it.
        reapAsync(process, "shiina-terminal-reaper")
        runCatching { process.destroy() }
        runCatching { process.outputStream.close() }
        runCatching { process.inputStream.close() }
    }
}
