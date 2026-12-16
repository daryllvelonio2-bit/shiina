package com.example.shiina.core.run

import com.example.shiina.core.agent.FailKind
import com.example.shiina.core.agent.TaskState

/**
 * 任务因模型失败,而主模型在它那家还没测试通过时([untestedProvider] 是那家的名字):
 * 在原因后面另起一行,指向那家的「重新测试」([hint] 拿服务商名字给出这一句)。别的结局原样返回。
 * P31 (core; 宿主在任务收尾处调用,未测试的服务商名由宿主的服务商存储给).
 */
object RetestHint {
    fun apply(end: TaskState, untestedProvider: String?, hint: (String) -> String): TaskState =
        if (end is TaskState.Failed && end.kind == FailKind.Model && untestedProvider != null) {
            end.copy(reason = end.reason + "\n" + hint(untestedProvider))
        } else end
}
