package com.example.shiina.pluginsapp

import android.content.Context
import com.example.shiina.core.tool.PluginToolSpec
import com.example.shiina.core.tool.Risk
import com.example.shiina.core.tool.ScriptResult
import com.example.shiina.core.tool.ScriptRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.InputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * P121: app-side plugin wiring — tool specs from real `manifest.json`
 * files, the in-process `sh` [ScriptRunner], and the prompt-transform hook.
 *
 * Manifest shape (Shiina `PluginManifest`, read with org.json here because
 * [PluginStore] already reads manifests that way; fields are the same):
 * top-level `id`, `name`, `version`, `description`, `promptTransform`
 * (script path, optional), `tools[]` each with `name`, `description`,
 * `script`, `timeoutSec` (default 60), `risk` ("read"|"write"|"external",
 * unknown = read) and `inputSchema` (JSON Schema object, default empty).
 *
 * Tool names are composed exactly like Shiina's PluginRegistry.toolSpecs:
 * `plugin_<id with dots as underscores>_<tool name>`, deduped by name.
 * The plugin id is the manifest `id` when present, else the directory
 * name ([PluginEntry.dirName], which is also the enable/pause key).
 * A `tools[]` entry without a name or without a script produces no spec —
 * core's PluginScriptTool would run an empty path otherwise.
 *
 * Runner: Shiina's PluginScriptRunner pattern — `sh <script> <argsFile>` in
 * the app process on Dispatchers.IO, stdout/stderr captured capped,
 * timeout via destroyForcibly. This is plain `/system/bin/sh` over the
 * app's own files (plugin scripts live in app-private storage), NOT the
 * Linux sandbox port, whose `run()` refuses honestly (no launcher wired).
 * IMP-125: a script receives only the env keys its caller declared for
 * that run (the `env` argument) plus `SHIINA_ARGS_FILE` for `run` — sealed
 * user variables are never sprayed into every plugin process.
 *
 * Prompt hook: Shiina's PluginPromptHook pattern — each enabled plugin's
 * `promptTransform` script gets the assembled system prompt on stdin and
 * its stdout replaces it, in scan order; timeout/nonzero keeps the
 * previous text. Cached per (prompt, model) for the run. Wired into
 * AgentLoop via its `promptTransform` parameter by ChatLoopRunner.
 */
object PluginToolSpecs {

    private const val DEFAULT_TIMEOUT_SEC = 60

    /**
     * Specs for every enabled plugin ([PluginPrefs] absent = enabled) that
     * has a manifest with tools. Call off the main thread (disk reads).
     */
    fun load(context: Context): List<PluginToolSpec> {
        val appContext = context.applicationContext
        val enabled = PluginPrefs.loadEnabled(appContext)
        val specs = mutableListOf<PluginToolSpec>()
        for (entry in PluginStore.scan(appContext)) {
            if (!PluginPrefs.isEnabled(enabled, entry.dirName)) continue
            val raw = entry.manifestRaw ?: continue
            val manifest = runCatching { org.json.JSONObject(raw) }.getOrNull() ?: continue
            val id = manifest.optString("id").trim().ifBlank { entry.dirName }
            val tools = manifest.optJSONArray("tools") ?: continue
            for (i in 0 until tools.length()) {
                val tool = tools.optJSONObject(i) ?: continue
                val toolName = tool.optString("name").trim()
                val script = tool.optString("script").trim()
                if (toolName.isBlank() || script.isBlank()) continue
                // IMP-125: a tool script must stay inside the plugin dir
                // (no ../ traversal to arbitrary files on the device).
                // scriptPath is kept relative; PluginScriptTool resolves it
                // against scriptDir at run time.
                val scriptFile = File(entry.dir, script).canonicalFile
                val root = entry.dir.canonicalFile
                if (!scriptFile.path.startsWith(root.path + File.separator)) continue
                specs += PluginToolSpec(
                    name = "plugin_${id.replace('.', '_')}_$toolName",
                    description = tool.optString("description"),
                    scriptPath = script,
                    scriptDir = entry.dir,
                    inputSchema = inputSchemaOf(tool),
                    timeoutSec = tool.optInt("timeoutSec", DEFAULT_TIMEOUT_SEC)
                        .coerceIn(1, 600),
                    risk = riskOf(tool.optString("risk")),
                )
            }
        }
        return specs.distinctBy { it.name }
    }

