package com.example.shiina.core.tool

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * Where the time of one tool call goes: waiting for the UI to settle ([settleMs]), typing in chunks ([typeMs]), reading the control tree,
 * screenshotting for the model, recognizing on-screen text, and the action itself (injected gestures, key presses, [Part.Gesture]). The execution entry point installs one per call (coroutine context);
 * core and the port each record into it at those places; when none is installed (calls from elsewhere) nothing is recorded. It only goes into the run record, to see where a step was slow.
 *
 * The parts do not overlap: work nested inside another part (a screen read inside a settle wait, waiting for the frame to stabilise before recognizing text) counts only toward the outermost part,
 * so the parts sum to no more than this call's duration; the remainder is finding controls, verifying, assembling results, and the like.
 *
 * [nanoTime] is the clock used for timing; tests substitute a controllable one.
 */
class StepTimer(private val nanoTime: () -> Long = System::nanoTime) : AbstractCoroutineContextElement(StepTimer) {
    enum class Part { Settle, Type, Read, Shot, Ocr, Gesture }

    private val spent = Array(Part.entries.size) { AtomicLong() }
    private val depth = AtomicInteger()

    fun ms(part: Part): Long = spent[part.ordinal].get()
    val settleMs: Long get() = ms(Part.Settle)
    val typeMs: Long get() = ms(Part.Type)

    companion object Key : CoroutineContext.Key<StepTimer> {
        /** Records [block]'s duration into [part]; work nested inside another part is not recorded. */
        suspend fun <T> measure(part: Part, block: suspend () -> T): T {
            val t = coroutineContext[StepTimer] ?: return block()
            if (t.depth.getAndIncrement() > 0) return try { block() } finally { t.depth.decrementAndGet() }
            val start = t.nanoTime()
            try {
                return block()
            } finally {
                t.spent[part.ordinal].addAndGet((t.nanoTime() - start) / 1_000_000)
                t.depth.decrementAndGet()
            }
        }

        /** Waiting for the UI to settle, waiting for the UI to change. */
        suspend fun <T> settle(block: suspend () -> T): T = measure(Part.Settle, block)

        /** Typing in chunks like a person. */
        suspend fun <T> typing(block: suspend () -> T): T = measure(Part.Type, block)
    }
}
