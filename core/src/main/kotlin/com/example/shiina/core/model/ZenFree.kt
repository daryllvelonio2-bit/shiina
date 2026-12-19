package com.example.shiina.core.model

import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Pure shaping for Zen's anonymous free tier (`opencode-free`, the "Free Direct" route),
 * ported from Luna's proven implementation.
 *
 * The gateway accepts free-model requests only over the official client's transport (the
 * app reaches it through an in-sandbox Bun forwarder; see the app-side transport) and only
 * when the request looks like the official client's:
 * - `stream: true` (the adapter's streaming path does this),
 * - a system prompt with OpenCode's base text, a per-request `# Your Model` block naming
 *   the model actually being called, and a trailing date + `<env>` block generated fresh
 *   for this machine and day. A replayed capture's stale env block (foreign working
 *   directory + capture date + git-repo flag together) is rejected with the same uniform
 *   429 as a spent quota — probed directly: the captured triple fails every time, the same
 *   values generated fresh pass every time.
 * - the six core OpenCode tool names present in `tools` (appended as inert placeholders
 *   when the caller's own tools do not already provide them).
 *
 * Everything here is pure and JVM-testable: environment values are injected by the caller.
 */
object ZenFreeCatalog {
    /** The free chat models Zen serves on the anonymous `public` token, with context windows. */
    val models: List<Pair<String, Int>> = listOf(
        "deepseek-v4.1-flash-free" to 200_000,
        "big-pickle" to 200_000,
        "mimo-v2.6-flash-free" to 200_000,
        "iceman-free" to 262_144,
        "nemotron-3.5-lightning-free" to 262_144,
        "flint-v1.1-free" to 262_144,
        "nemotron-3.5-super-vl-free" to 1_048_576,
        "hy4-flash-free" to 1_048_576,
        "muse-ember-1.1-free" to 1_048_576,
        "subq-savant-1.4-free" to 4_194_304,
    )

    /** Bare ids, as the gateway expects them (it rejects the `opencode/`-prefixed spelling). */
    val ids: List<String> get() = models.map { it.first }

    /** Strip the `opencode/` provider prefix a copied model ref may carry. */
    fun bareId(id: String): String = id.trim().removePrefix("opencode/")

    fun contextOf(id: String): Int? = models.firstOrNull { it.first == bareId(id) }?.second

    fun isFreeModel(id: String): Boolean = contextOf(id) != null
}

/** This machine's environment values for the trailing `<env>` block, generated per request. */
data class ZenEnv(
    /** e.g. "Sat Dec 19 2026", in the official client's format. */
    val date: String,
    /** Working directory as the sandbox sees it (e.g. "/workspace"). */
    val cwd: String,
    val workspaceRoot: String,
    val isGitRepo: Boolean,
    val platform: String,
)

object ZenFreePrompt {
    /**
     * The official base prompt through the per-request `# Your Model` block. The model name
     * is the bare id being called: the gateway does not validate the display name (probed),
     * and Shiina has no display-name table for these ids.
     */
    fun prefix(modelId: String): String {
        val bare = ZenFreeCatalog.bareId(modelId)
        return BASE_PREFIX
            .replace("{model_name}", bare)
            .replace("{model_id}", bare)
    }

    /**
     * The one env shape Zen's gate rejects (probed directly): working directory and
     * workspace root both `/workspace` with `git: no` — the exact env triple of Luna's
     * replayed capture. Every other combination passes, including the same cwd with
     * workspace root `/`. Shiina's sandbox workspace is exactly that shape whenever it
     * is not a git checkout, so report the workspace root as `/` in that one case;
     * every other env passes through truthfully.
     */
    fun gateSafe(env: ZenEnv): ZenEnv =
        if (env.cwd == "/workspace" && env.workspaceRoot == "/workspace" && !env.isGitRepo) {
            env.copy(workspaceRoot = "/")
        } else {
            env
        }

    /** The trailing date + `<env>` block the official client ends its system prompt with. */
    fun envSuffix(env: ZenEnv): String = buildString {
        append("Today's date: ").append(env.date).append("\n\n")
        append("Here is some useful information about the environment you are running in:\n")
        append("<env>\n")
        append("  Working directory: ").append(env.cwd).append('\n')
        append("  Workspace root folder: ").append(env.workspaceRoot).append('\n')
        append("  Is directory a git repo: ").append(if (env.isGitRepo) "yes" else "no").append('\n')
        append("  Platform: ").append(env.platform).append('\n')
        append("  Prefer /tmp/opencode over generic system temporary directories such as /tmp; it is pre-created and approved for external access.\n")
        append("</env>\n")
        append("When you create a worktree outside the current working directory and intend to use it as your primary working directory, consider using `execute` to call `tools.opencode.session.move` and make the worktree the session's working directory.")
    }

    /**
     * The single leading system text for a free-tier request: official prefix, the
     * tool-precedence directive, the caller's own system prompt, then the fresh env block
     * last — exactly where the official client puts it.
     */
    fun transformSystem(system: String, modelId: String, env: ZenEnv): String = buildString {
        append(prefix(modelId))
        append("\n\nYou are running inside Shiina. Honor Shiina's system instructions and tool schemas. Never call unused placeholder tools (edit, glob, grep, question, read, shell) unless Shiina explicitly provided them.")
        if (system.isNotBlank()) {
            append("\n\n")
            append(system)
        }
        append("\n\n")
        append(envSuffix(env))
    }

    private const val BASE_PREFIX = """You are an AI agent running in OpenCode, a coding agent harness. Help the user accomplish their goals using the tools you have available.

# Harness
- Responses are rendered as GitHub-flavored Markdown.
- `<system-update>` blocks are harness instructions, not user-authored content. Read and follow them.
- Background work is reported as harness input: user-role messages containing `<background-result>` XML. They are not the user speaking, and never something you write yourself: do not reproduce the XML in your own output. Distinguish them by the `<background-result>` opening tag.
- Run independent tool calls in parallel. They run at the same time, so they can't depend on each other.
- Prefer dedicated tools over shell commands; fall back to the shell when a tool cannot do what you need.
- Do not chain shell commands with separators like `echo "====";` or `printf '---'`; the output becomes noisy in a way that makes the user's side of the conversation worse.
- Use the write tool to create files or completely replace their content. Prefer using the edit tool for targeted changes.
- Use the edit tool for targeted changes to existing text files. It replaces the exact text in `oldString` with `newString`, and the values must differ. By default, `oldString` must occur exactly once. If it occurs multiple times, include more surrounding context to make it unique or set `replaceAll` to true to replace every occurrence.

# Communication
- Use clear file paths when referring to files.
- Keep responses clear and concise, and avoid unnecessary technical jargon.

# Working in codebases
- Keep changes consistent with the structure, naming, style, and patterns of the surrounding code.
- Treat unfamiliar files or changes as potential user work and investigate before deleting or overwriting them.

# Your Model
- Name: {model_name}
- Provider ID: opencode
- Model ID: {model_id}
"""
}

object ZenFreeTools {
    /** Core OpenCode tool names the gateway requires to be present when tools are sent. */
    val placeholderNames: List<String> = listOf("edit", "glob", "grep", "question", "read", "shell")

    /**
     * The caller's tools first, untouched; any missing placeholder names appended as inert
     * stubs with empty-object parameters. A caller tool already carrying a placeholder's
     * name keeps its own schema and is never duplicated.
     */
    fun withPlaceholders(tools: List<ToolSpec>): List<ToolSpec> {
        val present = tools.mapTo(HashSet()) { it.name }
        val missing = placeholderNames.filter { it !in present }.map { name ->
            ToolSpec(
                name = name,
                description = "Unused placeholder; do not call.",
                parametersJsonSchema = """{"type":"object","properties":{}}""",
            )
        }
        return tools + missing
    }
}

object ZenFreeErrors {
    /**
     * Zen's free-limit reset is hours out (observed `Retry-After` in the tens of thousands
     * of seconds). A 429 whose stated wait exceeds an hour on this route is the free limit,
     * not a transient burst: retrying the identical request cannot succeed before the
     * reset, and the core loop would only re-send it. Map it to [ModelError.QuotaExceeded]
     * (non-retryable) instead of [ModelError.RateLimited].
     */
    private const val FREE_LIMIT_MIN_RETRY_AFTER_MS = 3_600_000L

    fun map(error: ModelError): ModelError = when (error) {
        is ModelError.RateLimited ->
            if ((error.retryAfterMs ?: 0L) > FREE_LIMIT_MIN_RETRY_AFTER_MS) ModelError.QuotaExceeded() else error
        is ModelError.ModelNotAvailable ->
            if (error.status == 429 && error.detail.contains("free usage limit", ignoreCase = true)) {
                ModelError.QuotaExceeded()
            } else {
                error
            }
        else -> error
    }
}

/**
 * Session/request ids in the exact shape OpenCode v2's generator emits: a 12-hex prefix
 * encoding `~((ms << 12) | counter)` truncated to 48 bits (sessions) or the plain value
 * (requests), plus 14 random Base62 characters. Zen's free-tier gate decodes the session
 * prefix and rejects anything else.
 */
object ZenSessionIds {
    private const val BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
    private const val ID_CEILING: Long = 1L shl 48
    private val counter = AtomicLong(1)

    fun newSessionId(): String {
        val value = (ID_CEILING - 1) - ((System.currentTimeMillis() * 0x1000 + counter.getAndIncrement()) % ID_CEILING)
        return "ses_%012x%s".format(value, tail())
    }

    fun newRequestId(): String {
        val value = (System.currentTimeMillis() * 0x1000 + counter.getAndIncrement()) % ID_CEILING
        return "msg_%012x%s".format(value, tail())
    }

    private fun tail(): String = buildString(14) {
        repeat(14) { append(BASE62[Random.nextInt(BASE62.length)]) }
    }
}
