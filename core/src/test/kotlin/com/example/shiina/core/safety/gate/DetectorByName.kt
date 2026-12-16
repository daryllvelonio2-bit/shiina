package com.example.shiina.core.safety.gate

import com.example.shiina.core.safety.gate.GateTarget
import com.example.shiina.core.screen.uistate.ScreenSnapshot
import com.example.shiina.core.tool.FakeScreen
import kotlinx.serialization.json.JsonObject
import com.example.shiina.core.assembly.toolDispatcher

/** In tests, judge by tool name: the target is the one the tool declares (the same one the execution entry passes to the judgment). */
private val declarations by lazy { toolDispatcher(FakeScreen()) }

internal fun gateTargetOf(tool: String): GateTarget? = declarations.gateTarget(tool)

internal fun IrreversibleDetector.needsCheck(tool: String, args: JsonObject) = needsCheck(gateTargetOf(tool), args)

internal fun IrreversibleDetector.classify(tool: String, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null) =
    classify(gateTargetOf(tool), args, snapshot, fresh)

internal fun IrreversibleDetector.unresolved(tool: String, args: JsonObject, snapshot: ScreenSnapshot?, fresh: ScreenSnapshot? = null) =
    unresolved(gateTargetOf(tool), args, snapshot, fresh)
