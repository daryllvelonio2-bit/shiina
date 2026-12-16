package com.example.shiina.core.testing

import com.example.shiina.core.model.ToolSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import java.io.File
import java.security.MessageDigest

/**
 * Golden surface of the prompt: written out in full (not a digest), so diffs are directly visible when reviewing changes.
 * Golden files live in core/src/test/resources/prompt-surface/; regenerate with:
 *   ./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots
 */
object PromptSurface {
    private val dir = File(System.getProperty("shiina.promptSurfaceDir") ?: "src/test/resources/prompt-surface")
    private val update = System.getProperty("shiina.updateSnapshots") == "true"

    fun check(name: String, actual: String) {
        val file = File(dir, "$name.txt")
        if (update) {
            file.parentFile.mkdirs()
            file.writeText(actual)
            return
        }
        if (!file.exists()) fail("no golden file ${file.path}; generate it with ./gradlew :core:test --tests '*PromptSurface*' -PupdateSnapshots")
        assertEquals("prompt surface $name changed; if the change is intentional, regenerate it with -PupdateSnapshots", file.readText(), actual)
    }

    /** One capability combination: the full system prompt, then the tools sent to the model (name + definition digest; full definitions are in tools). */
    fun system(system: String, tools: List<ToolSpec>): String = buildString {
        appendLine(system)
        appendLine()
        appendLine("==== tools (${tools.size}) ====")
        tools.forEach { appendLine("${it.name} #${hash(spec(it))}") }
    }

    /** Full picture of one request: the full system prompt, then each tool definition in full, in the order sent to the model. */
    fun layer(system: String, tools: List<ToolSpec>): String = buildString {
        appendLine(system)
        appendLine()
        appendLine("==== tools (${tools.size}) ====")
        tools.forEach { append(spec(it)); appendLine() }
    }

    fun tools(all: List<ToolSpec>): String = buildString {
        all.forEach { append(spec(it)); appendLine() }
    }

    private fun spec(t: ToolSpec) = "## ${t.name}\n${t.description}\n${t.parametersJsonSchema}\n"

    /** Full prompts of the internal roles (criteria, verification, describe, locate, etc.). */
    fun roles(): String = buildString {
        for (name in ROLES) {
            appendLine("## $name")
            appendLine(role(name))
        }
    }

    private val ROLES = listOf("describe", "task_stages", "locate", "memory_extract", "route_match", "skill_draft", "app_knowledge", "app_knowledge_input", "verifier", "stop_summary", "notice_triage", "notice_learn", "miniapp_ai", "miniapp_extract", "miniapp_suggest")

    private fun role(name: String): String =
        checkNotNull(PromptSurface::class.java.getResourceAsStream("/prompts/roles/$name.md")) { "missing role prompt $name" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** A set of label -> text-sent-to-the-model entries, written out one by one. */
    fun entries(items: List<Pair<String, String>>): String = buildString {
        items.forEach { (k, v) -> appendLine("### $k"); appendLine(v) }
    }

    fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
}
