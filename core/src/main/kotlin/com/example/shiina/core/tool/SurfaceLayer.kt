package com.example.shiina.core.tool

import kotlinx.serialization.json.JsonObject

/**
 * The layer that capabilities with a surface (phone, web) share, doing its work around each call: which surface is being operated,
 * looking before and after an action to report the real effect, attaching the screen after the action, waiting for the screen to settle,
 * and its current shape. The dispatcher reaches it only through this interface and knows nothing about screen reads, elements, or ids;
 * the wiring layer supplies the implementation at startup. A surface is named by the capability id.
 */
internal interface SurfaceLayer {
    /** The surface being operated right now; with no call in flight, the last one operated successfully, and the first one at task start. */
    val current: String

    /** A call starts, acting on the screen named [id]; when it is not a surface or absent, the current one is kept. */
    fun enter(id: String?)

    /** That call ends; when [succeeded], its surface becomes the most recently operated one. */
    fun leave(succeeded: Boolean)

    /** Which surface this tool acts on; null when it is not a screen tool. */
    fun surfaceOf(tool: AgentTool?): String?

    /** The result handed to the model when a tool for this surface is driven with another surface's ids (it does not run); null when unrecognized or not misapplied. */
    fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution?

    /** This call was not on the interface (or never reached [around]): the action target left by the last one is dropped. */
    fun skip()

    /**
     * Wraps one tool run: prepares on the interface side first, hands [body] whether the interface side reports the real effect this time,
     * then finishes on the interface side (attach the screen diff per [inlineScreen], attach the picture, report the effect, clear the
     * points obtained by looking at the picture).
     */
    suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution): ToolExecution

    /** While on, write actions capture the target element and anchor before running (set by the loop when the replay switch is on). */
    var captureTargets: Boolean

    /** For run records: the port id the model id maps to right now; empty when none. */
    fun portRecord(tool: AgentTool?, args: JsonObject): JsonObject

    /** Which reads the model can still see right now (by id). */
    fun setVisible(ids: Set<String>)

    /** Waits for the most recently operated surface to settle, at most [timeoutMs]; returns anyway when the state cannot be read. */
    suspend fun settle(timeoutMs: Long)

    /** Text visible right now on the most recently operated surface (one entry per element, no ids registered); empty when unreadable. */
    suspend fun visibleText(): List<String>

    /**
     * Waits on the most recently operated surface until [until] holds, or stops early on something unexpected, at the time limit, or
     * when [interrupted] is true (the user cut in); time comes from [clock]. The screen read registers no ids.
     */
    suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean): UntilOutcome

    /** A frame of the most recently operated surface right now and its picture id; null when protected or ungrabbable. */
    suspend fun imageNow(): Pair<ByteArray, Int>?

    /** The current shape (content and picture at the same moment); null when nothing is open. The observation is not in the ledger yet. */
    suspend fun viewNow(): ToolDispatcher.Glance?

    /** The version of that place right now (a page's mobile or desktop version); null when absent or unreadable. */
    suspend fun mode(): String?
}

/** A task with no surfaces at all (a round in a group chat where the owner is not speaking, chat only): nothing to look at or wait for, calls just run. */
internal object NoSurfaces : SurfaceLayer {
    override val current: String get() = ""
    override fun enter(id: String?) {}
    override fun leave(succeeded: Boolean) {}
    override fun surfaceOf(tool: AgentTool?): String? = null
    override fun misaimed(tool: AgentTool, args: JsonObject, tools: ToolIndex): ToolExecution? = null
    override fun skip() {}
    override suspend fun around(tool: AgentTool, args: JsonObject, inlineScreen: Boolean, body: suspend (reportsEffect: Boolean) -> ToolExecution) = body(false)
    override var captureTargets: Boolean = false
    override fun portRecord(tool: AgentTool?, args: JsonObject) = JsonObject(emptyMap())
    override fun setVisible(ids: Set<String>) {}
    override suspend fun settle(timeoutMs: Long) {}
    override suspend fun visibleText(): List<String> = emptyList()
    override suspend fun waitUntil(until: Until, clock: () -> Long, interrupted: () -> Boolean) = UntilOutcome(false, UntilOutcome.TIMEOUT, 0)
    override suspend fun imageNow(): Pair<ByteArray, Int>? = null
    override suspend fun viewNow(): ToolDispatcher.Glance? = null
    override suspend fun mode(): String? = null
}
