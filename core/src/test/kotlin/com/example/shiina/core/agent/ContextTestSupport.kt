package com.example.shiina.core.agent

import com.example.shiina.core.model.Message
import com.example.shiina.core.model.Part

/** In one request, remove the runtime state appended at the end of each step, so tool results and hints can be viewed at their old positions. */
internal fun List<Message>.withoutRuntime(): List<Message> = map(ContextBuilder::withoutRuntimeState).filter { it.parts.isNotEmpty() }

/** Message text (excluding runtime state): context envelopes are unwrapped to their body, everything else as-is. */
internal fun Message.plainText(): String = ContextBuilder.withoutRuntimeState(this).let { m ->
    ContextBuilder.bodyOf(m) ?: m.parts.filterIsInstance<Part.Text>().joinToString("") { it.text }
}

/** Bodies of one kind of context, in order of appearance. */
internal fun List<Message>.contextBodies(vararg kinds: ContextKind): List<String> =
    withoutRuntime().filter { ContextBuilder.kindOf(it) in kinds }.mapNotNull { ContextBuilder.bodyOf(it) }

/** Runtime-state bodies within one request, in order of appearance. */
internal fun List<Message>.runtimeStates(): List<String> = flatMap { it.parts }.filterIsInstance<Part.Text>()
    .filter { ContextBuilder.kindOf(it.text) == ContextKind.RuntimeState }
    .map { ContextBuilder.bodyOf(com.example.shiina.core.model.Message(com.example.shiina.core.model.Role.User, listOf(it), com.example.shiina.core.model.Author.Shiina))!! }
