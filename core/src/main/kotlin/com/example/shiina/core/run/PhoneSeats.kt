package com.example.shiina.core.run

import kotlinx.coroutines.CompletableDeferred

/**
 * Phone seats: slots for "operating the phone at the same time" (see docs/design/specs/2026-11-28-phone-seats-design.md).
 * Chat, web lookups, and sandbox runs do not take a seat; a task [take]s one the first time it touches the phone, and [release]s it at finish.
 *
 * - - The seat count is read fresh from [count] each time; lowering it in settings does not seize occupied seats, it only stops released seats being refilled for waiters until the held count drops below the new cap.
 * - - When full, waiters queue first-come-first-served; a cancelled waiter leaves the queue, and a seat already handed to it passes to the next waiter instead of vanishing.
 * - - Every check and change is inside `synchronized(this)`; [take]'s onWait runs outside the lock (the caller publishes UI state inside it).
 * P26 (core copy; Shiina keeps seats in app/task, Shiina core owns the pure queue).
 */
class PhoneSeats(private val count: () -> Int) {
    private class Waiter(val owner: String) {
        val granted = CompletableDeferred<Unit>()
    }

    /** Ordered by seat-taking order. */
    private val holding = LinkedHashSet<String>()
    private val queue = ArrayDeque<Waiter>()

    /**
     * Take a seat for [owner]. Already holding one returns immediately; a free seat (and nobody queuing) is taken at once;
     * otherwise call [onWait] once with the current holders (in seat-taking order), then suspend in the queue and return when one's turn comes.
     */
    suspend fun take(owner: String, onWait: (holders: List<String>) -> Unit) {
        val woken: List<Waiter>
        // Null means a seat was already obtained; otherwise the queued waiter and the holders at that moment.
        val queued: Pair<Waiter, List<String>>?
        synchronized(this) {
            if (owner in holding) return
            woken = fill()
            // fill fill may have just handed a seat to the same owner queued in line.
            queued = if (owner in holding) {
                null
            } else if (queue.isEmpty() && holding.size < count()) {
                holding += owner
                null
            } else {
                val waiter = Waiter(owner)
                queue.addLast(waiter)
                waiter to holding.toList()
            }
        }
        wake(woken)
        val (waiter, snapshot) = queued ?: return
        var got = false
        try {
            onWait(snapshot)
            waiter.granted.await()
            got = true
        } finally {
            if (!got) {
                // Cancelled (or onWait threw): leave the queue if still in it; if a seat was already handed over, release it to the next waiter.
                val next = synchronized(this) {
                    if (!queue.remove(waiter) && holding.remove(waiter.owner)) fill() else emptyList()
                }
                wake(next)
            }
        }
    }

    /** Release [owner]'s seat (no error if not holding one); the freed seat goes to waiters first-come-first-served. */
    fun release(owner: String) {
        val woken = synchronized(this) {
            if (holding.remove(owner)) fill() else emptyList()
        }
        wake(woken)
    }

    fun holders(): List<String> = synchronized(this) { holding.toList() }

    fun waiting(): List<String> = synchronized(this) { queue.map { it.owner } }

    fun holds(owner: String): Boolean = synchronized(this) { owner in holding }

    /** Under the lock, record free seats for waiters in queue order and return those to wake; waking happens outside the lock. */
    private fun fill(): List<Waiter> {
        val woken = mutableListOf<Waiter>()
        while (queue.isNotEmpty()) {
            val head = queue.first()
            // The same owner already holds a seat, so take no extra one and pass straight through.
            if (head.owner !in holding) {
                if (holding.size >= count()) break
                holding += head.owner
            }
            queue.removeFirst()
            woken += head
        }
        return woken
    }

    private fun wake(woken: List<Waiter>) {
        woken.forEach { it.granted.complete(Unit) }
    }
}

/** The line written while waiting for a phone seat: names the conversation using the phone; without a title, says "another task". */
fun seatWaitCopy(title: String?): String =
    if (title.isNullOrBlank()) "Another task is using the phone" else "Waiting for the phone — $title is using it"

/** Which conversation opens when this task's prompt is tapped: while waiting for a phone seat, the conversation holding the phone; otherwise its own [own]. */
fun jumpTarget(state: com.example.shiina.core.agent.TaskState, own: String): String =
    (state as? com.example.shiina.core.agent.TaskState.Held)?.reason?.ref ?: own

/** How many tasks may operate the phone at once right now (phone seats); [reason] explains why only one (shown on the settings page), empty when unlimited. */
data class ParallelLimit(val max: Int, val reason: String?)

/**
 * Overall task cap: a wide constant that only guards against opening too many at once; how many may operate the phone simultaneously is separately limited by phone seats ([ParallelCapability]).
 * Low-memory devices are held tighter.
 */
object TaskCapacity {
    const val TOTAL = 4
    const val LOW_RAM = 2

    fun max(lowRam: Boolean): Int = if (lowRam) LOW_RAM else TOTAL
}

/**
 * Decide the phone seat count (how many tasks operate the phone at once) from device capability: each virtual display needs its own focus (Android 14+); a low-memory device gets only one;
 * the rest use the user-set cap, limited to 1-3. [sdk]/[lowRam] are read live by the host and passed in; core does not touch Android.
 */
object ParallelCapability {
    const val MIN_SDK = 34
    const val DEFAULT_MAX = 2
    private const val MAX = 3

    fun detect(sdk: Int, lowRam: Boolean, userMax: Int): ParallelLimit = when {
        sdk < MIN_SDK -> ParallelLimit(1, "Parallel phone use needs Android 14 or newer")
        lowRam -> ParallelLimit(1, "This device has little memory, so only one task can use the phone at a time")
        else -> ParallelLimit(userMax.coerceIn(1, MAX), null)
    }
}
