package com.example.shiina.core.cap.sandbox

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.tool.Entry
import com.example.shiina.core.screen.observation.ObsKind
import com.example.shiina.core.screen.observation.Observation
import com.example.shiina.core.screen.observation.Place
import com.example.shiina.core.prompt.Prompts
import com.example.shiina.core.tool.AgentTool
import com.example.shiina.core.tool.Args
import com.example.shiina.core.tool.Concurrency
import com.example.shiina.core.tool.EvidenceLog
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ToolContext
import com.example.shiina.core.tool.ToolDef
import com.example.shiina.core.tool.ToolExecution
import com.example.shiina.core.tool.Verb
import com.example.shiina.core.tool.argStr
import com.example.shiina.core.tool.bool
import com.example.shiina.core.tool.int
import com.example.shiina.core.tool.str
import com.example.shiina.core.tool.strArray
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

internal const val SANDBOX = "sandbox"

private const val TIMEOUT = "Time limit in seconds, 1-600 (default 60). The command is stopped when it runs out."

/** Optional cross-workspace target (branch gate): a workspace wire or the session/project name shown in the sandbox section. */
private const val WORKSPACE_ARG = "Optional target workspace: a conversation id/title or p:<projectId> from the sandbox section's workspace list. Omit for this conversation's own workspace. Working in another workspace needs the user's permission (first ask); changes there go to a branch you share for review."

/**
 * Sandbox group: offered when the device supports it (calls wait while the runtime prepares). All paths are sandbox paths;
 * not screen operations: no lock-screen gate and no screen guard (the sandbox guard governs separately). Execution lives in [com.example.shiina.core.cap.sandbox.SandboxTools].
 */
internal interface SandboxTool : AgentTool {
    override val capability: String get() = SANDBOX
    override val offScreen: Boolean get() = true
    override fun available(ctx: ToolContext) = ctx.sandboxRunner != null
    override fun offered(ctx: ToolContext) = ctx.sandboxAvailable()
}

/** Command/script output (failure output is fact too, recorded as usual), files read, and written/exported paths are all facts the model may cite. */
private fun res(r: ToolExecution, k: String) = (r.content[k] as? JsonPrimitive)?.contentOrNull
private fun ok(r: ToolExecution) = r.content["ok"] == JsonPrimitive(true)

internal object RunCommand : SandboxTool {
    override val verb = Verb.RunCommand
    override val label = "Handle files"
    override val risk = Risk.Write
    override val entry = Entry.Opens
    override val composite = true
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("run_command",
        Prompts.tool("run_command"),
        mapOf(
            "command" to buildJsonObject { put("type", "string"); put("description", "The shell command, 1-20000 characters."); put("minLength", 1); put("maxLength", 20000) },
            "timeoutSec" to int(TIMEOUT, 1, 600),
            "cwd" to str("Optional working directory, a relative path under /workspace."),
            "workspace" to str(WORKSPACE_ARG),
            "background" to bool("Start it in the background and return a jobId at once (default false); timeoutSec does not apply. Use for servers and long builds."),
        ), listOf("command"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = true) ?: return runner.gateRefusal()
        return runner.run { _, _ -> runCommand(a, eff, ctx.callId, ctx.sub, ctx.tools) }
    }
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("command")
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog) =
        // Commands are written by the assistant itself: kept in provenance, never evidence; lines in output echoing the command verbatim (echo) do not count either.
        listOfNotNull(res(r, "output")?.let { output("Exit code ${res(r, "exitCode")}:\n$it", Place.command("run_command ${o.argStr("command")?.take(200)}"), o.argStr("command")) })
}