    /**
     * Enabled plugins declaring a `promptTransform` script, in scan order.
     * IMP-125: the hook's runner gets no sealed env — only the keys the
     * caller declares per run reach a script.
     */
    fun loadPromptHook(context: Context): PluginPromptHook = PluginPromptHook(
        runner = PluginScriptRunner(),
        plugins = PluginStore.scan(context.applicationContext)
            .filter { entry ->
                val enabled = PluginPrefs.loadEnabled(context.applicationContext)
                PluginPrefs.isEnabled(enabled, entry.dirName)
            }
            .mapNotNull { entry ->
                val raw = entry.manifestRaw ?: return@mapNotNull null
                val manifest = runCatching { org.json.JSONObject(raw) }.getOrNull()
                    ?: return@mapNotNull null
                val script = manifest.optString("promptTransform").trim()
                if (script.isBlank()) return@mapNotNull null
                // IMP-125: a manifest script must stay inside the plugin dir
                // (no ../ traversal to arbitrary files on the device).
                val file = File(entry.dir, script).canonicalFile
                val root = entry.dir.canonicalFile
                if (!file.path.startsWith(root.path + File.separator)) return@mapNotNull null
                file
            },
    )

    private fun riskOf(raw: String): Risk = when (raw.trim().lowercase()) {
        "write" -> Risk.Write
        "external" -> Risk.External
        else -> Risk.Read
    }

    /** Manifest `inputSchema` (a JSON object) converted verbatim to kotlinx JsonObject. */
    private fun inputSchemaOf(tool: org.json.JSONObject): JsonObject {
        val schema = tool.optJSONObject("inputSchema") ?: return JsonObject(emptyMap())
        return runCatching {
            Json.parseToJsonElement(schema.toString()) as? JsonObject
        }.getOrNull() ?: JsonObject(emptyMap())
    }
}

/**
 * In-app-process plugin script runner (Shiina PluginScriptRunner pattern):
 * `sh <script> <argsFile>` / `sh <script>` with stdin, capped capture,
 * forcible timeout kill. [shell] defaults to `/system/bin/sh`.
 */
