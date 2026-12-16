package com.example.shiina.core.run

import com.example.shiina.core.agent.StopSummary
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.model.takeWhole
import com.example.shiina.core.run.record.RunRecords
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean

/** 恢复时要告诉定时触发的几件事;宿主转给计划运行时。P25/P31 (core). */
interface TriggerOutcomes {
    fun interrupted(key: String, reason: String)
    fun delivered(key: String)
    fun actionFailed(key: String, reason: String)
}

/**
 * 对「中断了的运行」的善后(纯核心版):补送已有的回复、状态不明的不重发、否则告知「运行中断」并写进对话。
 * 两个入口:进程重启后的 [recover](进程里只做一次,后到的什么都不做),
 * 以及任务服务被销毁、进程还在时的 [settleInterrupted]。**从不从中间续跑**:屏幕状态回不去。
 *
 * 「已告知」不另设字段,看送达账本:没有回复的运行记着 `interrupted:<运行>` 的提示,状态不明或送达失败的记着对应的提示;
 * 有记录就不再处理。回复送达了的运行直接转为 Ended。所以两个入口、多次调用都只告知一次。
 *
 * 和宿主的接缝只有函数:[channels] 按渠道 id 取真实 Channel(本机任务的 peer 由 [localPeer] 给,宿主的
 * 本机通道实现真实投递),[hasTurn]/[appendTurn] 是对话存取,[records] 只读上次落盘的事件补交代。
 * 措辞用固定英文说明(kind/result delivery heading 同一做法),宿主的通知通道照此发。
 */