internal object RunBundledScript : SandboxTool {
    override val verb = Verb.RunBundledScript
    override val label = "Run bundled script"
    override val risk = Risk.Write
    override val composite = true
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("run_bundled_script",
        Prompts.tool("run_bundled_script"),
        mapOf(
            "source" to str("Directory the script ships in, under /opt/shiina/skills: the scriptSource from knowledge_read or skill_read, e.g. skills/documents."),
            "script" to str("Path of the script inside that directory, e.g. scripts/extract_pdf.py."),
            "args" to strArray("Arguments, at most 50, each passed unchanged.", 50),
            "timeoutSec" to int(TIMEOUT, 1, 600),
            "workspace" to str(WORKSPACE_ARG),
        ), listOf("source", "script"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = true) ?: return runner.gateRefusal()
        return runner.run { ws, ready -> runScript(a, eff, ready.network, ctx.callId, ctx.sub, ctx.tools) }
    }
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = listOfNotNull(o.argStr("source"), o.argStr("script")).joinToString("/")
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog) =
        listOfNotNull(res(r, "output")?.let { output("Exit code ${res(r, "exitCode")}:\n$it", Place.command("run_bundled_script ${o.argStr("source")}/${o.argStr("script")}"), o["args"]?.toString()) })
}

internal object ReadFile : SandboxTool {
    override val verb = Verb.ReadFile
    override val label = "Read file"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("read_file",
        Prompts.tool("read_file"),
        mapOf(
            "workspace" to str(WORKSPACE_ARG),
            "path" to str("Workspace/skill path, or a /folders file returned by list_folder_files."),
            "offset" to int("Byte offset to start at (default 0).", 0),
            "limit" to int("Bytes to read, 1-262144 (default 65536).", 1, MAX_READ_BYTES),
            "startLine" to int("Read by lines instead of bytes: first line to return, 1-based. Not for /folders paths.", 1),
            "lineCount" to int("With startLine: lines to return, 1-$MAX_LINES (default 200).", 1, MAX_LINES),
        ), listOf("path"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = false) ?: return runner.gateRefusal()
        return runner.run { _, _ -> withContext(Dispatchers.IO) { readFile(a, eff) } }
    }
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog) =
        // Reading back a file the assistant itself wrote with write_file yields its own words, not evidence.
        listOfNotNull(if (ok(r) && res(r, "path") !in log.writtenPaths) res(r, "content")?.let { output(it, Place.file("read_file ${res(r, "path")}")) } else null)
}

internal object WriteFile : SandboxTool {
    override val verb = Verb.WriteFile
    override val label = "Write file"
    override val risk = Risk.Write
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("write_file",
        Prompts.tool("write_file"),
        mapOf(
            "workspace" to str(WORKSPACE_ARG),
            "path" to str("Workspace path, or a file in a granted /folders directory returned by list_folder_files."),
            "content" to str("The text to write, at most 1 MB."),
            "append" to bool("Append instead of replacing (default false)."),
            "expectedSha256" to str("sha256 from the file's latest read_file result; the write is refused if the file changed since. Required for an existing /folders file; omit only to create a new file there."),
        ), listOf("path", "content"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = true) ?: return runner.gateRefusal()
        return runner.run { _, _ -> runner.tree.shared { withContext(Dispatchers.IO) { writeFile(a, eff) } } }
    }
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("path")
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (!ok(r)) return emptyList()
        res(r, "path")?.let { log.writtenPaths += it }
        return listOf(output("write_file wrote ${res(r, "path")} (${res(r, "bytesWritten")} bytes, file now ${res(r, "size")} bytes)"))
    }
}

internal object EditFile : SandboxTool {
    override val verb = Verb.EditFile
    override val label = "Edit file"
    override val risk = Risk.Write
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("edit_file",
        Prompts.tool("edit_file"),
        mapOf(
            "workspace" to str(WORKSPACE_ARG),
            "path" to str("Workspace path, or a file in a granted /folders directory returned by list_folder_files."),
            "old" to str("The exact text to replace, including whitespace and line breaks."),
            "new" to str("The replacement text (may be empty to delete)."),
            "count" to int("How many times old must occur; all of them are replaced (default 1).", 1, 10_000),
            "expectedSha256" to str("Optional sha256 from the latest read_file; the edit is refused if the file changed since."),
        ), listOf("path", "old", "new"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = true) ?: return runner.gateRefusal()
        return runner.run { _, _ -> runner.tree.shared { withContext(Dispatchers.IO) { editFile(a, eff) } } }
    }
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("path")
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (!ok(r)) return emptyList()
        res(r, "path")?.let { log.writtenPaths += it }
        return listOf(output("edit_file changed ${res(r, "path")} (${res(r, "replacements")} replacements, file now ${res(r, "size")} bytes)"))
    }
}

