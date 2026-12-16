package com.example.shiina.core.cap.sandbox

import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import com.example.shiina.core.learn.knowledge.ScriptEntry
import com.example.shiina.core.workspace.SandboxError
import com.example.shiina.core.workspace.WorkspaceFileGate
import com.example.shiina.core.workspace.SandboxTree
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** When a sandbox command requests phone tools, hand back to this task's action entry. */
fun interface PhoneCommandHandler {
    suspend fun call(tool: String, args: JsonObject): JsonObject
}

sealed interface SandboxStatus {
    data class Unsupported(val reason: String) : SandboxStatus
    data object NotInstalled : SandboxStatus
    data class Installing(val percent: Int, val step: String) : SandboxStatus
    data class Ready(val network: Boolean) : SandboxStatus
    data class Broken(val reason: String) : SandboxStatus
}

/** Default tier for a single workspace cap (4 GiB); the settings default tier and attachment-import default cap both read this one value. */
const val SANDBOX_WORKSPACE_MAX_BYTES = 4L shl 30

/** The Agent's only entry into the Linux sandbox; all paths are sandbox paths ([SandboxPaths]). */
interface SandboxPort {
    val folderFiles: FolderFiles? get() = null

    /** The sandbox tree lock: all workspace writes happen under its permission. */
    val tree: SandboxTree

    fun status(): SandboxStatus

    /** Whether the user allows sandbox networking (known even before the runtime is ready); defaults to the ready state's value. */
    fun networkAllowed(): Boolean = (status() as? SandboxStatus.Ready)?.network == true

    /** [cwd]: relative path under `/workspace`, null means `/workspace` itself. */
    suspend fun run(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long, onProgress: (String) -> Unit): CommandResult

    /**
     * Start one long-lived command (stdio MCP server) wired straight to the process's stdin/stdout/stderr. Unsupported by default;
     * implementations must confine the process to the sandbox, never granting app-private directories. [environment] holds explicit extra environment
     * (secrets enter via here, not argv); implementations merge by allowlist and inherit no host/app environment.
     */
    suspend fun openProcess(workspace: String, argv: List<String>, cwd: String? = null, environment: Map<String, String> = emptyMap()): SandboxProcess =
        throw SandboxError("sandbox_stdio_unsupported", "This device cannot run stdio MCP servers.", recoverable = true)

    /**
     * A user-opened terminal: a shell with a pseudo-terminal in [workspace]. It belongs to no task, never passes through the model,
     * and writes no run record; it runs under the then-current networking setting like [run]. Unsupported by default.
     */
    suspend fun openShell(workspace: String, cols: Int = 80, rows: Int = 24): SandboxShell =
        throw SandboxError("sandbox_shell_unsupported", "This device cannot open a terminal.", recoverable = true)

    /** When the current task provides a phone-tool entry, commands may call through the bridge; legacy implementations may still implement only [run]. */
    suspend fun runWithPhone(workspace: String, argv: List<String>, cwd: String?, timeoutMs: Long,
        onProgress: (String) -> Unit, phone: PhoneCommandHandler?): CommandResult =
        run(workspace, argv, cwd, timeoutMs, onProgress)

    /** Host file for a sandbox path; null when out of bounds (including symlinks pointing outside) or, for [forWrite], outside the workspace. Judgment only; reads/writes go through [files]. */
    fun hostPath(workspace: String, sandboxPath: String, forWrite: Boolean): File?

    /** All host-side sandbox file IO passes here: open once, validate on the handle, then read/write on that handle. */
    val files: WorkspaceFileGate

    /** Normalized sandbox path -> (host root, relative path), handed to [files]; skill directories are read-only, out-of-bounds is null. Creates the workspace directory if missing. */
    fun hostRoot(workspace: String, normalized: String, forWrite: Boolean): Pair<File, String>?

    /** Save to the phone's "Download/Shiina" and return "Download/Shiina/<name>". */
    suspend fun share(file: File, name: String): String

    fun freeBytes(): Long
    fun workspaceBytes(workspace: String): Long

    /**
     * Maximum size of one workspace (Settings > Task runs > Single-workspace cap). Single files sandbox commands may write are also bounded by it,
     * so producing a workspace file as large as the cap is allowed. Default [SANDBOX_WORKSPACE_MAX_BYTES].
     */
    fun workspaceMaxBytes(): Long = SANDBOX_WORKSPACE_MAX_BYTES

    /**
     * Store full output to /workspace/.shiina/out-<n>.txt and return the sandbox path. Created via [files] (.shiina swapped for a link etc. throws, writing nothing).
     */
    fun saveOutput(workspace: String, text: String): String

    /** [skillPath]: a skill directory under `/opt/shiina/skills` (relative path); reads the app-bundled manifest, empty when absent. */
    fun scriptManifest(skillPath: String): List<ScriptEntry>

    /**
     * When the runtime is not ready (first-launch unpacking or not started): start preparing and wait, at most [timeoutMs]; return the resulting state.
     * Unsupported devices and failed preparation return promptly. The default implementation does not wait.
     */
    suspend fun awaitReady(timeoutMs: Long): SandboxStatus = status()

    /** Reconcile `/opt/shiina/skills` to the app-bundled copy: extras, missing, and modified entries are re-synced. Failures are only recorded, never thrown. */
    suspend fun prepare() {}

    /** [file] under [skillPath] is byte-identical to the bundled copy; if not, re-sync once and re-check, still different means false. */
    suspend fun verifyScript(skillPath: String, file: String): Boolean = true
}

/** The long-lived process returned by [SandboxPort.openProcess]; closing ends the whole process tree. */
interface SandboxProcess : Closeable {
    val stdin: OutputStream
    val stdout: InputStream
    val stderr: InputStream

    /** Wait at most [timeoutMs] for process exit (0 means no wait), returning the exit code; still running or unknown means null. */
    fun awaitExit(timeoutMs: Long): Int? = null
}

/**
 * User terminal session: [input] writes to the shell's stdin, [output] is merged stdout+stderr output.
 * Closing ends the whole process tree; [revoked] turns true when the tree lock is reset/cleaned and reclaimed.
 */
interface SandboxShell : Closeable {
    val input: OutputStream
    val output: InputStream

    /** Shell exit code; killed by a signal is 128 + signal. */
    val exited: Deferred<Int>

    /** True once reclaimed by [SandboxTree]'s exclusive permit (reset, workspace clearing). */
    val revoked: StateFlow<Boolean>

    /** Resize the window; unsupported implementations do nothing. */
    fun resize(cols: Int, rows: Int) {}
}
