package com.example.shiina.core.prompt

import java.util.concurrent.ConcurrentHashMap

/**
 * Prompts shipped with the app, all under the resource directory prompts/, layered as in prompts/README.md:
 * system/ identity (L0), capabilities/ one section per capability (L1), tools/ description of each tool, feedback/ feedback from tools and the main loop to the model,
 * roles/ internal roles (grading criteria, verification, description, localization...).
 * {{name}} in the text is filled by the caller; unfilled placeholders error directly and are not sent to the model.
 */
object Prompts {
    private val cache = ConcurrentHashMap<String, String>()

    /** Resource text as-is (leading and trailing whitespace removed). */
    fun read(path: String): String = cache.getOrPut(path) {
        checkNotNull(Prompts::class.java.getResourceAsStream("/prompts/$path")) { "missing prompts/$path" }
            .bufferedReader(Charsets.UTF_8).use { it.readText() }.trim()
    }

    fun system(name: String): String = read("system/$name.md")

    fun capability(name: String): String = read("capabilities/$name.md")

    fun role(name: String): String = read("roles/$name.md")

    /** Short description when the entry tool group is folded (prompts/entries/<tool name>.md). */
    fun entry(tool: String): String = read("entries/$tool.md")

    /** Description of a tool sent to the model (prompts/tools/<file>.md), with placeholders filled. */
    fun tool(file: String, vararg vars: Pair<String, Any?>): String = fill(read("tools/$file.md"), vars.toMap())

    /** Single-pass replacement: values filled in (on-screen text, the user's words) keep any {{...}} inside them as-is. */
    fun fill(template: String, vars: Map<String, Any?>): String = PLACEHOLDER.replace(template) { m ->
        val k = m.groupValues[1]
        check(k in vars) { "unfilled placeholder {{$k}} in: ${template.take(80)}" }
        vars[k].toString()
    }

    private val PLACEHOLDER = Regex("\\{\\{([a-z0-9_]+)\\}\\}")
}
