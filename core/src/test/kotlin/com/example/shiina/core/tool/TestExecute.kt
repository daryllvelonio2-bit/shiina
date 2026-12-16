package com.example.shiina.core.tool

import com.example.shiina.core.model.Part
import kotlinx.serialization.json.JsonObject
import com.example.shiina.core.assembly.toolDispatcher

/** Drives the dispatcher directly in tests (tests the tool itself, not execution order); product code can only obtain the credential through the execution entry point. */
internal suspend fun ToolDispatcher.execute(call: Part.ToolCall, step: Int? = null, sub: SubActions? = null): ToolExecution =
    execute(call, ActionPass(), step, sub)

/** Asks for a tool's declaration by name in tests (product code asks this task's dispatcher). */
internal fun isWritingTool(name: String, @Suppress("UNUSED_PARAMETER") args: JsonObject): Boolean = toolDispatcher(FakeScreen()).writesScreen(name)

internal fun isSandboxTool(name: String): Boolean = toolDispatcher(FakeScreen()).index[name]?.capability == "sandbox"
