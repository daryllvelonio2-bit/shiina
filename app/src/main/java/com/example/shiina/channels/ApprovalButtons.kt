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

    fun approvalPayload(askId: String, choice: ConfirmChoice): String =
        PREFIX + askId + ":" + if (choice == ConfirmChoice.Once) ALLOW else REFUSE

    fun approvalButtons(ask: Delivery.Ask): List<TelegramInlineButton> = listOf(
        TelegramInlineButton("Allow once", approvalPayload(ask.askId, ConfirmChoice.Once)),
        TelegramInlineButton("Refuse", approvalPayload(ask.askId, ConfirmChoice.Deny)),
    )

    fun parse(raw: String): Pair<String, ConfirmChoice>? {
        if (!raw.startsWith(PREFIX)) return null
        val rest = raw.removePrefix(PREFIX)
        val sep = rest.lastIndexOf(':')
        if (sep <= 0) return null
        val askId = rest.substring(0, sep)
        val choiceText = rest.substring(sep + 1)
        return when (choiceText) {
            ALLOW -> askId to ConfirmChoice.Once
            REFUSE -> askId to ConfirmChoice.Deny
            else -> null
        }
    }

    fun parseChoice(raw: String): ConfirmChoice? = parse(raw)?.second
}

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
            put("type", "actions")
            put("elements", kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.buildJsonObject {
                    put("type", "button")
                    put("text", kotlinx.serialization.json.buildJsonObject {
                        put("type", "plain_text"); put("text", "Allow once")
                    })
                    put("style", "primary")
                    put("action_id", ApprovalButtons.approvalPayload(ask.askId, ConfirmChoice.Once))
                    put("value", ApprovalButtons.ALLOW)
                })
                add(kotlinx.serialization.json.buildJsonObject {
                    put("type", "button")
                    put("text", kotlinx.serialization.json.buildJsonObject {
                        put("type", "plain_text"); put("text", "Refuse")
                    })
                    put("style", "danger")
                    put("action_id", ApprovalButtons.approvalPayload(ask.askId, ConfirmChoice.Deny))
                    put("value", ApprovalButtons.REFUSE)
                })
            })
        })
    }
