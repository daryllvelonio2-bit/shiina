package com.example.shiina.core.run

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/**
 * 任务进行中用户在同一对话里插的话:[Pending] 刚发出、还没送到任务,[Received] 任务的收件箱已收下(下一步就处理),
 * [Joined] 已交给当前任务的模型,[Next] 任务已收尾、作为下一件事,[Cancelled] 停止或当前任务收尾时没用上的远程插话,[Withdrawn] 用户已撤回。
 */
enum class SteerState { Pending, Received, Joined, Next, Cancelled, Withdrawn }

/** 还没交给模型的插话(任务就此收尾时作为下一件事,停止时作废)。 */
val SteerState.unconsumed: Boolean get() = this == SteerState.Pending || this == SteerState.Received

/**
 * [interrupted] 是这句插话撤掉的那段回复里用户已经看到的字;[finished] 是这句插话交给模型之前、已经说完显示出来的回复。
 * 两者都显示在插话上方;没有时为 null。
 */
data class SteerNote(
    val id: String, val text: String, val state: SteerState, val interrupted: String? = null, val finished: String? = null,
    val remote: Boolean = false,
)

/** 远程插话的状态词(给电脑端看):received/joined/not_applied。 */
fun remoteSteerStatus(note: SteerNote, finished: Boolean = false): String = when (note.state) {
    SteerState.Pending, SteerState.Received -> if (finished) "not_applied" else "received"
    SteerState.Joined -> "joined"
    SteerState.Next, SteerState.Cancelled, SteerState.Withdrawn -> "not_applied"
}

/**
 * 运行事件里插话交给模型的先后:`reply_interrupted`([interrupted])或 `reply_finished_before_steer`([finished])先到,
 * 紧接着这一批插话逐句 `steer_received`,那段字只挂到其中第一句上([joined])。
 */
class SteerJoin {
    @Volatile private var cut: String? = null
    @Volatile private var done: String? = null

    fun interrupted(text: String) { cut = text }

    fun finished(text: String) { done = text }

    /** [id] 这句已交给模型:标成 [SteerState.Joined],有刚记下的那段字就挂上(用过即清)。 */
    fun joined(notes: List<SteerNote>, id: String): List<SteerNote> {
        val c = cut.also { cut = null }
        val d = done.also { done = null }
        return notes.map {
            if (it.id == id) it.copy(state = SteerState.Joined, interrupted = c ?: it.interrupted, finished = d ?: it.finished) else it
        }
    }
}

/**
 * 一个任务进行中插的话的收发、去向与撤回 (P27 pure core).
 * Mika's version reads TaskRun/TaskService transient fields; here they are injected as lambdas
 * (`loopState`, `stopPressed`, `mcpExternalId`) and next-task deferral is a callback, so the
 * coordinator holds no host types. Progress answers come from real [RunInbox]/note state.
 */
