package com.example.shiina.core.run

import com.example.shiina.core.cap.phone.OperatingPace

/**
 * 任务解锁了手机之后留下的回锁义务。解锁时记下主屏无障碍交互计数作基线;
 * 系统确认已重新锁上之前义务一直挂着,回锁被拒或未生效都能重试。
 * 等任务全部结束、主屏交互回到基线(用户没有接着用)才回锁;等待期里有新交互先等一段空闲,
 * 空闲结束按那时的计数作新基线再裁决。P32 (pure core; host feeds interaction counts).
 */
class TaskRelock {
    private var baseline: Long? = null

    @Synchronized fun hasPending() = baseline != null

    /** 一次任务驱动的解锁完成:[interactions] 是此刻的主屏交互计数。义务已挂着时不挪动基线。 */
    @Synchronized fun unlocked(interactions: Long) { if (baseline == null) baseline = interactions }

    /** 系统确认已锁:义务了结。 */
    @Synchronized fun confirmed() { baseline = null }

    /** 空闲等待结束:期间没有新交互([start] == [current])才把此刻的计数收为新基线;变了就不收。 */
    @Synchronized fun acceptIdle(start: Long, current: Long): Boolean {
        if (baseline == null || start != current) return false
        baseline = current
        return true
    }

    @Synchronized fun decide(runsRemain: Boolean, locked: Boolean, interactions: Long, canLock: Boolean): Decision {
        val recorded = baseline ?: return Decision.NONE
        if (runsRemain) return Decision.WAIT
        if (locked) { baseline = null; return Decision.NONE }
        return when {
            !canLock -> Decision.WARN
            interactions != recorded -> Decision.WAIT_IDLE
            else -> Decision.LOCK
        }
    }

    enum class Decision { NONE, WAIT, WAIT_IDLE, WARN, LOCK }
}

/**
 * 开跑时为定时任务、已授权的远程渠道任务、本机开关开着的界面任务、或「允许远程亮屏与解锁」开着的电脑任务(MCP)提供解锁；
 * 实际解锁时仍重新读取对应授权。子任务永远拿不到解锁授权。
 *
 * 渠道任务问的是「这个渠道能不能解锁」:[channelUnlock] 按渠道 id 返回该渠道复核 peer 授权的判定,
 * 渠道不支持解锁(或不认识)时返回 null。不按渠道 id 逐个写死。P32 (pure core).
 */
fun taskUnlockAuthorization(
    origin: RunOrigin,
    peer: ChannelPeer?,
    localUnlockEnabled: () -> Boolean = { false },
    remoteUnlockEnabled: () -> Boolean = { false },
    channelUnlock: (channelId: String) -> ((ChannelPeer) -> Boolean)?,
): (() -> Boolean)? = when {
    origin == RunOrigin.Trigger -> ({ true })
    origin == RunOrigin.Channel -> peer?.let { p ->
        channelUnlock(p.channelId)?.takeIf { it(p) }?.let { canUnlock -> { canUnlock(p) } }
    }
    origin == RunOrigin.Ui && localUnlockEnabled() -> ({ localUnlockEnabled() })
    // 电脑本来就能用 mika_unlock_device 按同一个开关解锁;交来的任务锁屏时照此自己解锁,不再停在「等待解锁」
    origin == RunOrigin.Mcp && remoteUnlockEnabled() -> ({ remoteUnlockEnabled() })
    else -> null
}

/** 评测跑器用的钩子(纯核心子集)。只在测试里设置;产品代码里全是默认值,行为不变。
 *  Mika additionally holds WebViewAssetLoader overrides (Android) here; that part stays host-side.
 *  [operatingPace] type is resolved by the host's pace enum mapping when injected. */
class EvalHooks {
    /** 追问(ask_user)的自动回答;返回 null 或空白表示不答,任务一直等到评测超时。 */
    @Volatile var autoAnswer: ((prompt: String, options: List<String>?) -> String?)? = null

    /** 遇到接管时评测跑器怎么做:cancel(取消任务,记为 takeover)或 wait(等人处理)。由跑器读取。 */
    @Volatile var onTakeover: String = "cancel"

    /** 单题步数上限;null 用 Agent 的默认值。 */
    @Volatile var maxSteps: Int? = null

    /**
     * 确认关卡的自动回答;非空时不等用户,直接用它的结果(评测里恒为 false:绝不真的发送、删除、下单)。
     * 关卡照常记事件,卡片内容留给评测核对。
     */
    @Volatile var autoDecideConfirmation: ((com.example.shiina.core.safety.gate.ConfirmationRequest) -> Boolean)? = null

    /** 覆盖「从办成的任务里学技能」开关;null 用设置里的。评测默认关(EvalRunTest 设 false),只有训练轮打开。 */
    @Volatile var learnSkills: Boolean? = null

    /** 覆盖「自动记住我说过的事」开关;null 用设置里的。评测默认关,只有记忆题集打开。 */
    @Volatile var rememberMemory: Boolean? = null

    /** 覆盖操作节奏的档名(宿主映射到其 Pace 类型);null 用设置里的。产品里为空。 */
    @Volatile var operatingPace: OperatingPace? = null

    fun reset() {
        operatingPace = null
        learnSkills = null
        rememberMemory = null
        autoAnswer = null
        onTakeover = "cancel"
        maxSteps = null
        autoDecideConfirmation = null
    }

    internal fun answerFor(state: com.example.shiina.core.agent.TaskState): String? {
        val s = state as? com.example.shiina.core.agent.TaskState.WaitingInput ?: return null
        return autoAnswer?.invoke(s.prompt, s.options)?.trim()?.takeIf { it.isNotEmpty() }
    }

    internal fun decisionFor(state: com.example.shiina.core.agent.TaskState): Boolean? {
        val s = state as? com.example.shiina.core.agent.TaskState.WaitingConfirmation ?: return null
        return autoDecideConfirmation?.invoke(s.request)
    }
}

object EvalHooksHolder {
    /** 进程里一份,测试设置、产品默认。 */
    @Volatile var current: EvalHooks = EvalHooks()
}