internal object ListFiles : SandboxTool {
    override val verb = Verb.ListFiles
    override val label = "List files"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("list_files",
        Prompts.tool("list_files"),
        mapOf(
            "workspace" to str(WORKSPACE_ARG),
            "path" to str("Directory to list (default /workspace), under /workspace or /opt/shiina/skills."),
            "glob" to str("Optional name filter, e.g. *.csv; with a slash it matches the path relative to path, e.g. **/*.py."),
            "recursive" to bool("Include subdirectories (default false)."),
            "maxEntries" to int("At most this many entries, 1-$MAX_LIST (default 200).", 1, MAX_LIST),
        ), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = false) ?: return runner.gateRefusal()
        return runner.run { _, _ -> withContext(Dispatchers.IO) { listFiles(a, eff) } }
    }
}

private const val JOB_ID = "jobId returned by run_command with background true."

internal object JobStatus : SandboxTool {
    override val verb = Verb.JobStatus
    override val label = "View background commands"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("job_status", Prompts.tool("job_status"), mapOf(
        "jobId" to str("$JOB_ID Omit to list all background commands of this task."),
    ), emptyList())

    override suspend fun execute(a: Args, ctx: ToolContext) = ctx.sandboxRunner!!.run { _, _ -> jobStatus(a) }
}

internal object JobOutput : SandboxTool {
    override val verb = Verb.JobOutput
    override val label = "Read background command output"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("job_output", Prompts.tool("job_output"), mapOf(
        "jobId" to str(JOB_ID),
        "offset" to int("Byte offset to read from: 0, or nextOffset from the previous job_output (default 0).", 0),
        "limit" to int("Bytes to return, 1-$MAX_JOB_READ (default 16384).", 1, MAX_JOB_READ),
        "waitSec" to int("Wait up to this many seconds, 0-30, for new output or for the command to end (default 0).", 0, 30),
    ), listOf("jobId"))

    override suspend fun execute(a: Args, ctx: ToolContext) = ctx.sandboxRunner!!.run { _, _ -> withContext(Dispatchers.IO) { jobOutput(a) } }
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog) =
        listOfNotNull(res(r, "output")?.takeIf { ok(r) && it.isNotEmpty() }?.let { output(it, Place.command("job_output ${o.argStr("jobId")}")) })
}

internal object JobStop : SandboxTool {
    override val verb = Verb.JobStop
    override val label = "Stop background commands"
    override val risk = Risk.Write
    override val def = ToolDef("job_stop", Prompts.tool("job_stop"), mapOf(
        "jobId" to str(JOB_ID),
    ), listOf("jobId"))

    override suspend fun execute(a: Args, ctx: ToolContext) = ctx.sandboxRunner!!.run { _, _ -> jobStop(a) }
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("jobId")
}

internal object SearchFiles : SandboxTool {
    override val verb = Verb.SearchFiles
    override val label = "Search files"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("search_files",
        Prompts.tool("search_files"),
        mapOf(
            "workspace" to str(WORKSPACE_ARG),
            "pattern" to str("Regular expression to search for."),
            "path" to str("Directory or file to search (default /workspace)."),
            "glob" to str("Optional file name filter, e.g. *.csv or **/*.py."),
        ), listOf("pattern"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = false) ?: return runner.gateRefusal()
        return runner.run { _, _ -> withContext(Dispatchers.IO) { searchFiles(a, eff) } }
    }
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog): List<Observation> {
        if (!ok(r)) return emptyList()
        return listOfNotNull((r.content["matches"] as? JsonArray)?.joinToString("\n") { m ->
            val mo = m as? JsonObject
            "${(mo?.get("file") as? JsonPrimitive)?.contentOrNull}:${(mo?.get("line") as? JsonPrimitive)?.contentOrNull}: ${(mo?.get("text") as? JsonPrimitive)?.contentOrNull}"
        }?.let { output(it, Place.command("search_files ${o.argStr("pattern")?.take(100)}")) })
    }
}

