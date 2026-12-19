package com.example.shiina.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZenFreeTest {

    private val env = ZenEnv(
        date = "Sat Dec 19 2026",
        cwd = "/workspace",
        workspaceRoot = "/workspace",
        isGitRepo = false,
        platform = "linux",
    )

    @Test
    fun system_prompt_names_the_called_model_and_ends_with_fresh_env() {
        val shaped = ZenFreePrompt.transformSystem(
            system = "You are Shiina.",
            modelId = "opencode/muse-ember-1.1-free",
            env = env,
        )

        assertTrue(shaped.startsWith("You are an AI agent running in OpenCode"))
        assertTrue(shaped.contains("- Name: muse-ember-1.1-free"))
        assertTrue(shaped.contains("- Provider ID: opencode"))
        assertTrue(shaped.contains("- Model ID: muse-ember-1.1-free"))
        assertFalse("a captured identity must never leak in", shaped.contains("deepseek"))
        assertTrue(shaped.contains("You are Shiina."))

        // Caller's instructions land before the env block, which closes the prompt
        // exactly where the official client puts it.
        val shiinaAt = shaped.indexOf("You are Shiina.")
        val envAt = shaped.indexOf("<env>")
        assertTrue("env block must come after the caller's system text", shiinaAt in 0 until envAt)
        assertTrue(shaped.contains("Today's date: Sat Dec 19 2026"))
        assertTrue(shaped.contains("Working directory: /workspace"))
        assertTrue(shaped.contains("Is directory a git repo: no"))
        assertTrue(shaped.trimEnd().endsWith("make the worktree the session's working directory."))
    }

    @Test
    fun gate_safe_only_adjusts_the_replayed_capture_env_shape() {
        // /workspace + /workspace + git:no is the exact shape Zen rejects (probed live);
        // the same env with workspace root "/" passes.
        assertEquals("/", ZenFreePrompt.gateSafe(env).workspaceRoot)

        val gitCheckout = env.copy(isGitRepo = true)
        assertEquals("/workspace", ZenFreePrompt.gateSafe(gitCheckout).workspaceRoot)

        val elsewhere = env.copy(cwd = "/tmp", workspaceRoot = "/tmp")
        assertEquals("/tmp", ZenFreePrompt.gateSafe(elsewhere).workspaceRoot)

        val mismatched = env.copy(workspaceRoot = "/")
        assertEquals("/", ZenFreePrompt.gateSafe(mismatched).workspaceRoot)
    }

    @Test
    fun blank_system_prompt_still_gets_prefix_and_env() {
        val shaped = ZenFreePrompt.transformSystem("", "deepseek-v4.1-flash-free", env)
        assertTrue(shaped.startsWith("You are an AI agent running in OpenCode"))
        assertTrue(shaped.contains("- Model ID: deepseek-v4.1-flash-free"))
        assertTrue(shaped.contains("<env>"))
    }

    @Test
    fun placeholders_fill_only_missing_core_tool_names() {
        val own = listOf(
            ToolSpec("read_file", "own read", "{}"),
            ToolSpec("read", "own read schema", "{}"),
        )
        val shaped = ZenFreeTools.withPlaceholders(own)

        assertEquals(own, shaped.take(own.size))
        val names = shaped.map { it.name }
        assertEquals("no placeholder may duplicate a caller tool", names.distinct(), names)
        assertEquals(
            listOf("edit", "glob", "grep", "question", "shell"),
            shaped.drop(own.size).map { it.name },
        )
        assertTrue(shaped.drop(own.size).all { it.parametersJsonSchema == """{"type":"object","properties":{}}""" })
    }

    @Test
    fun a_long_retry_after_on_a_429_is_the_free_limit_not_a_burst() {
        // Zen's free-limit reset is ~9-16h out; a burst 429 carries seconds.
        val freeLimit = ZenFreeErrors.map(ModelError.RateLimited(57_819_000L))
        assertTrue(freeLimit is ModelError.QuotaExceeded)

        val burst = ModelError.RateLimited(2_000L)
        assertEquals(burst, ZenFreeErrors.map(burst))
        // RateLimited is a plain class (no structural equality): same instance, not a twin.
        val noWait = ModelError.RateLimited(null)
        assertEquals(noWait, ZenFreeErrors.map(noWait))
    }

    @Test
    fun a_429_naming_the_free_limit_is_quota_exceeded() {
        val notAvailable = ModelError.ModelNotAvailable(
            model = "deepseek-v4.1-flash-free",
            detail = "Free usage limit reached. Free models work in OpenCode",
            status = 429,
        )
        assertTrue(ZenFreeErrors.map(notAvailable) is ModelError.QuotaExceeded)

        val other = ModelError.ModelNotAvailable(model = "x", detail = "not enabled", status = 403)
        assertEquals(other, ZenFreeErrors.map(other))
    }

    @Test
    fun session_and_request_ids_have_the_official_shape() {
        val ses = ZenSessionIds.newSessionId()
        val msg = ZenSessionIds.newRequestId()
        assertTrue(ses.startsWith("ses_"))
        assertEquals(4 + 12 + 14, ses.length)
        assertTrue(msg.startsWith("msg_"))
        assertEquals(4 + 12 + 14, msg.length)
        assertFalse(ZenSessionIds.newSessionId() == ses)
    }

    @Test
    fun catalog_bare_ids_and_contexts() {
        assertEquals("deepseek-v4.1-flash-free", ZenFreeCatalog.bareId("opencode/deepseek-v4.1-flash-free"))
        assertEquals(200_000, ZenFreeCatalog.contextOf("opencode/deepseek-v4.1-flash-free"))
        assertEquals(1_048_576, ZenFreeCatalog.contextOf("muse-ember-1.1-free"))
        assertTrue(ZenFreeCatalog.isFreeModel("big-pickle"))
        assertFalse(ZenFreeCatalog.isFreeModel("gpt-5"))
        assertEquals(10, ZenFreeCatalog.ids.size)
    }
}