class SteerCoordinator(
    private val inbox: RunInbox,
    private val deferNext: (text: String, messageId: String) -> Unit = { _, _ -> },
    private val stopPressed: () -> Boolean = { false },
    private val mcpExternalId: () -> String? = { null },
    private val loopState: () -> com.example.shiina.core.agent.TaskState? = { null },
) {
    /**
     * P31 host construction over a live run's handle: the coordinator works
     * on the handle's own inbox, so steers really reach the running loop
     * (a fresh inbox here would accept steers that go nowhere).
     */
    constructor(
        handle: RunHandle,
        deferNext: (text: String, messageId: String) -> Unit = { _, _ -> },
        stopPressed: () -> Boolean = { false },
        mcpExternalId: () -> String? = { null },
        loopState: () -> com.example.shiina.core.agent.TaskState? = { null },
    ) : this(handle.inbox, deferNext, stopPressed, mcpExternalId, loopState)

    private val lock = Any()
    private val _notes = MutableStateFlow<List<SteerNote>>(emptyList())
    val notes: StateFlow<List<SteerNote>> = _notes.asStateFlow()

    /** 插话撤掉的那段回复,等这一批插话里第一句交给模型时挂到它上面。 */
    private val steerJoin = SteerJoin()

    /**
     * 同一对话在任务进行中的新原话，交给下一次模型步；准备阶段也会先排在 Inbox。
     * [messageId] 是界面给这句话的编号,界面据此标出它的去向。
     */
    fun steer(text: String, messageId: String = UUID.randomUUID().toString()) {
        synchronized(lock) {
            _notes.value = _notes.value + SteerNote(messageId, text, SteerState.Pending)
            // 收件箱收下了就马上告诉用户:模型此刻的请求已撤掉,下一步就带着这句话想(交给模型时再改成已加入)
            if (inbox.steer(messageId, text) == InputReceipt.Accepted) markSteers(setOf(messageId), SteerState.Received, from = SteerState.Pending)
            else {
                if (stopPressed()) markSteers(setOf(messageId), SteerState.Cancelled)
                else {
                    markSteers(setOf(messageId), SteerState.Next)
                    deferNext(text, messageId)
                }
            }
        }
    }

    /** 远程追加只归当前任务;与状态发布互斥,收件箱再原子核对是否已经结束/取消。返回消息编号,拒绝为 null。 */
    fun steerRemote(text: String): String? = synchronized(lock) delivery@{
        if (stopPressed() || mcpExternalId() == null) return@delivery null
        val s = loopState() ?: return@delivery null
        if (s !is com.example.shiina.core.agent.TaskState.Running) return@delivery null
        val id = UUID.randomUUID().toString()
        // 先记消息,再唤醒模型;消费事件可能紧跟着发生,不能把 Joined 改回 Received。
        _notes.value = _notes.value + SteerNote(id, text, SteerState.Received, remote = true)
        if (inbox.steerCurrent(id, text) != InputReceipt.Accepted) {
            _notes.value = _notes.value.filterNot { it.id == id }
            return@delivery null
        }
        id
    }

    /** 撤回手机上插的、模型还没取走的那句;已取走、已收尾或是电脑追加的(收件箱拒绝)返回 false,去向不变。 */
    fun withdrawSteer(messageId: String): Boolean = synchronized(lock) {
        if (!inbox.withdrawSteer(messageId)) return@synchronized false
        markSteers(setOf(messageId), SteerState.Withdrawn)
        true
    }

    /** 手机插话可转下一任务;远程插话只能用于当前任务,未消费的一律作废,不改变来源和权限。 */
    fun handoffUnconsumed(cancelled: Boolean = stopPressed()) {
        val left = inbox.handoffUnconsumed()
        val (discard, next) = left.partition { cancelled || it.currentTaskOnly }
        synchronized(lock) {
            markSteers(discard.map { it.messageId }.toSet(), SteerState.Cancelled)
            markSteers(next.map { it.messageId }.toSet(), SteerState.Next)
        }
        next.forEach { deferNext(it.text, it.messageId) }
    }

    fun joinedSteers(): List<String> = joined().map { it.text }

    /** 和 [joinedSteers] 一一对应:每句插话打断的那段回复,没打断的是空串。 */
    fun joinedInterrupted(): List<String> = joined().map { it.interrupted.orEmpty() }

    /** 和 [joinedSteers] 一一对应:每句插话交给模型之前已经说完的那段回复,没有的是空串。 */
    fun joinedFinished(): List<String> = joined().map { it.finished.orEmpty() }

    private fun joined() = _notes.value.filter { it.state == SteerState.Joined }

    private fun joinSteer(id: String) {
        synchronized(lock) { _notes.value = steerJoin.joined(_notes.value, id) }
    }

    /** 把 [ids] 这几句改成 [to];给了 [from] 时只改还在那个状态的(收下和交给模型可能先后颠倒,不往回改)。 */
    private fun markSteers(ids: Set<String>, to: SteerState, from: SteerState? = null) {
        if (ids.isEmpty()) return
        synchronized(lock) {
            _notes.value = _notes.value.map { if (it.id in ids && (from == null || it.state == from)) it.copy(state = to) else it }
        }
    }

    // 供运行的 liveEvents 委托(插话相关事件)
    fun onInterrupted(detail: String) { steerJoin.interrupted(detail) }
    fun onFinished(detail: String) { steerJoin.finished(detail) }
    fun onSteerReceived(detail: String) { joinSteer(detail) }
}
