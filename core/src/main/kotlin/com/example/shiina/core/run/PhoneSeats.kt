package com.example.shiina.core.run

import kotlinx.coroutines.CompletableDeferred

/**
 * 手机座位:「同时操作手机」的名额(见 docs/design/specs/2026-11-28-phone-seats-design.md)。
 * 聊天、查网页、跑沙箱不占座位;任务第一次碰手机时 [take],收尾时 [release]。
 *
 * - 座位数由 [count] 每次现读,设置改小时不抢已占的座位,只是放出来的座位不再补给等待者,直到持有数降到新上限以下。
 * - 满了按先来先等排队;等待者被取消时从队里移出,座位若已交给它就转给下一位,不会被吞掉。
 * - 所有查与改都在 `synchronized(this)` 里;[take] 的 onWait 在锁外调用(调用方会在里面发布界面状态)。
 * P26 (core copy; Mika keeps seats in app/task, Shiina core owns the pure queue).
 */
class PhoneSeats(private val count: () -> Int) {
    private class Waiter(val owner: String) {
        val granted = CompletableDeferred<Unit>()
    }

    /** 按占座先后排列。 */
    private val holding = LinkedHashSet<String>()
    private val queue = ArrayDeque<Waiter>()

    /**
     * 为 [owner] 取一个座位。已持有直接返回;有空座(且没人在排)立即占下;
     * 否则以当时的持有者(按占座先后)调一次 [onWait],然后挂起排队,轮到时返回。
     */
    suspend fun take(owner: String, onWait: (holders: List<String>) -> Unit) {
        val woken: List<Waiter>
        // 为空表示已经拿到座位;否则是排进队里的等待者和当时的持有者。
        val queued: Pair<Waiter, List<String>>?
        synchronized(this) {
            if (owner in holding) return
            woken = fill()
            // fill 可能正好让排在队里的同一个 owner 拿到了座位。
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
                // 被取消(或 onWait 抛错):还在队里就移出;座位已交给它就放掉,转给下一位。
                val next = synchronized(this) {
                    if (!queue.remove(waiter) && holding.remove(waiter.owner)) fill() else emptyList()
                }
                wake(next)
            }
        }
    }

    /** 放掉 [owner] 的座位(不持有也不报错),空出的座位按先来先等交给等待者。 */
    fun release(owner: String) {
        val woken = synchronized(this) {
            if (holding.remove(owner)) fill() else emptyList()
        }
        wake(woken)
    }

    fun holders(): List<String> = synchronized(this) { holding.toList() }

    fun waiting(): List<String> = synchronized(this) { queue.map { it.owner } }

    fun holds(owner: String): Boolean = synchronized(this) { owner in holding }

    /** 在锁内把空座按队列顺序记给等待者,返回要唤醒的那些;唤醒放到锁外做。 */
    private fun fill(): List<Waiter> {
        val woken = mutableListOf<Waiter>()
        while (queue.isNotEmpty()) {
            val head = queue.first()
            // 同一 owner 已持有时不再多占一座,直接放行。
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

/** 等手机座位时写的那句:说出在用手机的那个对话;取不到标题就说「另一个任务」。 */
fun seatWaitCopy(title: String?): String =
    if (title.isNullOrBlank()) "Another task is using the phone" else "Waiting for the phone — $title is using it"

/** 点这件任务的提示时打开哪个对话:等手机座位时是占着手机的那个对话,其余是它自己的对话 [own]。 */
fun jumpTarget(state: com.example.shiina.core.agent.TaskState, own: String): String =
    (state as? com.example.shiina.core.agent.TaskState.Held)?.reason?.ref ?: own

/** 此刻最多能同时操作手机的任务数(手机座位);[reason] 说明为什么只能一个(设置页显示),没有限制时为空。 */
data class ParallelLimit(val max: Int, val reason: String?)

/**
 * 任务总数上限:宽的常量,只防一下子开太多;同时操作手机的任务数另由手机座位([ParallelCapability])限制。
 * 低内存设备放得更紧。
 */
object TaskCapacity {
    const val TOTAL = 4
    const val LOW_RAM = 2

    fun max(lowRam: Boolean): Int = if (lowRam) LOW_RAM else TOTAL
}

/**
 * 按设备能力决定手机座位数(同时操作手机的任务数):每块虚拟屏要有独立焦点(安卓 14+);低内存设备只一个;
 * 其余按用户设定的上限,限定在 1–3。[sdk]/[lowRam] 由宿主现读设备后传入,核心不碰 Android。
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
