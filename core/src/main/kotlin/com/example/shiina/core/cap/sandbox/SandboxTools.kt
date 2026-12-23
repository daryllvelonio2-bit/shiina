package com.example.shiina.core.cap.sandbox

import com.example.shiina.core.tool.okObj
import com.example.shiina.core.tool.fail
import com.example.shiina.core.model.Part
import com.example.shiina.core.workspace.DeviceFileSearchQuery
import com.example.shiina.core.workspace.DeviceFileImport
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.SubActions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.security.MessageDigest
import java.util.regex.PatternSyntaxException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.name
import kotlin.io.path.relativeTo
import com.example.shiina.core.tool.ArgError
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.ToolIndex
import com.example.shiina.core.tool.OutputClip
import com.example.shiina.core.workspace.GatedFile
import com.example.shiina.core.workspace.SandboxError
import com.example.shiina.core.learn.knowledge.ScriptManifest
import com.example.shiina.core.learn.skills.ImportedSkillNote
import com.example.shiina.core.learn.skills.SkillDeps
import com.example.shiina.core.workspace.WorkspaceFileGate
import com.example.shiina.core.workspace.SandboxPaths

private const val MB = 1L shl 20
private const val GB = 1L shl 30
internal const val DEFAULT_TIMEOUT_SEC = 60
/** Deadline for installing an imported skill's dependencies before its first script run (big packages like LibreOffice download hundreds of MB). */
private const val INSTALL_TIMEOUT_MS = 900_000L
/** Dependency combos already satisfied in this process: never re-checked. */
private val preparedNeeds: MutableSet<Set<String>> = java.util.Collections.synchronizedSet(HashSet())
internal const val MAX_READ_BYTES = 262_144
/** How long tools may wait for the runtime (first-launch unpacking takes a minute or two). */
internal const val PREPARE_WAIT_MS = 120_000L
private const val MIN_FREE = 500 * MB
/** Permission bits for new files, matching device openWrite creation (0600). */
private const val NEW_FILE_MODE = 384
private val PERM_BITS = mapOf(
    PosixFilePermission.OWNER_READ to 0x100,
    PosixFilePermission.OWNER_WRITE to 0x80,
    PosixFilePermission.OWNER_EXECUTE to 0x40,
    PosixFilePermission.GROUP_READ to 0x20,
    PosixFilePermission.GROUP_WRITE to 0x10,
    PosixFilePermission.GROUP_EXECUTE to 0x8,
    PosixFilePermission.OTHERS_READ to 0x4,
    PosixFilePermission.OTHERS_WRITE to 0x2,
    PosixFilePermission.OTHERS_EXECUTE to 0x1,
)
private const val DEFAULT_READ = 65_536
private const val MAX_WRITE = MB
private const val MAX_IMAGE = 5 * MB
private const val MAX_SCRIPT_ARGS = 50
private const val MAX_MATCHES = 100
private const val MATCH_TEXT = 300
/** Search skips files larger than this. */
private const val SEARCH_FILE_MAX = 8 * MB
/** Files larger than this get no sha256 from read_file, and line reads and edit_file refuse them. */
private const val HASH_MAX = 16 * MB
private const val DEFAULT_LINES = 200
internal const val MAX_LINES = 5000
private const val DEFAULT_LIST = 200
internal const val MAX_LIST = 1000
private const val DEFAULT_JOB_READ = 16_384
internal const val MAX_JOB_READ = 65_536