internal object ShareFile : SandboxTool {
    override val verb = Verb.ShareFile
    override val label = "Export file"
    override val risk = Risk.Write
    override val logged = true
    override val wideTarget = true
    override val def = ToolDef("share_file",
        Prompts.tool("share_file"),
        mapOf(
            "workspace" to str(WORKSPACE_ARG),
            "path" to str("Sandbox path of the file under /workspace."),
            "name" to str("Optional file name to save as (default: the file's own name)."),
            "folderPath" to str("Optional destination /folders path for a UTF-8 text file up to 1 MiB; otherwise saves to Downloads."),
            "expectedSha256" to str("Required when folderPath already exists; use sha256 from its latest read_file result."),
        ), listOf("path"))

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = true) ?: return runner.gateRefusal()
        return runner.run { _, _ -> shareFile(a, eff) }
    }
    override fun logTarget(o: JsonObject, r: ToolExecution, ctx: ToolContext) = o.argStr("path")
    override fun observations(o: JsonObject, r: ToolExecution, log: EvidenceLog) =
        listOfNotNull(if (ok(r)) output("share_file saved to ${res(r, "savedAs")}") else null)
}

/** One observation from the sandbox: command output, file contents, written/exported paths. [authored] is an assistant-written command (echoes in output are not recorded). */
private fun output(text: String, place: Place? = null, authored: String? = null) =
    Observation(ObsKind.Output, text, source = SANDBOX, place = place, authored = authored)

/**
 * Read a workspace image. A configured vision model reads it first (attachment screenshots/photos rely on it for OCR and description);
 * with no vision model configured — or when the vision model cannot read it — the image itself goes back to the main model.
 */
internal object ViewImage : SandboxTool {
    override val verb = Verb.ViewImage
    override val label = "View image"
    override val risk = Risk.Read
    override val concurrency = Concurrency.ParallelSafe
    override val def = ToolDef("view_image",
        Prompts.tool("view_image"),
        mapOf(
            "workspace" to str(WORKSPACE_ARG),
            "path" to str("Sandbox path of the image, absolute or relative to /workspace."),
            "question" to str("What to look for in the image, 1-300 characters."),
        ), listOf("path"))

    override fun offered(ctx: ToolContext) = ctx.sandboxAvailable()

    override suspend fun execute(a: Args, ctx: ToolContext): ToolExecution {
        val runner = ctx.sandboxRunner!!
        val eff = runner.resolveFor(a, ctx, mutating = false) ?: return runner.gateRefusal()
        val read = runner.run { _, _ -> withContext(Dispatchers.IO) { readImage(a, eff) } }
        val bytes = read.image ?: return read
        val vision = ctx.config.vision
        if (vision != null) {
            val question = a.str("question", max = 300)?.trim()?.takeIf { it.isNotEmpty() }
                ?: "Describe this image and transcribe any text in it."
            try {
                val seen = vision.ask(ROLE, question, listOf(bytes))
                return ToolExecution(JsonObject(read.content + ("seen" to JsonPrimitive(seen))))
            } catch (e: CancellationException) {
                throw e
            } catch (e: ModelError) {
                // The vision model could not read the image: fall through and hand it to the main model.
            }
        }
        // No vision model configured (or it failed): the main model sees the image itself.
        return ToolExecution(read.content, image = bytes)
    }

    private val ROLE: String by lazy { Prompts.role("view_image") }
}

internal object ListFolderFiles : SandboxTool {
    override val verb = Verb.ListFolderFiles
    override val label = "View authorized folders"
    override val risk = Risk.Read
    override val entry = Entry.Opens
    override val def = ToolDef("list_folder_files", Prompts.tool("list_folder_files"), mapOf(
        "path" to str("Directory path from a previous listing; omit to list user-granted folders."),
    ), emptyList())
    override fun available(ctx: ToolContext) = ctx.sandboxRunner?.foldersAvailable == true
    override suspend fun execute(a: Args, ctx: ToolContext) = ctx.sandboxRunner!!.run { _, _ ->
        withContext(Dispatchers.IO) { listFolders(a) }
    }
}

internal object SandboxGroup {
    val tools: List<AgentTool> = listOf(RunCommand, RunBundledScript, ReadFile, WriteFile, EditFile, ListFiles, SearchFiles, ShareFile, ViewImage, ListFolderFiles,
        JobStatus, JobOutput, JobStop)
}