class PluginScriptRunner(
    private val shell: String = "/system/bin/sh",
) : ScriptRunner {

    override suspend fun run(
        script: File,
        argsFile: File,
        env: Map<String, String>,
        timeoutMs: Long,
    ): ScriptResult = withContext(Dispatchers.IO) {
        val pb = ProcessBuilder(shell, script.absolutePath, argsFile.absolutePath)
        pb.environment().apply {
            // IMP-125: start from an empty environment so neither the app's
            // inherited env nor every sealed user variable reaches the
            // script — only the keys the caller declared for this run
            // (the `env` argument) plus SHIINA_ARGS_FILE. PATH (inherited,
            // non-secret, needed to find sh's external tools) is restored
            // unless the caller declared its own.
            val inheritedPath = remove("PATH")
            clear()
            if ("PATH" !in env && inheritedPath != null) put("PATH", inheritedPath)
            putAll(env)
            put("SHIINA_ARGS_FILE", argsFile.absolutePath)
        }
        runProcess(pb, stdin = null, timeoutMs = timeoutMs) { !isActive }
    }

    override suspend fun runStdin(
        script: File,
        stdin: String,
        env: Map<String, String>,
        timeoutMs: Long,
    ): ScriptResult = withContext(Dispatchers.IO) {
        val pb = ProcessBuilder(shell, script.absolutePath)
        pb.environment().apply {
            // IMP-125: only the declared keys reach the prompt hook too
            // (empty inherited environment, as in run(), PATH restored).
            val inheritedPath = remove("PATH")
            clear()
            if ("PATH" !in env && inheritedPath != null) put("PATH", inheritedPath)
            putAll(env)
        }
        runProcess(pb, stdin = stdin, timeoutMs = timeoutMs) { !isActive }
    }

    private fun runProcess(
        pb: ProcessBuilder,
        stdin: String?,
        timeoutMs: Long,
        isCancelled: () -> Boolean = { Thread.currentThread().isInterrupted },
    ): ScriptResult {
        val process = pb.start()
        val outF = CompletableFuture.supplyAsync { readCapped(process.inputStream, MAX_OUTPUT_BYTES) }
        val errF = CompletableFuture.supplyAsync { readCapped(process.errorStream, MAX_OUTPUT_BYTES) }
        if (stdin != null) {
            CompletableFuture.runAsync {
                runCatching { process.outputStream.use { it.write(stdin.toByteArray(Charsets.UTF_8)) } }
            }
        } else {
            // IMP-125: close stdin when there is nothing to send, or a script
            // waiting on stdin blocks until the timeout kill.
            runCatching { process.outputStream.close() }
        }
        // Wait in slices so a cancelled caller (coroutine cancel interrupts
        // no blocking waitFor) still reaps the child instead of orphaning it:
        // on cancel, kill the process group and stop waiting.
        val deadlineNanos = System.nanoTime() + timeoutMs.coerceAtLeast(1) * 1_000_000L
        var finished = false
        var cancelled = false
        while (true) {
            val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000L
            if (remainingMs <= 0) break
            if (isCancelled()) { cancelled = true; break }
            if (process.waitFor(minOf(remainingMs, 100L), TimeUnit.MILLISECONDS)) { finished = true; break }
        }
        if (cancelled) {
            killProcessGroup(process)
            process.waitFor(2, TimeUnit.SECONDS)
            throw kotlinx.coroutines.CancellationException("plugin script cancelled")
        }
        if (!finished) {
            // IMP-125: kill the process group (shell + children it spawned),
            // not just the shell, so no orphan keeps running past timeout.
            killProcessGroup(process)
            process.waitFor(2, TimeUnit.SECONDS)
        }
        val exitCode = if (finished) process.exitValue() else -1
        fun read(f: CompletableFuture<String>): String =
            runCatching { f.get(2, TimeUnit.SECONDS) }.getOrDefault("")
        return ScriptResult(exitCode, read(outF), read(errF), !finished)
    }

    /** Kill [process] and its descendants, best-effort: TERM then KILL. */
    private fun killProcessGroup(process: Process) {
        // Best-effort descendant walk (minSdk 29 => ProcessHandle available):
        // snapshot descendants before the parent dies, TERM them, then
        // destroyForcibly the parent and KILL any survivors.
        val descendants = runCatching {
            process.toHandle().descendants().iterator().asSequence().toList()
        }.getOrDefault(emptyList())
        descendants.forEach { runCatching { it.destroy() } }
        runCatching { process.destroy() }
        descendants.forEach { runCatching { it.destroyForcibly() } }
        runCatching { process.destroyForcibly() }
        // /system/bin/sh children share the process group on Android; a
        // group kill also reaps grandchildren (sleep, curl, …) the shell
        // spawned that ProcessHandle may miss after reparenting. The pid
        // is read reflectively (libcore ProcessImpl); when unavailable
        // the destroyForcibly above is the fallback.
        runCatching {
            val pidField = process.javaClass.getDeclaredField("pid")
            pidField.isAccessible = true
            val pid = pidField.getInt(process)
            if (pid > 0) {
                Runtime.getRuntime().exec(
                    arrayOf("/system/bin/sh", "-c", "kill -TERM -$pid 2>/dev/null; kill -KILL -$pid 2>/dev/null"),
                ).waitFor(2, TimeUnit.SECONDS)
            }
        }
    }

    private companion object {
        /** Plugin script output kept in memory at most this much; the rest is drained and dropped. */
        const val MAX_OUTPUT_BYTES = 1_000_000
    }
}

/** Reads [input] up to [maxBytes], then drains the remainder so the writer never blocks on a full pipe. */
internal fun readCapped(input: InputStream, maxBytes: Int): String {
    val out = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(8192)
    var total = 0
    while (total < maxBytes) {
        val n = input.read(chunk, 0, minOf(chunk.size, maxBytes - total))
        if (n < 0) break
        out.write(chunk, 0, n)
        total += n
    }
    while (input.read(chunk) >= 0) { /* drain */ }
    return String(out.toByteArray(), Charsets.UTF_8)
}

/**
 * Prompt-transform hook (Shiina PluginPromptHook pattern): runs each
 * plugin's transform script in order (stdin = current prompt, stdout =
 * rewritten prompt); a script that times out or exits nonzero leaves the
 * prompt unchanged. Results cached per (prompt, model name) instance.
 * scripts get `SHIINA_MODEL` in their environment.
 */
class PluginPromptHook(
    private val plugins: List<File>,
    private val runner: ScriptRunner = PluginScriptRunner(),
    private val modelName: () -> String = { "" },
    private val env: () -> Map<String, String> = { emptyMap() },
    private val timeoutMs: Long = 3_000,
) {
    private val cache = mutableMapOf<String, String>()

    suspend fun transform(prompt: String): String {
        if (plugins.isEmpty()) return prompt
        val key = prompt + "\u0000" + modelName()
        cache[key]?.let { return it }
        var out = prompt
        for (script in plugins) {
            val result = runner.runStdin(
                script, out, env() + ("SHIINA_MODEL" to modelName()), timeoutMs,
            )
            if (!result.timedOut && result.exitCode == 0) out = result.stdout
        }
        cache[key] = out
        return out
    }
}
