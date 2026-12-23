package com.example.shiina.channels

import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** IMP-182 pure-logic tests: approval payload encoding + validation, Slack Block Kit shape. */
class ApprovalButtonsTest {

    private val peer = ChannelPeer("telegram", "owner", "thread-1")
    private val ask = Delivery.Ask("ask-1", "thread-1", "ask-42", Delivery.Ask.Kind.Confirm, "Allow dialing?")

    @Test fun payloadRoundTripsBothChoices() {
        val allow = ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Once)
        val refuse = ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Deny)
        assertEquals("shiina:ask:ask-42:allow", allow)
        assertEquals("shiina:ask:ask-42:refuse", refuse)
        assertEquals("ask-42" to ConfirmChoice.Once, ApprovalButtons.parse(allow))
        assertEquals("ask-42" to ConfirmChoice.Deny, ApprovalButtons.parse(refuse))
        assertEquals(ConfirmChoice.Once, ApprovalButtons.parseChoice(allow))
        assertEquals(ConfirmChoice.Deny, ApprovalButtons.parseChoice(refuse))
    }

    @Test fun foreignPayloadsAreIgnored() {
        assertNull(ApprovalButtons.parse("hello"))
        assertNull(ApprovalButtons.parse("shiina:ask:"))
        assertNull(ApprovalButtons.parse("shiina:ask:ask-1:maybe"))
        assertNull(ApprovalButtons.parse(""))
    }

    @Test fun resolveRequiresMatchingActiveConfirmAsk() {
        assertNull(resolveApprovalInput(peer, ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Once), null, null, "m1"))
        assertNull(
            resolveApprovalInput(
                peer, ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Once), null,
                ask.copy(askId = "other"), "m1",
            ),
        )
        assertNull(
            resolveApprovalInput(
                peer, ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Once), null,
                ask.copy(kind = Delivery.Ask.Kind.Input), "m1",
            ),
        )
        val ok = resolveApprovalInput(
            peer, ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Once), null, ask, "m1",
        )
        assertNotNull(ok)
        ok as com.example.shiina.core.run.ChannelInput.Confirm
        assertEquals("ask-42", ok.askId)
        assertEquals(ConfirmChoice.Once, ok.choice)
    }

    @Test fun resolveFallsBackToActiveAskIdForIdLessPayloads() {
        // Discord/Slack style: choice known, payload carries no ask id.
        val ok = resolveApprovalInput(peer, null, ConfirmChoice.Deny, ask, "m2")
        assertNotNull(ok)
        ok as com.example.shiina.core.run.ChannelInput.Confirm
        assertEquals(ConfirmChoice.Deny, ok.choice)
    }

    @Test fun slackBlocksCarryBothButtons() {
        val blocks = slackApprovalBlocks(ask)
        val text = blocks.toString()
        assertTrue(text.contains("Allow once"))
        assertTrue(text.contains("Refuse"))
        assertTrue(text.contains("shiina:ask:ask-42:allow"))
        assertTrue(text.contains("shiina:ask:ask-42:refuse"))
    }
}