private val IMAGE_TYPES = mapOf("png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "webp" to "image/webp")
private val KNOWN_TYPES = IMAGE_TYPES + mapOf(
    "gif" to "image/gif", "pdf" to "application/pdf", "zip" to "application/zip", "gz" to "application/gzip",
    "mp3" to "audio/mpeg", "mp4" to "video/mp4", "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
)

private const val NOTE_NETWORK_ON = "Network access for the sandbox was turned on since your last sandbox call."
private const val NOTE_NETWORK_OFF = "Network access for the sandbox was turned off since your last sandbox call; commands can no longer reach the internet."
private const val OUTSIDE = "Paths must stay inside /workspace (or /opt/shiina/skills for reading); links that lead outside are refused."
private const val HINT_TRUNCATED = "The output was clipped to its head and tail. The full output is in fullOutputPath; read it with read_file (offset/limit)."
private const val HINT_DROPPED = "Only the first 1 MB of output was kept. Write large output to a file instead of printing it."
private const val HINT_TIMED_OUT = "The command hit its time limit and was stopped. Use a larger timeoutSec (up to 600) or do less per command."
private const val HINT_KILLED = "Killed by the system (out of memory): the system killed the command, most likely for lack of memory. Use a lighter approach (smaller inputs, process in parts)."
private fun hintWorkspaceBig(warnBytes: Long, maxBytes: Long): String =
    "The workspace uses more than ${capacity(warnBytes)}; delete files you no longer need (over ${capacity(maxBytes)}, writing is refused)."

/** Display value of the cap: whole GB as "N GB", otherwise rounded up to MB (setting tiers are whole GB). */
private fun capacity(bytes: Long): String =
    if (bytes >= GB && bytes % GB == 0L) "${bytes / GB} GB" else "${(bytes + MB - 1) / MB} MB"

/** Execution of the sandbox tools; file tools read/write host directories directly from Kotlin, spawning no sandbox process. */
/** search_files caps: maximum files searched, bytes read, and time spent. */
internal data class SearchLimits(val maxFiles: Int = 5000, val maxBytes: Long = 64 * MB, val timeMs: Long = 10_000)

private class SearchTimeout : RuntimeException(null, null, false, false)

/** The regex checks the clock per character read: a pathological regex (catastrophic backtracking) stops at the deadline. */
private class Deadlined(private val s: CharSequence, private val deadline: Long) : CharSequence {
    override val length get() = s.length
    override fun get(index: Int): Char {
        if (System.nanoTime() > deadline) throw SearchTimeout()
        return s[index]
    }
    override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = Deadlined(s.subSequence(startIndex, endIndex), deadline)
    override fun toString() = s.toString()
}

internal class SandboxTools(
    private val sandbox: SandboxPort,
    private val workspace: () -> String,
    private val search: SearchLimits = SearchLimits(),
    private val onCommand: (String) -> Unit = {},
    private val onProgress: (String) -> Unit = {},
    /** While the runtime is not ready and tools wait for it (the task card shows "Preparing"). */
    private val onPreparing: () -> Unit = {},
    /** When a skill script starts (arguments: skill dir/script and args); without it, report as a plain command. */
    private val onScript: ((String) -> Unit)? = null,
    private val prepareWaitMs: Long = PREPARE_WAIT_MS,
    private val folderAccess: Boolean = false,
    private val folderFileImporter: FolderFileImporter? = null,
    /** Cross-workspace branch gate (consent + branch wires); null = own workspace only. */
    private val gate: WorkspaceGate? = null,
) {
    /** Tools are offered when the device supports them: the runtime prepares in the background at first launch, and calls wait for it. */
    fun available(): Boolean = sandbox.status() !is SandboxStatus.Unsupported

    /**
     * Resolve the effective workspace wire for one tool call: the optional
     * `workspace` arg (wire or friendly name — the app gate resolves names)
     * through [gate]; absent arg = this task's own workspace. Null = refused
     * (the refusal ToolExecution is [gateRefusal]).
     */
    suspend fun resolveFor(a: Args, ctx: ToolContext, mutating: Boolean): String? {
        val target = a.str("workspace", max = 200)
        if (target.isNullOrBlank()) return workspace()
        val g = gate ?: return workspace()
        return when (val r = g.resolve(target.trim(), mutating, ctx.ask)) {
            is WorkspaceResolution.Allowed -> r.wire
            is WorkspaceResolution.Refused -> {
                lastGateRefusal = r.message
                null
            }
        }
    }

    /** Refusal execution for the last [resolveFor] refusal. */
    fun gateRefusal(): ToolExecution = fail(
        "workspace_access_denied",
        lastGateRefusal ?: "Access to that workspace was refused.",
        recoverable = true,
    )

    private var lastGateRefusal: String? = null

    /** Journal a committed branch mutation (no-op outside branch wires). */
    internal fun journalBranchMutation(ws: String, event: String) {
        if (!ws.startsWith("br:")) return
        val rest = ws.removePrefix("br:")
        val target = rest.substringBeforeLast(":")
        gate?.onBranchMutation(target, event)
    }

    /** The sandbox directory's tree lock. */
    val tree get() = sandbox.tree

    /** Run [op] in this task's workspace once the runtime is ready; note separately in the result if networking changed mid-task. */
    suspend fun run(op: suspend SandboxTools.(ws: String, ready: SandboxStatus.Ready) -> ToolExecution): ToolExecution {
        var status = sandbox.status()
        println("DIAG2 run() status=" + status + " port=" + System.identityHashCode(sandbox))
        if (status !is SandboxStatus.Ready && status !is SandboxStatus.Unsupported) {
            onPreparing()
            status = sandbox.awaitReady(prepareWaitMs)
        }
        val ready = status as? SandboxStatus.Ready ?: return fail("sandbox_unavailable",
            if (status is SandboxStatus.Unsupported) "These tools are not supported on this device. Do the task without them."
            else "The Linux environment is not ready yet (${describe(status)}). Try again in a minute, or do the task without these tools.",
            recoverable = status !is SandboxStatus.Unsupported)
        val ws = workspace()
        val result = try { op(ws, ready) } catch (e: SandboxError) {
            fail(e.code, e.message ?: e.code, e.recoverable)
        }
        // The user toggled networking in settings mid-task: say so in the next sandbox tool result, so the model does not act on stale state.
        val before = lastNetwork
        lastNetwork = ready.network
        if (before == null || before == ready.network) return result
        val note = if (ready.network) NOTE_NETWORK_ON else NOTE_NETWORK_OFF
        return ToolExecution(JsonObject(result.content + ("networkNote" to JsonPrimitive(note))), changed = result.changed,
            outcome = result.outcome, frame = result.frame, images = result.images, record = result.record, screenElements = result.screenElements)
    }

    val foldersAvailable get() = folderAccess && available() && sandbox.folderFiles != null
    val folderImportAvailable get() = foldersAvailable && folderFileImporter != null
    private fun folders(): FolderFiles = sandbox.folderFiles?.takeIf { folderAccess && available() }
        ?: throw SandboxError("folder_access_denied", "Folder access is unavailable for this task.", true)

    suspend fun searchFolders(query: DeviceFileSearchQuery) = folders().search(query)

    suspend fun importFolderFile(path: String): DeviceFileImport {
        val importer = folderFileImporter?.takeIf { foldersAvailable }
            ?: throw SandboxError("folder_access_denied", "Folder import is unavailable for this task.", true)
        return importer.importFile(path, workspace())
    }

    internal fun listFolders(a: Args): ToolExecution {
        val path = a.str("path", max = 4096)
        val page = folders().list(path)
        return ToolExecution(okObj {
            put("entries", JsonArray(page.entries.map { e -> buildJsonObject {
                put("path", e.path); put("name", e.name); put("isDirectory", e.directory); put("writable", e.writable)
                e.size?.let { put("size", it) }
                e.displayLocation?.let { put("displayLocation", it) }
            } }))
            put("truncated", page.truncated)
            if (page.entries.isEmpty() && !page.truncated && (path == null || path == "/folders"))
                put("hint", "To grant a folder, use Shiina settings > Device folders.")
        })
    }

    private fun readFolder(a: Args, path: String): ToolExecution {
        val bytes = folders().read(path)
        val offset = a.int("offset", 0, Int.MAX_VALUE) ?: 0
        val limit = a.int("limit", 1, MAX_READ_BYTES) ?: DEFAULT_READ
        val chunk = bytes.copyOfRange(offset.coerceAtMost(bytes.size), (offset.toLong() + limit).coerceAtMost(bytes.size.toLong()).toInt())
        var skip = 0
        if (offset > 0) while (skip < 3 && skip < chunk.size && (chunk[skip].toInt() and 0xC0) == 0x80) skip++
        val (content, used) = decodeUtf8(chunk, skip, offset.toLong() + chunk.size >= bytes.size)
            ?: return notText(path, bytes.size.toLong(), "application/octet-stream", "Only UTF-8 text is supported in granted folders.")
        val next = offset.toLong() + skip + used
        return ToolExecution(okObj {
            put("path", path); put("size", bytes.size); put("offset", offset); put("content", content)
            put("sha256", FolderFiles.hash(bytes)); put("eof", next >= bytes.size)
            if (next < bytes.size) put("nextOffset", next)
        })
    }

    private fun writeFolder(a: Args, path: String, bytes: ByteArray, append: Boolean, expected: String? = a.str("expectedSha256", max = 64)): ToolExecution {
        if (bytes.size > FolderFiles.MAX_BYTES) return fail("file_too_large", "Granted-folder text files are limited to 1 MiB.")
        if (decodeUtf8(bytes, 0, true) == null) return fail("not_text", "Only UTF-8 text is supported in granted folders.")
        val saved = folders().write(path, bytes, expected, append)
        return ToolExecution(okObj {
            put("path", path); put("bytesWritten", bytes.size); put("size", saved.size); put("sha256", FolderFiles.hash(saved))
        })
    }

    private var lastNetwork: Boolean? = null

    /** This task's background commands; the capability stops them all at task end. */
    internal val jobs = SandboxJobs()

    private fun describe(s: SandboxStatus) = when (s) {
        is SandboxStatus.Unsupported -> "not supported on this device: ${s.reason}"
        SandboxStatus.NotInstalled -> "not installed"
        is SandboxStatus.Installing -> "installing, ${s.percent}%"
        is SandboxStatus.Broken -> "broken: ${s.reason}"
        is SandboxStatus.Ready -> "ready"
    }

    internal suspend fun runCommand(a: Args, ws: String, callId: String = "sandbox", sub: SubActions? = null, tools: ToolIndex? = null): ToolExecution {
        val command = a.str("command", max = 20_000)!!
        val timeout = a.int("timeoutSec", 1, 600) ?: DEFAULT_TIMEOUT_SEC
        val cwd = a.str("cwd", max = 1000)?.let { raw ->
            val n = SandboxPaths.normalize(raw)?.takeIf(SandboxPaths::isWritable) ?: return outside()
            n.removePrefix(SandboxPaths.WORKSPACE).trimStart('/').ifEmpty { null }
        }
        storageLow()?.let { return it }
        if (a.bool("background", false)) return startJob(command, ws, cwd)
        onCommand(command)
        journalBranchMutation(ws, "run_command ${command.take(120)}")
        return commandResult(sandbox.runWithPhone(ws, listOf("/bin/sh", "-lc", command), cwd, timeout * 1000L, onProgress,
            phoneHandler(callId, sub, tools)), ws)
    }

    /** Start a background command: return the jobId at once, [SandboxJobs] collects output; no phone bridge, and excluded from foreground cumulative runtime. */
    private suspend fun startJob(command: String, ws: String, cwd: String?): ToolExecution {
        if (jobs.full()) return fail("too_many_jobs", "At most $MAX_JOBS background commands can run at once in a task. Stop one with job_stop or wait for one to finish.")
        onCommand(command)
        val process = try {
            sandbox.openProcess(ws, listOf("/bin/sh", "-lc", command), cwd)
        } catch (e: SandboxError) {
            if (e.code == "sandbox_stdio_unsupported") return fail("background_unsupported", "This device cannot run background commands; run it in the foreground instead.")
            throw e
        }
        val job = jobs.add(command, process)
        return ToolExecution(okObj {
            put("jobId", job.id); put("status", job.status); put("background", true)
            put("hint", "Check it with job_status or job_output (pass the previous nextOffset as offset); stop it with job_stop. It is stopped when the task ends.")
        })
    }

    private fun jobArg(a: Args) = a.str("jobId", max = 100)

    private fun noJob(id: String?) = fail("job_not_found", "There is no background command $id in this task; job_status without jobId lists them.")

    private fun JsonObjectBuilder.jobFields(j: SandboxJobs.Job) {
        put("jobId", j.id); put("status", j.status); put("runtimeMs", j.runtimeMs)
        j.exitCode?.let { put("exitCode", it) }
        put("outputBytes", j.totalBytes)
    }

    internal fun jobStatus(a: Args): ToolExecution {
        val id = jobArg(a) ?: return ToolExecution(okObj {
            put("jobs", JsonArray(jobs.all().map { j -> buildJsonObject { jobFields(j); put("command", j.command.take(200)) } }))
        })
        val j = jobs.get(id) ?: return noJob(id)
        return ToolExecution(okObj { jobFields(j); put("command", j.command.take(200)) })
    }

    internal fun jobOutput(a: Args): ToolExecution {
        val id = jobArg(a)!!
        val j = jobs.get(id) ?: return noJob(id)
        val offset = (a.int("offset", 0, Int.MAX_VALUE) ?: 0).toLong()
        val limit = a.int("limit", 1, MAX_JOB_READ) ?: DEFAULT_JOB_READ
        a.int("waitSec", 0, 30)?.takeIf { it > 0 }?.let { j.await(offset, it * 1000L) }
        val running = j.running
        val (bytes, from) = j.read(offset, limit)
        val total = j.totalBytes
        // Starting mid-character (the head was dropped): skip leftover bytes; not reaching EOF leaves the trailing partial character for next time.
        var skip = 0
        if (from > offset) while (skip < 3 && skip < bytes.size && (bytes[skip].toInt() and 0xC0) == 0x80) skip++
        val end = maxOf(if (!running && from + bytes.size >= total) bytes.size else utf8Complete(bytes), skip)
        val text = String(bytes, skip, end - skip, Charsets.UTF_8)
        val next = from + end
        return ToolExecution(okObj {
            jobFields(j)
            put("offset", from); put("output", text); put("nextOffset", next)
            if (from > offset) put("skippedBytes", from - offset)
            put("eof", !running && next >= total)
        })
    }

    internal fun jobStop(a: Args): ToolExecution {
        val id = jobArg(a)!!
        val j = jobs.get(id) ?: return noJob(id)
        j.stop()
        return ToolExecution(okObj { jobFields(j) })
    }

    internal suspend fun runScript(a: Args, ws: String, network: Boolean, callId: String = "script", sub: SubActions? = null, tools: ToolIndex? = null): ToolExecution {
        val source = a.str("source", max = 300)!!
        val script = a.str("script", max = 500)!!
        val args = scriptArgs(a.o["args"])
        val timeout = a.int("timeoutSec", 1, 600) ?: DEFAULT_TIMEOUT_SEC
        val skillDir = SandboxPaths.normalize(source, SandboxPaths.SKILLS)?.takeIf { it.startsWith("${SandboxPaths.SKILLS}/") }
            ?: return unavailable("source must be a directory under ${SandboxPaths.SKILLS}, e.g. skills/documents.")
        val path = SandboxPaths.normalize(script, skillDir)?.takeIf { it.startsWith("$skillDir/") }
            ?: return unavailable("script must be a path inside the source directory, e.g. scripts/tool.py.")
        val skillRel = skillDir.removePrefix("${SandboxPaths.SKILLS}/")
        val rel = path.removePrefix("$skillDir/")
        // Manifest file paths are skill-dir-relative; a bare filename (relative to scripts/) is also accepted.
        // First reconcile the skill dir to the bundled copy: new scripts from app updates work instantly, modified ones are restored.
        sandbox.prepare()
        val entry = sandbox.scriptManifest(skillRel).firstOrNull { it.file == rel || "scripts/${it.file}" == rel }
            ?: return unavailable("$rel is not listed as a runnable script of $skillRel (knowledge_read or skill_read lists its scripts).")
        val interpreter = entry.interpreter ?: ScriptManifest.interpreterFor(rel)
            ?: return unavailable("only .py, .mjs, .js, .sh and .bash scripts can be run.")
        val (runnable, why) = ScriptManifest.effectiveRunnable(entry, network)
        if (!runnable) return unavailable("$rel is not runnable now: $why.")
        if (sandbox.hostPath(ws, path, forWrite = false)?.isFile != true) return unavailable("$rel is missing from the source directory.")
        storageLow()?.let { return it }
        // Imported skills: install their needed programs/libraries on first run (already installed in this process are not re-checked).
        val installs = entry.needs.filter { n -> listOf("apk:", "py:", "npm:").any(n::startsWith) }
        if (skillRel.startsWith("${ImportedSkillNote.DIR}/") && installs.isNotEmpty() && installs.toSet() !in preparedNeeds) {
            onProgress("preparing what $skillRel needs")
            val r = sandbox.run(ws, listOf("/bin/sh", "-c", SkillDeps.installScript(installs)), null, INSTALL_TIMEOUT_MS, onProgress)
            if (r.exitCode == 0) preparedNeeds += installs.toSet()
            else {
                val missing = r.output.lineSequence().firstOrNull { it.startsWith("MISSING:") }?.removePrefix("MISSING:")?.trim()
                return unavailable("could not install what $rel needs" + (missing?.let { " ($it)" } ?: "") + ". " +
                    (if (!network) ScriptManifest.NEEDS_NETWORK + ", then try again." else "Tell the user; the script was not run."))
            }
        }
        // /opt/shiina/skills is writable inside the sandbox (PRoot binds writable), so byte-verify against the bundled copy before running.
        if (!sandbox.verifyScript(skillRel, rel)) return unavailable("$rel differs from the copy that comes with Shiina and could not be restored, so it was not run.")
        (onScript ?: onCommand)((listOf("$skillRel/$rel") + args).joinToString(" "))
        return commandResult(sandbox.runWithPhone(ws, listOf(interpreter, path) + args, null, timeout * 1000L, onProgress,
            phoneHandler(callId, sub, tools)), ws)
    }

    /** Which tools are callable is declared by the tools themselves ([com.example.shiina.core.tool.ToolInfo.sandboxCallable]); with no tool table, none are callable. */
    private fun phoneHandler(callId: String, sub: SubActions?, tools: ToolIndex?): PhoneCommandHandler? = sub?.let { runner ->
        val sequence = AtomicInteger()
        PhoneCommandHandler { requested, args ->
            val tool = when (requested.removePrefix("phone_")) {
                "type" -> "phone_type_text"
                "clear" -> "phone_clear_text"
                "key" -> "phone_press_key"
                "launch" -> "phone_launch_app"
                "dump" -> "phone_list_elements"
                else -> "phone_${requested.removePrefix("phone_")}"
            }
            if (tools?.get(tool)?.sandboxCallable != true) buildJsonObject { put("ok", false); put("error", "unknown_phone_command") }
            else runner.run(Part.ToolCall("$callId.phone${sequence.incrementAndGet()}", tool, args.toString())).content
        }
    }

    private fun scriptArgs(v: kotlinx.serialization.json.JsonElement?): List<String> {
        if (v == null || v is JsonNull) return emptyList()
        if (v !is JsonArray) throw ArgError("args", "must be an array of strings")
        if (v.size > MAX_SCRIPT_ARGS) throw ArgError("args", "must have at most $MAX_SCRIPT_ARGS items")
        return v.map { e ->
            val p = e as? JsonPrimitive
            if (p == null || !p.isString || p.content.length > 10_000) throw ArgError("args", "items must be strings up to 10000 characters")
            p.content
        }
    }

    private fun storageLow(): ToolExecution? =
        if (sandbox.freeBytes() < MIN_FREE) fail("storage_low", "The phone has less than 500 MB free, so sandbox commands are refused. Tell the user to free up space.", recoverable = false)
        else null

    private suspend fun commandResult(r: CommandResult, ws: String): ToolExecution {
        val (shown, clipped) = OutputClip.clip(r.output)
        val truncated = clipped || r.droppedBytes > 0
        // Still deliver the result even when full output cannot be stored.
        val full = if (clipped) runCatching { sandbox.tree.shared { sandbox.saveOutput(ws, r.output) } }.getOrNull() else null
        val hints = listOfNotNull(
            HINT_TIMED_OUT.takeIf { r.timedOut },
            HINT_KILLED.takeIf { r.killedBySystem },
            HINT_TRUNCATED.takeIf { full != null },
            HINT_DROPPED.takeIf { r.droppedBytes > 0 },
            workspaceHint(ws),
        )
        return ToolExecution(buildJsonObject {
            put("ok", r.exitCode == 0 && !r.timedOut)
            put("exitCode", r.exitCode); put("timedOut", r.timedOut); put("killedBySystem", r.killedBySystem)
            put("durationMs", r.durationMs); put("output", shown); put("outputTruncated", truncated)
            full?.let { put("fullOutputPath", it) }
            if (r.droppedBytes > 0) put("droppedBytes", r.droppedBytes)
            put("network", if (r.network) "on" else "off")
            if (hints.isNotEmpty()) put("hint", hints.joinToString(" "))
        })
    }

    /** Warn to clean up at half the settings cap; the cap itself comes from Settings > Task runs > Single-workspace cap. */
    private fun workspaceHint(ws: String): String? {
        val max = sandbox.workspaceMaxBytes()
        val warn = max / 2
        return hintWorkspaceBig(warn, max).takeIf { sandbox.workspaceBytes(ws) > warn }
    }

    /** Refuse writes past the settings workspace cap (shared by write_file/edit_file); null when under. */
    private fun workspaceFull(ws: String): ToolExecution? {
        val max = sandbox.workspaceMaxBytes()
        if (sandbox.workspaceBytes(ws) <= max) return null
        return fail("storage_low", "The workspace uses more than ${capacity(max)}, so writing is refused. Delete files you no longer need.", recoverable = false)
    }

    /** The normalized sandbox path with its gate (root, relative path); out-of-bounds (including links pointing out) is null. */
    private class Target(val path: String, val root: File, val rel: String) {
        val host: File get() = if (rel.isEmpty()) root else File(root, rel)
    }

    private fun resolve(ws: String, raw: String, write: Boolean): Target? {
        val n = SandboxPaths.normalize(raw) ?: return null
        if (write && !SandboxPaths.isWritable(n)) return null
        // Judge bounds by path first for a clear error; the gate re-validates on the handle for actual IO.
        sandbox.hostPath(ws, n, write) ?: return null
        val (root, rel) = sandbox.hostRoot(ws, n, write) ?: return null
        return Target(n, root, rel)
    }

    /** Tool result on gate refusal: error code as-is, message carrying the sandbox path. */
    private fun refused(path: String, e: SandboxError): ToolExecution = when (e.code) {
        WorkspaceFileGate.FILE_NOT_FOUND -> fail(e.code, "$path does not exist.")
        WorkspaceFileGate.NOT_A_FILE -> fail(e.code, "$path is not a regular file (a directory, link or special file); list directories with run_command (ls). ${e.message}")
        WorkspaceFileGate.OUTSIDE -> outside()
        else -> fail(e.code, "$path: ${e.message}", e.recoverable)
    }

    internal fun readFile(a: Args, ws: String): ToolExecution {
        val path = a.str("path", max = 4096)!!
        if (FolderFiles.owns(path)) return readFolder(a, path)
        val t = resolve(ws, path, write = false) ?: return outside()
        val offset = a.int("offset", 0, Int.MAX_VALUE) ?: 0
        val limit = a.int("limit", 1, MAX_READ_BYTES) ?: DEFAULT_READ
        val startLine = a.int("startLine", 1, Int.MAX_VALUE)
        val lineCount = a.int("lineCount", 1, MAX_LINES)
        val g = try { sandbox.files.openRead(t.root, t.rel) } catch (e: SandboxError) { return refused(t.path, e) }
        return g.use {
            if ((startLine != null || lineCount != null) && IMAGE_TYPES[g.name.substringAfterLast('.', "").lowercase()] == null)
                readLines(t.path, g, startLine ?: 1, lineCount ?: DEFAULT_LINES, limit)
            else withSha(readOpened(t.path, g, offset, limit), g)
        }
    }

    /** Text-read results add the whole file's sha256 (when at most [HASH_MAX]), for write_file / edit_file expectedSha256. */
    private fun withSha(r: ToolExecution, g: GatedFile): ToolExecution {
        if (r.content["ok"] != JsonPrimitive(true) || r.image != null || g.size > HASH_MAX) return r
        return ToolExecution(JsonObject(r.content + ("sha256" to JsonPrimitive(hashOf(g)))))
    }

    private fun hashOf(g: GatedFile): String {
        val md = MessageDigest.getInstance("SHA-256")
        var pos = 0L
        while (true) {
            val chunk = g.read(pos, 65_536)
            if (chunk.isEmpty()) break
            md.update(chunk)
            pos += chunk.size
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Line read: at most [count] lines from line [start], content at most [limit] characters (at least one line). */
    private fun readLines(path: String, g: GatedFile, start: Int, count: Int, limit: Int): ToolExecution {
        val size = g.size
        val ext = g.name.substringAfterLast('.', "").lowercase()
        if (size > HASH_MAX) return fail("file_too_large", "$path is ${size / MB} MB; read files over 16 MB by offset and limit instead of lines.")
        val bytes = g.read(0, size.toInt())
        val (text, _) = decodeUtf8(bytes, 0, true) ?: return notText(path, size, KNOWN_TYPES[ext] ?: "application/octet-stream", "This file is not UTF-8 text.")
        val lines = text.split('\n').toMutableList()
        val trailing = lines.size > 1 && lines.last().isEmpty()
        if (trailing || text.isEmpty()) lines.removeAt(lines.size - 1)
        val total = lines.size
        val from = minOf(start - 1, total)
        val out = StringBuilder()
        var end = from
        while (end < total && end - from < count) {
            val piece = if (end + 1 < total || trailing) lines[end] + "\n" else lines[end]
            if (end > from && out.length + piece.length > limit) break
            out.append(piece)
            end++
        }
        return ToolExecution(okObj {
            put("path", path); put("size", size); put("startLine", from + 1); put("lineCount", end - from); put("totalLines", total)
            put("content", out.toString()); put("sha256", FolderFiles.hash(bytes)); put("eof", end >= total)
            if (end < total) put("nextLine", end + 1)
        })
    }

    /** Read an image for a vision model: never checks whether the main model can see images; bounds/non-image/oversize refuse like read_file. */
    internal fun readImage(a: Args, ws: String): ToolExecution {
        val t = resolve(ws, a.str("path", max = 4096)!!, write = false) ?: return outside()
        val g = try { sandbox.files.openRead(t.root, t.rel) } catch (e: SandboxError) { return refused(t.path, e) }
        return g.use { readImageOpened(t.path, it) }
    }

    private fun readImageOpened(path: String, g: GatedFile): ToolExecution {
        val size = g.size
        val ext = g.name.substringAfterLast('.', "").lowercase()
        val type = IMAGE_TYPES[ext] ?: return notText(path, size, KNOWN_TYPES[ext] ?: "application/octet-stream", "This file is not an image (png/jpg/webp).")
        if (size > MAX_IMAGE) return fail("file_too_large", "$path is ${size / MB} MB; images over 5 MB are not viewed. Make a smaller copy first.")
        return ToolExecution(okObj { put("path", path); put("size", size); put("type", type) }, image = g.read(0, size.toInt()))
    }

    private fun readOpened(path: String, g: GatedFile, offset: Int, limit: Int): ToolExecution {
        val size = g.size
        val ext = g.name.substringAfterLast('.', "").lowercase()
        IMAGE_TYPES[ext]?.let { type ->
            if (size > MAX_IMAGE) return fail("file_too_large", "$path is ${size / MB} MB; images over 5 MB are not returned. Make a smaller copy first.")
            return ToolExecution(okObj { put("path", path); put("size", size); put("type", type) }, image = g.read(0, size.toInt()))
        }
        val bytes = if (offset >= size) ByteArray(0) else g.read(offset.toLong(), minOf(limit.toLong(), size - offset).toInt())
        // Reading starts mid-character: skip leading leftover bytes.
        var skip = 0
        if (offset > 0) while (skip < 3 && skip < bytes.size && (bytes[skip].toInt() and 0xC0) == 0x80) skip++
        val eof = offset + bytes.size >= size
        val (text, used) = decodeUtf8(bytes, skip, eof) ?: return notText(path, size, KNOWN_TYPES[ext] ?: "application/octet-stream", "This file is not UTF-8 text.")
        val next = offset + skip + used
        return ToolExecution(okObj {
            put("path", path); put("size", size); put("offset", offset); put("content", text)
            put("eof", next >= size)
            if (next < size) put("nextOffset", next)
        })
    }

    /** Length within [b] up to the last complete character (a trailing partial character excluded). */
    private fun utf8Complete(b: ByteArray): Int {
        var i = b.size - 1
        var back = 0
        while (i >= 0 && back < 3 && (b[i].toInt() and 0xC0) == 0x80) { i--; back++ }
        if (i < 0) return b.size
        val lead = b[i].toInt() and 0xFF
        val need = when { lead < 0x80 -> 1; lead >= 0xF0 -> 4; lead >= 0xE0 -> 3; lead >= 0xC0 -> 2; else -> 1 }
        return if (b.size - i < need) i else b.size
    }

    /** Strict UTF-8 decode; non-text (undecodable or containing NUL) is null. Below EOF, a trailing partial character is left for next time. */
    private fun decodeUtf8(bytes: ByteArray, from: Int, eof: Boolean): Pair<String, Int>? {
        val dec = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        val input = ByteBuffer.wrap(bytes, from, bytes.size - from)
        val out = CharBuffer.allocate(bytes.size)
        if (dec.decode(input, out, eof).isError) return null
        if (eof && (dec.flush(out).isError || input.hasRemaining())) return null
        out.flip()
        val s = out.toString()
        if ('\u0000' in s) return null
        return s to (input.position() - from)
    }

    internal fun writeFile(a: Args, ws: String): ToolExecution {
        val raw = a.str("path", max = 4096)!!
        val content = a.str("content", min = 0)!!.toByteArray(Charsets.UTF_8)
        val append = a.bool("append", false)
        if (FolderFiles.owns(raw)) return writeFolder(a, raw, content, append)
        val t = resolve(ws, raw, write = true) ?: return outside()
        val path = t.path
        if (content.size > MAX_WRITE) return fail("file_too_large", "content is ${content.size} bytes; at most 1 MB per write. Write in parts with append.")
        workspaceFull(ws)?.let { return it }
        a.str("expectedSha256", max = 64)?.let { expected -> changedSince(t, expected)?.let { return it } }
        // Non-append: write a temp file in the same directory then rename; a mid-write failure (disk full, killed) keeps the original;
        // append: validate the existing file on its handle (regular file, one hard link, inside the workspace), then append.
        val size = try {
            if (append) sandbox.files.openWrite(t.root, t.rel, true).use { g -> g.write(content); g.currentSize() }
            else overwrite(t, content)
        } catch (e: SandboxError) {
            return if (e.code == WorkspaceFileGate.NOT_A_FILE) fail(e.code, "$path exists and is not a regular file (a directory, link or special file). ${e.message}")
            else refused(path, e)
        }
        val hint = workspaceHint(ws)
        val sha = if (!append) FolderFiles.hash(content)
        else if (size <= HASH_MAX) runCatching { sandbox.files.openRead(t.root, t.rel).use(::hashOf) }.getOrNull() else null
        journalBranchMutation(ws, "write_file $path (${content.size} bytes)")
        return ToolExecution(okObj {
            put("path", path); put("bytesWritten", content.size); put("size", size)
            sha?.let { put("sha256", it) }
            hint?.let { put("hint", it) }
        })
    }

    /**
     * Replace all of [t]'s content: validate any existing file as usual (regular file, one hard link, inside the root), then temp-write and rename in the same directory.
     * Before the rename succeeds the original keeps its old content; a full disk or kill loses only the temp file. A missing file counts as new.
     * Existing files keep their permission bits (openWrite never changes them); unreadable means [NEW_FILE_MODE].
     */
    private fun overwrite(t: Target, bytes: ByteArray): Long {
        val mode = try {
            sandbox.files.openRead(t.root, t.rel).use { fileMode(t.host) ?: NEW_FILE_MODE }
        } catch (e: SandboxError) {
            if (e.code != WorkspaceFileGate.FILE_NOT_FOUND) throw e
            NEW_FILE_MODE
        }
        sandbox.files.replace(t.root, t.rel, bytes, mode)
        return bytes.size.toLong()
    }

    /** [file]'s permission bits; null when unreadable (just deleted, unsupported). */
    private fun fileMode(file: File): Int? = runCatching {
        Files.getPosixFilePermissions(file.toPath(), LinkOption.NOFOLLOW_LINKS)
            .fold(0) { m, p -> m or (PERM_BITS[p] ?: 0) }
    }.getOrNull()

    private fun changed(path: String) =
        fail("file_changed", "$path changed since it was read (sha256 differs). Nothing was written; read it again and reconcile the changes.")

    /** Refusal when the file changed since last read (sha256 mismatch or gone); null when unchanged. */
    private fun changedSince(t: Target, expected: String): ToolExecution? {
        val now = try { sandbox.files.openRead(t.root, t.rel).use(::hashOf) } catch (e: SandboxError) {
            if (e.code == WorkspaceFileGate.FILE_NOT_FOUND) return fail("file_changed", "${t.path} no longer exists. Nothing was written.")
            return refused(t.path, e)
        }
        return if (now.equals(expected, ignoreCase = true)) null else changed(t.path)
    }

    internal fun editFile(a: Args, ws: String): ToolExecution {
        val raw = a.str("path", max = 4096)!!
        val old = a.str("old", min = 0, max = MAX_WRITE.toInt())!!
        if (old.isEmpty()) throw ArgError("old", "must not be empty")
        val new = a.str("new", min = 0, max = MAX_WRITE.toInt())!!
        val count = a.int("count", 1, 10_000) ?: 1
        val expected = a.str("expectedSha256", max = 64)
        if (FolderFiles.owns(raw)) {
            val before = folders().read(raw)
            if (expected != null && !FolderFiles.hash(before).equals(expected, ignoreCase = true)) return changed(raw)
            val text = decodeUtf8(before, 0, true)?.first ?: return fail("not_text", "Only UTF-8 text is supported in granted folders.")
            val edited = replaceExact(raw, text, old, new, count).let { (refusal, out) -> out ?: return refusal!! }
            val r = writeFolder(a, raw, edited.toByteArray(Charsets.UTF_8), false, FolderFiles.hash(before))
            return if (r.content["ok"] == JsonPrimitive(true)) ToolExecution(JsonObject(r.content + ("replacements" to JsonPrimitive(count)))) else r
        }
        val t = resolve(ws, raw, write = true) ?: return outside()
        workspaceFull(ws)?.let { return it }
        var mode = NEW_FILE_MODE
        val before = try {
            sandbox.files.openRead(t.root, t.rel).use { g ->
                if (g.size > HASH_MAX) return fail("file_too_large", "${t.path} is ${g.size / MB} MB; edit_file handles files up to 16 MB. Use run_command instead.")
                mode = fileMode(t.host) ?: NEW_FILE_MODE
                g.read(0, g.size.toInt())
            }
        } catch (e: SandboxError) { return refused(t.path, e) }
        if (expected != null && !FolderFiles.hash(before).equals(expected, ignoreCase = true)) return changed(t.path)
        val text = decodeUtf8(before, 0, true)?.first ?: return notText(t.path, before.size.toLong(), "application/octet-stream", "This file is not UTF-8 text.")
        val edited = replaceExact(t.path, text, old, new, count).let { (refusal, out) -> out ?: return refusal!! }
        val bytes = edited.toByteArray(Charsets.UTF_8)
        // Temp-write and rename in the same directory: a mid-write failure keeps the original content; permission bits carry over.
        val size = try {
            sandbox.files.replace(t.root, t.rel, bytes, mode)
            bytes.size.toLong()
        } catch (e: SandboxError) { return refused(t.path, e) }
        val hint = workspaceHint(ws)
        journalBranchMutation(ws, "edit_file ${t.path} ($count replacements)")
        return ToolExecution(okObj {
            put("path", t.path); put("replacements", count); put("size", size); put("sha256", FolderFiles.hash(bytes))
            hint?.let { put("hint", it) }
        })
    }

    /** When [old] occurs in [text] exactly [count] non-overlapping times, replace all with [new]; a wrong count refuses (writing nothing). */
    private fun replaceExact(path: String, text: String, old: String, new: String, count: Int): Pair<ToolExecution?, String?> {
        var found = 0
        var i = text.indexOf(old)
        while (i >= 0) { found++; i = text.indexOf(old, i + old.length) }
        if (found == count) return null to text.replace(old, new)
        val why = if (found == 0) "old was not found in $path (it must match exactly, including whitespace and line breaks)."
        else "old matches $found times in $path, but count is $count. Include more surrounding text to pick one place, or set count to $found to replace them all."
        val r = fail("match_count_mismatch", "$why Nothing was written.")
        return ToolExecution(JsonObject(r.content + ("matches" to JsonPrimitive(found)))) to null
    }

    // A leading "**/" path segment also matches zero directories (Java glob requires at least one): "**/x.csv" matches x.csv.
    private fun globMatcher(g: String): PathMatcher {
        val fs = FileSystems.getDefault()
        // When "**/" already sits inside {}, use it as-is without wrapping another {}.
        return try { fs.getPathMatcher("glob:" + g.replace(Regex("(?<![^/])\\*\\*/"), "{**/,}")) } catch (e: PatternSyntaxException) { fs.getPathMatcher("glob:$g") }
    }

    internal fun listFiles(a: Args, ws: String): ToolExecution {
        val t = resolve(ws, a.str("path", max = 4096) ?: SandboxPaths.WORKSPACE, write = false) ?: return outside()
        val base = t.path
        val glob = a.str("glob", max = 300)?.let { g -> globMatcher(g) to ('/' in g) }
        val recursive = a.bool("recursive", false)
        val max = a.int("maxEntries", 1, MAX_LIST) ?: DEFAULT_LIST
        val rootPath = t.host.toPath()
        if (!Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS)) {
            if (t.rel.isEmpty() && SandboxPaths.isWritable(base)) return ToolExecution(okObj { put("entries", JsonArray(emptyList())); put("truncated", false) })
            return fail("file_not_found", "$base does not exist.")
        }
        val entries = mutableListOf<JsonObject>()
        var truncated = false
        // Never follow symlinks: links are listed, never entered.
        Files.walk(rootPath, if (recursive) Int.MAX_VALUE else 1).use { stream ->
            val it = stream.iterator()
            while (it.hasNext()) {
                val p = it.next()
                if (p == rootPath && Files.isDirectory(rootPath, LinkOption.NOFOLLOW_LINKS)) continue
                if (glob != null && !glob.first.matches(if (glob.second) p.relativeTo(rootPath) else p.fileName)) continue
                if (entries.size >= max) { truncated = true; break }
                val at = Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                entries += buildJsonObject {
                    put("path", sandboxPathOf(base, rootPath, p))
                    put("type", when { at.isRegularFile -> "file"; at.isDirectory -> "dir"; at.isSymbolicLink -> "link"; else -> "other" })
                    if (at.isRegularFile) put("size", at.size())
                    put("mtime", at.lastModifiedTime().toInstant().toString())
                }
            }
        }
        return ToolExecution(okObj {
            put("entries", JsonArray(entries.sortedBy { (it["path"] as JsonPrimitive).content })); put("truncated", truncated)
            if (truncated) put("hint", "Only the first $max entries are listed. Narrow it with path or glob, or raise maxEntries (at most $MAX_LIST).")
        })
    }

    internal suspend fun searchFiles(a: Args, ws: String): ToolExecution {
        val raw = a.str("pattern", max = 1000)!!
        val regex = try { Regex(raw) } catch (e: PatternSyntaxException) { throw ArgError("pattern", "not a valid regular expression: ${e.description}") }
        val t = resolve(ws, a.str("path", max = 4096) ?: SandboxPaths.WORKSPACE, write = false) ?: return outside()
        val base = t.path
        val glob = a.str("glob", max = 300)?.let { g -> globMatcher(g) to ('/' in g) }
        val rootPath = t.host.toPath()
        if (!Files.exists(rootPath, LinkOption.NOFOLLOW_LINKS)) {
            // Workspace itself not yet created (reads create no directories): that is empty, not missing.
            if (t.rel.isEmpty() && SandboxPaths.isWritable(base)) return ToolExecution(okObj { put("matches", JsonArray(emptyList())); put("truncated", false) })
            return fail("file_not_found", "$base does not exist.")
        }
        val matches = mutableListOf<JsonObject>()
        var stoppedBy: String? = null
        var files = 0
        var bytesRead = 0L
        val deadline = System.nanoTime() + search.timeMs * 1_000_000
        // Never follow symlinks: links may point outside the workspace; search while walking instead of listing the whole tree first.
        Files.walk(rootPath).use { stream ->
            val it = stream.iterator()
            while (it.hasNext()) {
                currentCoroutineContext().ensureActive()
                val p = it.next()
                if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) continue
                if (glob != null && !glob.first.matches(if (glob.second) p.relativeTo(rootPath) else p.fileName)) continue
                // Listing only finds files; content reads go through the gate, so a mid-walk symlink swap reads nothing.
                val rel = listOf(t.rel, rootPath.relativize(p).joinToString("/") { it.name }).filter { it.isNotEmpty() }.joinToString("/")
                val g = try { sandbox.files.openRead(t.root, rel) } catch (e: SandboxError) { continue }
                val bytes = g.use {
                    val size = it.size
                    if (size > SEARCH_FILE_MAX) return@use null
                    if (++files > search.maxFiles || bytesRead + size > search.maxBytes) { stoppedBy = "size"; return@use null }
                    bytesRead += size
                    it.read(0, size.toInt())
                }
                if (stoppedBy != null) break
                val text = bytes?.let { decodeUtf8(it, 0, eof = true)?.first } ?: continue
                try {
                    for ((i, line) in text.lineSequence().withIndex()) {
                        if (!regex.containsMatchIn(Deadlined(line, deadline))) continue
                        if (matches.size >= MAX_MATCHES) { stoppedBy = "matches"; break }
                        matches += buildJsonObject {
                            put("file", sandboxPathOf(base, rootPath, p)); put("line", i + 1); put("text", line.take(MATCH_TEXT))
                        }
                    }
                } catch (e: SearchTimeout) {
                    stoppedBy = "time"
                }
                if (stoppedBy != null) break
                if (System.nanoTime() > deadline) { stoppedBy = "time"; break }
            }
        }
        return ToolExecution(okObj {
            put("matches", JsonArray(matches)); put("truncated", stoppedBy != null)
            when (stoppedBy) {
                "size" -> put("hint", "Stopped after searching ${search.maxFiles} files or ${search.maxBytes / MB} MB. Narrow it with path or glob.")
                "time" -> put("hint", "Stopped after ${search.timeMs / 1000} seconds; the pattern may be too slow. Simplify it or narrow it with path or glob.")
            }
        })
    }

    private fun sandboxPathOf(base: String, root: Path, p: Path): String {
        if (p == root) return base
        return "$base/" + p.relativeTo(root).joinToString("/") { it.name }
    }

    internal suspend fun shareFile(a: Args, ws: String): ToolExecution {
        val (f, name) = withContext(Dispatchers.IO) { ShareRules.check(sandbox, ws, a.str("path", max = 4096)!!, a.str("name", min = 0, max = 200)) }
        a.str("folderPath", max = 4096)?.let { target ->
            if (!FolderFiles.owns(target)) return fail("invalid_folder_path", "folderPath must be under a granted /folders path.")
            return sandbox.tree.shared { withContext(Dispatchers.IO) {
                val source = resolve(ws, a.str("path", max = 4096)!!, write = false) ?: return@withContext outside()
                sandbox.files.openRead(source.root, source.rel).use { g ->
                    if (g.size > FolderFiles.MAX_BYTES) return@withContext fail("file_too_large", "Granted-folder text files are limited to 1 MiB.")
                    val result = writeFolder(a, target, g.read(0, g.size.toInt()), false)
                    if (result.content["ok"] == JsonPrimitive(true))
                        ToolExecution(JsonObject(result.content + ("savedAs" to JsonPrimitive(target))))
                    else result
                }
            } }
        }
        val saved = sandbox.share(f, name)
        return ToolExecution(okObj { put("savedAs", saved) })
    }

    private fun notText(path: String, size: Long, type: String, why: String) = ToolExecution(buildJsonObject {
        put("ok", false); put("error", "not_text"); put("message", "$why $path is $size bytes ($type); its content is not returned.")
        put("recoverable", true); put("size", size); put("type", type)
    })

    private fun unavailable(why: String) = fail("script_unavailable", why, recoverable = false)
    private fun outside() = fail("path_outside_workspace", OUTSIDE)
}

/** Cross-workspace branch gate: consent + branch wires for foreign workspaces. */
interface WorkspaceGate {
    val visitor: String
    suspend fun resolve(targetWire: String, mutating: Boolean, ask: com.example.shiina.core.tool.AskPort?): WorkspaceResolution
    fun onBranchMutation(targetWire: String, event: String) {}
}

sealed interface WorkspaceResolution {
    data class Allowed(val wire: String) : WorkspaceResolution
    data class Refused(val message: String) : WorkspaceResolution
}
