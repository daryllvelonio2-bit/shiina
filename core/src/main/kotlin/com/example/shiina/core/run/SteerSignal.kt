package com.example.shiina.core.run

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * The "the user steered but the model has not seen it yet" signal for this run (provided by [RunInbox]),
 * installed in the run's coroutine context. Calls that lose nothing when cancelled (pure waits, the pause
 * and gap before an action, only-asking-the-vision-model) are wrapped in [waitOrSteer]: as soon as a steer
 * arrives they end early so the model reads the new words right away; actions already started are unaffected.
 */
class SteerSignal internal constructor(internal val pending: StateFlow<Boolean>) : AbstractCoroutineContextElement(SteerSignal) {
    companion object Key : CoroutineContext.Key<SteerSignal>
}

/** The error code a cancelled call reports to the model: nothing was done this time (the wait was cut short, the pre-action pause did not finish) — read the user's new words first. */
const val SKIPPED_FOR_NEW_MESSAGE = "skipped_for_new_message"

/**
 * Runs a [block] that loses nothing when cancelled: if a user steer is already waiting or arrives while it
 * runs, cancel it and return null; otherwise return its result. With no run around (no [SteerSignal]) it
 * simply runs to completion.
 */
suspend fun <T : Any> waitOrSteer(block: suspend () -> T): T? {
    val pending = coroutineContext[SteerSignal]?.pending ?: return block()
    if (pending.value) return null
    return coroutineScope {
        val work = async { block() }
        val steer = async { pending.first { it } }
        select<T?> {
            work.onAwait { steer.cancel(); it }
            steer.onAwait { work.cancel(); null }
        }
    }
}
