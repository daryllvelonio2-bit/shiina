package com.example.shiina.core.prompt

import com.example.shiina.core.model.ToolSpec
import java.security.MessageDigest

/** Version of this task's prompt: digest of the system prompt plus tool definitions, written into run records; comparative evaluation uses it to distinguish prompt versions. */
object PromptVersion {
    fun of(system: String, tools: List<ToolSpec>): String {
        val text = system + tools.joinToString("") { "\n\n" + it.name + "\n" + it.description + "\n" + it.parametersJsonSchema }
        return MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).take(6).joinToString("") { "%02x".format(it) }
    }
}
