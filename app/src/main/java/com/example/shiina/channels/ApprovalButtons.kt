package com.example.shiina.channels

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.cap.telegram.TelegramCallbackQuery
import com.example.shiina.core.cap.telegram.TelegramInlineButton
import com.example.shiina.core.run.ChannelInput
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery

/**
 * Approval buttons for messaging channels (IMP-182): shared encoding for
 * buttons across Telegram/Discord/Slack, plus resolveApprovalInput which
 * validates a pressed button against the currently-active ask before
 * emitting ChannelInput.Confirm.
 */
object ApprovalButtons {
    const val PREFIX = "shiina:ask:"
    const val ALLOW = "allow"
    const val REFUSE = "refuse"
    const val ALLOW_TASK = "allow_task"

    fun approvalPayload(askId: String, choice: ConfirmChoice): String =
        PREFIX + askId + ":" + when (choice) {
            ConfirmChoice.Once -> ALLOW
            ConfirmChoice.Task -> ALLOW_TASK
            ConfirmChoice.Deny -> REFUSE
        }

    /** IMP-182: "Allow for this task" is offered only when the ask carries the taskWide capability (core gate flag, never a payment). */
    fun approvalButtons(ask: Delivery.Ask): List<TelegramInlineButton> = buildList {
        add(TelegramInlineButton("Allow once", approvalPayload(ask.askId, ConfirmChoice.Once)))
        if (ask.taskWide) {
            add(TelegramInlineButton("Allow for this task", approvalPayload(ask.askId, ConfirmChoice.Task)))
        }
        add(TelegramInlineButton("Refuse", approvalPayload(ask.askId, ConfirmChoice.Deny)))
    }

    fun parse(raw: String): Pair<String, ConfirmChoice>? {
        if (!raw.startsWith(PREFIX)) return null
        val rest = raw.removePrefix(PREFIX)
        val sep = rest.lastIndexOf(':')
        if (sep <= 0) return null
        val askId = rest.substring(0, sep)
        val choiceText = rest.substring(sep + 1)
        return when (choiceText) {
            ALLOW -> askId to ConfirmChoice.Once
            ALLOW_TASK -> askId to ConfirmChoice.Task
            REFUSE -> askId to ConfirmChoice.Deny
            else -> null
        }
    }

    fun parseChoice(raw: String): ConfirmChoice? = parse(raw)?.second
}

/**
 * IMP-182: a pressed/explicit choice is accepted only against the
 * currently-active Confirm ask, and a task-wide press is accepted
 * only when that ask actually offered it — a forged or stale
 * allow_task payload on a non-taskWide (e.g. payment) ask degrades to
 * nothing, never to a widened grant. Downstream, core
 * [com.example.shiina.core.agent.UserExchange] still independently
 * gates Task on taskWide before recording approved_for_task.
 */
fun resolveApprovalInput(
    peer: ChannelPeer,
    rawPayload: String?,
    choice: ConfirmChoice?,
    activeAsk: Delivery.Ask?,
    messageId: String,
): ChannelInput? {
    val resolvedChoice = choice ?: rawPayload?.let { ApprovalButtons.parseChoice(it) } ?: return null
    val askId = rawPayload?.let { ApprovalButtons.parse(it)?.first } ?: activeAsk?.askId ?: return null
    if (activeAsk == null || activeAsk.kind != Delivery.Ask.Kind.Confirm) return null
    if (activeAsk.askId != askId) return null
    if (resolvedChoice == ConfirmChoice.Task && !activeAsk.taskWide) return null
    return ChannelInput.Confirm(peer, activeAsk.askId, resolvedChoice)
}

fun telegramCallbackInput(
    query: TelegramCallbackQuery,
    peer: ChannelPeer,
    activeAsk: Delivery.Ask?,
): ChannelInput? = resolveApprovalInput(
    peer = peer,
    rawPayload = query.data,
    choice = null,
    activeAsk = activeAsk,
    messageId = query.id,
)

fun slackApprovalBlocks(ask: Delivery.Ask): kotlinx.serialization.json.JsonArray =
    kotlinx.serialization.json.buildJsonArray {
        add(kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("actions"))
            put("elements", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("button"))
                    put("text", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("plain_text")); put("text", kotlinx.serialization.json.JsonPrimitive("Allow once"))
                    })
                    put("style", kotlinx.serialization.json.JsonPrimitive("primary"))
                    put("action_id", kotlinx.serialization.json.JsonPrimitive(ApprovalButtons.approvalPayload(ask.askId, ConfirmChoice.Once)))
                    put("value", kotlinx.serialization.json.JsonPrimitive(ApprovalButtons.ALLOW))
                })
                if (ask.taskWide) {
                    add(kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("button"))
                        put("text", kotlinx.serialization.json.buildJsonObject {
                            put("type", kotlinx.serialization.json.JsonPrimitive("plain_text")); put("text", kotlinx.serialization.json.JsonPrimitive("Allow for this task"))
                        })
                        put("style", kotlinx.serialization.json.JsonPrimitive("primary"))
                        put("action_id", kotlinx.serialization.json.JsonPrimitive(ApprovalButtons.approvalPayload(ask.askId, ConfirmChoice.Task)))
                        put("value", kotlinx.serialization.json.JsonPrimitive(ApprovalButtons.ALLOW_TASK))
                    })
                }
                add(kotlinx.serialization.json.buildJsonObject {
                    put("type", kotlinx.serialization.json.JsonPrimitive("button"))
                    put("text", kotlinx.serialization.json.buildJsonObject {
                        put("type", kotlinx.serialization.json.JsonPrimitive("plain_text")); put("text", kotlinx.serialization.json.JsonPrimitive("Refuse"))
                    })
                    put("style", kotlinx.serialization.json.JsonPrimitive("danger"))
                    put("action_id", kotlinx.serialization.json.JsonPrimitive(ApprovalButtons.approvalPayload(ask.askId, ConfirmChoice.Deny)))
                    put("value", kotlinx.serialization.json.JsonPrimitive(ApprovalButtons.REFUSE))
                })
            })
        })
    }
