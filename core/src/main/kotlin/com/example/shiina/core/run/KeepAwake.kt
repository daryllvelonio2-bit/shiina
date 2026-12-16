package com.example.shiina.core.run

import com.example.shiina.core.agent.TaskState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 一把唤醒锁的拿/放。实现是宿主的(PowerManager 的屏幕锁/ CPU 锁,在 app task 切片里建);
 * 核心只定形状 + 按任务状态拿放的规则。P32 (pure core; host supplies the lock).
 */
interface WakeLockPort {
    fun acquire()
    fun release()
}

/**
 * 任务在跑时屏幕不熄灭:持有屏幕唤醒锁,不改任何系统设置、不改亮度。
 * 熄屏后系统会丢弃注入的触摸并随后上锁,所以 Agent 干活期间不能让屏幕自动熄灭;
 * 但用户没在操作时屏幕不必全亮,到了系统的超时照常变暗(锁的选型在宿主实现里)。
 *
 * 只在 Running(含等另一个任务用完某个 App)和排在别的任务后面等虚拟屏时持有。等待接管/回答/继续/解锁时屏幕不需要为 Agent 亮着,
 * 再保持 [GRACE_MS](用户多半正要处理,别让屏幕在他眼前熄掉)后释放,任务继续跑时重新持有。
 * 结束、失败、取消立即释放。锁随进程走:宿主异常退出时系统自动收回,不需要持久化恢复。
 * 用户按电源键照样能熄屏(宿主实现不带 ACQUIRE_CAUSES_WAKEUP),这时任务一侧的关卡会让任务等待解锁。
 *
 * CPU 锁用同一套规则,只是 keepThroughEnd:从开跑一直撑到任务收尾(结果送达、账本记好),
 * 等你处理时同样过了宽限就放开,不让一个等回答的任务整晚撑着 CPU。
 */
class KeepAwake(
    private val lock: WakeLockPort,
    private val scope: CoroutineScope,
    /** 到了终态(和开跑前的 Idle)也接着持有、直到 [close]:CPU 锁要撑到结果送达、账本记好;屏幕锁不用。 */
    private val keepThroughEnd: Boolean = false,
    private val graceMs: Long = GRACE_MS,
) {
    private var held = false
    private var pendingRelease: Job? = null
    private var closed = false

    @Synchronized
    fun onState(state: TaskState) {
        if (closed) return
        when (state) {
            is TaskState.Running -> hold()
            // 排在别的任务后面等虚拟屏:还在干活、不用你处理,照样持有;
            // 宽限后放开的话,那个任务一结束、放开它那份,屏幕就可能当场熄掉,接着建屏开干时只能等解锁。
            // 等手机座位不算:等多久没准(占座的可能正等你回话),不替别的任务撑着屏幕;拿到座位后熄屏走正常的解锁
            is TaskState.Held -> if (state.reason.queued) hold() else releaseLater()
            TaskState.Idle, is TaskState.Succeeded, is TaskState.Failed, TaskState.Cancelled -> if (keepThroughEnd) hold() else release()
            else -> releaseLater()
        }
    }

    private fun hold() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (!held) {
            lock.acquire()
            held = true
        }
    }

    private fun releaseLater() {
        if (held && pendingRelease == null) {
            pendingRelease = scope.launch {
                delay(graceMs)
                synchronized(this@KeepAwake) {
                    pendingRelease = null
                    release()
                }
            }
        }
    }

    @Synchronized
    fun release() {
        pendingRelease?.cancel()
        pendingRelease = null
        if (held) {
            lock.release()
            held = false
        }
    }

    /** 任务结束:释放并忽略之后到达的任何状态(旁路协程里迟到的发布不能重新拿锁)。 */
    @Synchronized
    fun close() {
        closed = true
        release()
    }

    companion object {
        const val GRACE_MS = 30_000L
    }
}

/**
 * 几个任务共用一把唤醒锁:每个任务拿一份 [lease],第一份持有时获取、最后一份放开时释放。
 * 每份自己记着拿没拿,重复获取或释放不会多算。
 */
class SharedWakeLock(private val lock: WakeLockPort) {
    private var count = 0

    fun lease(): WakeLockPort = object : WakeLockPort {
        private var held = false

        override fun acquire() {
            synchronized(this@SharedWakeLock) {
                if (held) return
                held = true
                if (count++ == 0) lock.acquire()
            }
        }

        override fun release() {
            synchronized(this@SharedWakeLock) {
                if (!held) return
                held = false
                if (--count == 0) lock.release()
            }
        }
    }
}