class RunRecovery(
    private val store: RunStore,
    private val outbox: Outbox,
    private val channels: (String) -> Channel?,
    private val triggers: TriggerOutcomes,
    private val scope: CoroutineScope,
    private val records: RunRecords? = null,
    /** 这个对话里是否已经写过编号为 [runId] 的那一轮(补写的去重)。 */
    private val hasTurn: (threadId: String, runId: String) -> Boolean = { _, _ -> false },
    /** 把中断交代写进对话;宿主从对话存储取,带上运行创建时的代次(epoch),过期写回不把已删对话写回来。 */
    private val appendTurn: (threadId: String, turn: Turn, epoch: Long) -> Unit = { _, _, _ -> },
    /** 本机任务的回复地址;渠道任务用记录里存的 peer。默认按 Mika 的本机 peer 形状给。 */
    private val localPeer: (threadId: String) -> ChannelPeer = { ChannelPeer(LOCAL_CHANNEL_ID, "phone-owner", it) },
    private val label: (String) -> String = { it },
    private val appLabel: (String) -> String = { it },
    private val languageTag: () -> String? = { null },
    /** 第一次恢复时撤掉上一个进程留在通知栏、已经没人接的通知(宿主做,失败不挡善后)。 */
    private val clearStaleNotices: () -> Unit = {},
) {
    private val done = AtomicBoolean(false)
    private val lock = Mutex()

    /** 标记在这里同步做完(之后新开的运行不会被碰);善后在 [scope] 里慢慢做。返回这次标为中断的运行,不是第一次调用则为空。 */
    fun recover(live: Set<RunId> = emptySet()): List<StoredRun> {
        if (!done.compareAndSet(false, true)) return emptyList()
        // 定时任务还在排队、一次都没开始执行的不算中断(见 RunStore.interruptUnfinished),也不写「中断」「结果待确认」的提示;
        // 定时一侧会把它的时段重新派发。
        val interrupted = store.interruptUnfinished(live)
        runCatching(clearStaleNotices)
        settleInterrupted()
        return interrupted
    }

    /**
     * 把所有中断了、还没告知过的运行善后一次。任务服务被销毁时当场调(进程还在,用户不必等到下次启动才知道),
     * 启动时的 [recover] 也会扫一遍,接住当场没做完就被杀的。
     */
    fun settleInterrupted() {
        scope.launch {
            lock.withLock {
                store.all().filter { it.phase == RunPhase.Interrupted && !told(it) }
                    .forEach { run ->
                        try {
                            settle(run)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // 一条出了问题不挡其余的;它还没被告知过,下次启动还会再试。
                        }
                    }
            }
        }
    }

    /** 结果投递记账的候选编号:先认账本里已准备好的那份,账本里没有时按运行编号拼同一形状。 */
    private fun resultId(run: StoredRun): String =
        run.deliveryId ?: RunDeliveryIds.result(run.id.value)

    private fun noticeIds(run: StoredRun): List<String> =
        if (outbox.get(resultId(run))?.delivery is Delivery.Result) {
            // uncertain:/failed: 是 Mika 账本形状的提示编号,":notice" 是 ResultDelivery 实际写入的编号,两种都认。
            listOf(uncertainNotice(resultId(run)), failedNotice(resultId(run)), "${resultId(run)}:notice")
        } else {
            listOf(interruptedNotice(run.id.value))
        }

    private fun told(run: StoredRun) = noticeIds(run).any { outbox.get(it) != null }

    private suspend fun settle(run: StoredRun) {
        run.triggerWindowKey?.let { triggers.interrupted(it, "run interrupted before the result was confirmed") }
        val peer = run.channelPeer ?: localPeer(run.threadId)
        val channel = channels(peer.channelId) ?: return
        val deliveryId = resultId(run)
        val prior = outbox.get(deliveryId)
        val reply = run.reply ?: (prior?.delivery as? Delivery.Result)?.text
        // 手里有回复就值得补送一次(本机任务的回复只在账本里、从没进过渠道投递的也送到本机通道);
        // 状态不明时 Outbox 绝不重发,ResultDelivery 只记提示。没回复才走下面的中断交代。
        if (reply != null) {
            val result = prior?.delivery as? Delivery.Result
                ?: Delivery.Result(deliveryId, run.threadId, reply, restored = true, title = "Recovered result")
            val state = ResultDelivery.send(outbox, channel, peer, result)
            when (state) {
                DeliveryState.Delivered -> finish(run, reply)
                else -> Unit // ResultDelivery has recorded the failure/uncertainty notice for the entire batch.
            }
        } else {
            val said = run.userText ?: run.goal
            val turnId = interruptedNotice(run.id.value)
            if (!hasTurn(run.threadId, turnId)) {
                val summary = interruptedSummary(run, said)
                val outcome = listOfNotNull(RECOVER_INTERRUPTED_TURN, summary).joinToString("\n")
                appendTurn(run.threadId, Turn(said, outcome, "failed", runId = turnId), run.epoch)
            }
            outbox.deliver(channel, peer, Delivery.Notice(turnId, run.threadId,
                "The task was interrupted before it finished: ${said.takeWhole(40)}"))
        }
    }

    /** 只读上次落盘的事件补交代;记录已清理或读不出时仍保留通用中断原因。 */
    private suspend fun interruptedSummary(run: StoredRun, said: String): String? {
        val id = run.recordId ?: return null
        val events = try {
            records?.events(id).orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return null
        }
        if (!StopSummary.worthSaying(events, null)) return null
        val text = StopSummary.plain(said, events, null, label, appLabel, language = languageTag())
        return text.takeWhole(RECOVERY_SUMMARY_CHARS) + if (text.length > RECOVERY_SUMMARY_CHARS) "…" else ""
    }

    private fun finish(run: StoredRun, reply: String) {
        store.save(run.copy(phase = RunPhase.Ended, roundInProgress = false))
        run.triggerWindowKey?.let { key ->
            if (run.runSucceeded == false) triggers.actionFailed(key, reply) else triggers.delivered(key)
        }
    }

    companion object {
        private const val RECOVERY_SUMMARY_CHARS = 2_400
        private const val RECOVER_INTERRUPTED_TURN = "This task was interrupted before it finished, so it was not continued from the middle."

        internal fun uncertainNotice(resultId: String) = "uncertain:$resultId"
        internal fun failedNotice(resultId: String) = "failed:$resultId"
        internal fun interruptedNotice(runId: String) = "interrupted:$runId"

        /** [run] 善后时可能要查的送达记录：结果本身（两种编号）和三种提示。 */
        internal fun receiptsOf(run: StoredRun): Set<String> {
            val result = run.deliveryId ?: RunDeliveryIds.result(run.id.value)
            return setOf(result, RunDeliveryIds.result(run.id.value), uncertainNotice(result), failedNotice(result), "$result:notice", interruptedNotice(run.id.value))
        }

        /**
         * 送达账本只留最近的有结果的记录；还没了结（不是 [RunPhase.Ended]）的运行善后时要查的记录不能跟着被裁掉，
         * 否则下一次善后以为还没告知过，把结果不明的结果再发一遍。账本裁剪时留着这些。
         */
        fun receiptsToKeep(runs: List<StoredRun>): Set<String> =
            runs.filter { it.phase != RunPhase.Ended }.flatMapTo(mutableSetOf()) { receiptsOf(it) }
    }
}

/** 本机通道的 id 形状(宿主的本机通道用同一个 id 注册进 [channels] 解析)。 */
const val LOCAL_CHANNEL_ID = "local"
