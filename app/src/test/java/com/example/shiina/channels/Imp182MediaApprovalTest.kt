package com.example.shiina.channels

import com.example.shiina.core.agent.GeneratedPhoto
import com.example.shiina.chat.channelMediaFromTurns
import com.example.shiina.chat.channelAssistantsFromTurns
import com.example.shiina.core.agent.Turn
import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.ChannelInput
import com.example.shiina.core.action.ConfirmChoice
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.cap.discord.discordApprovalComponents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * IMP-182 media selection + approval edge cases (pure JVM):
 * [TaskResultMedia] file filtering/capping, [channelMediaFromTurns]
 * stored derivation, and forged/stale button presses.
 */
class Imp182MediaApprovalTest {

    private val peer = ChannelPeer("telegram", "owner", "thread-1")
    private val confirm = Delivery.Ask("ask-1", "thread-1", "ask-42", Delivery.Ask.Kind.Confirm, "Allow dialing?")
    private val taskWide = confirm.copy(taskWide = true)

    // --- settled reply keying: msg:<startedId> must match the media keys ---------

    @Test fun settledReplyUsesStartedIdAsRunKey() {
        // Regression pin for the IMP-182 media lookup: the route claims
        // `msg:<id>` where `<id>` is the id channelAssistantsFromTurns
        // produced — the same derivation channelMediaFromTurns keys by.
        // A mismatch here would attach nothing (or the wrong turn's
        // media), silently. Drive it with the real turns end-to-end.
        val photo = GeneratedPhoto("/workspace/out/images/cat.png")
        val turns = listOf(
            Turn(userText = "old", outcome = "earlier", status = "succeeded", runId = "r0", atMs = 100L),
            Turn(userText = "go", outcome = "Bluetooth is on.", status = "succeeded", runId = "r1", atMs = 200L, photos = listOf(photo)),
        )
        val assistants = channelAssistantsFromTurns(turns)
        val reply = settledChannelReply(
            baselineAssistantId = "r0",
            baselineCardId = null,
            assistants = assistants,
            cards = emptyList(),
            deliveredKeys = emptySet(),
        )
        assertEquals("msg:r1" to "Bluetooth is on.", reply)
        val media = channelMediaFromTurns(turns)
        assertEquals(listOf(photo.path), media.getValue(reply!!.first).second)
    }

    @Test fun selectCapsAtTwelveNotFive() {
        // Pinning the product cap decision (TaskResultMedia.MAX_RESULT_IMAGES).
        assertEquals(12, TaskResultMedia.MAX_RESULT_IMAGES)
    }

    // --- TaskResultMedia.select -------------------------------------------------

    @Test fun selectKeepsEveryImageExtensionInOrderCapped() {
        val sizes = mapOf(
            "out/images/a.png" to 10L,
            "out/images/b.jpg" to 20L,
            "out/images/c.jpeg" to 30L,
            "out/images/d.gif" to 40L,
            "out/images/e.webp" to 50L,
            "screens/run_1.png" to 60L,
            "screens/run_2.png" to 70L,
        )
        val selected = TaskResultMedia.select(
            screenshotPaths = listOf("screens/run_1.png", "screens/run_2.png"),
            photoPaths = listOf(
                "out/images/a.png", "out/images/b.jpg", "out/images/c.jpeg",
                "out/images/d.gif", "out/images/e.webp",
            ),
            sizeOf = { sizes[it] ?: 0L },
        )
        // Under the 12-image cap: 2 screenshots + all 5 photos, in order.
        assertEquals(7, selected.size)
        assertEquals(
            listOf("run_1.png", "run_2.png", "a.png", "b.jpg", "c.jpeg", "d.gif", "e.webp"),
            selected.map { it.name },
        )
        assertEquals(60L, selected[0].size)
    }

    @Test fun selectRejectsNonMediaTraversalAndMissingFiles() {
        val sizes = mapOf("inbox/keep.png" to 10L, "out/images/ok.jpg" to 10L)
        val selected = TaskResultMedia.select(
            screenshotPaths = listOf(
                "../secret.png", "/etc/passwd", "screens/run_x.png", // last: unknown size
                "notes/readme.txt", "out/images/noext", "out/video/clip.mp4",
                "  ", "out/images/../secret.png",
            ),
            photoPaths = listOf("/workspace/out/images/ok.jpg", "inbox/keep.png", "inbox/gone.png"),
            sizeOf = { sizes[it] ?: 0L },
        )
        assertEquals(listOf("ok.jpg", "keep.png"), selected.map { it.name })
    }

    @Test fun selectDedupesAcrossSidesByUri() {
        val sizes = mapOf("out/images/dup.png" to 5L)
        val selected = TaskResultMedia.select(
            screenshotPaths = listOf("out/images/dup.png", "out/images/dup.png"),
            photoPaths = listOf("out/images/dup.png"),
            sizeOf = { sizes[it] ?: 0L },
        )
        assertEquals(1, selected.size)
        assertEquals("out/images/dup.png", selected.single().uri)
    }

    @Test fun selectEmptyInputsYieldEmpty() {
        assertTrue(TaskResultMedia.select(emptyList(), emptyList()) { 0L }.isEmpty())
    }

    @Test fun screenshotWorkspacePathSanitizesRunId() {
        assertEquals("screens/7.png", screenshotWorkspacePath(null, 7))
        assertEquals("screens/7.png", screenshotWorkspacePath("", 7))
        assertEquals("screens/abc_12.png", screenshotWorkspacePath("abc", 12))
        assertEquals("screens/a_b_c_3.png", screenshotWorkspacePath("a:b/c", 3))
    }

    // --- channelMediaFromTurns (stored derivation) -----------------------------

    @Test fun storedMediaKeyedLikeAssistants() {
        val p1 = GeneratedPhoto("/workspace/out/images/cat.png")
        val p2 = GeneratedPhoto("/workspace/out/images/dog.jpg")
        val turns = listOf(
            Turn(userText = "go", outcome = "done", status = "succeeded", runId = "r1", atMs = 100L, photos = listOf(p1)),
            Turn(userText = "skip", outcome = "", status = "succeeded", runId = "r2", atMs = 200L, photos = listOf(p2)),
            Turn(userText = "again", outcome = "ok", status = "succeeded", atMs = 300L, photos = listOf(p2)),
        )
        val media = channelMediaFromTurns(turns)
        assertEquals(setOf("msg:r1", "msg:turn-2-300"), media.keys)
        val (shots, photos) = media.getValue("msg:r1")
        assertEquals(listOf("/workspace/out/images/cat.png"), photos)
        assertEquals(1, shots.size)
        assertTrue(shots.single().startsWith("screens/"))
        assertTrue(photos.single().endsWith(".png"))
    }

    @Test fun snapshotAccessorsDefaultEmpty() {
        val snapshot = com.example.shiina.chat.ChatState.ChannelSnapshot(
            assistants = emptyList(), cards = emptyList(), answers = emptyMap(), working = false,
        )
        assertTrue(snapshot.mediaByRunKey.isEmpty())
        assertTrue(snapshot.screenshotPathsFor("msg:nope", "conv-1").isEmpty())
        assertTrue(snapshot.photoPathsFor("msg:nope").isEmpty())
    }

    // --- approval edge cases ----------------------------------------------------

    @Test fun taskWidePayloadRoundTrips() {
        assertEquals("shiina:ask:ask-42:allow_task", ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Task))
        assertEquals("ask-42" to ConfirmChoice.Task, ApprovalButtons.parse("shiina:ask:ask-42:allow_task"))
    }

    @Test fun taskWidePressRejectedOnNonTaskWideAsk() {
        val forged = ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Task)
        assertNull(resolveApprovalInput(peer, forged, null, confirm, "m1"))
        val ok = resolveApprovalInput(peer, forged, null, taskWide, "m1")
        assertNotNull(ok)
        assertEquals(ConfirmChoice.Task, (ok as ChannelInput.Confirm).choice)
    }

    @Test fun paymentAskNeverGetsTaskWideButtonOnAnyChannel() {
        // Telegram buttons:
        val tg = ApprovalButtons.approvalButtons(confirm).map { it.text }
        assertEquals(listOf("Allow once", "Refuse"), tg)
        assertEquals(
            listOf("Allow once", "Allow for this task", "Refuse"),
            ApprovalButtons.approvalButtons(taskWide).map { it.text },
        )
        // Discord components:
        val without = discordApprovalComponents("a", "r", null).toString()
        assertFalse(without.contains("Allow for this task"))
        val with = discordApprovalComponents("a", "t", "r").toString()
        assertTrue(with.contains("Allow for this task"))
        // Slack Block Kit:
        assertFalse(slackApprovalBlocks(confirm).toString().contains("allow_task"))
        assertTrue(slackApprovalBlocks(taskWide).toString().contains("allow_task"))
    }

    @Test fun staleAndForgedPressesIgnored() {
        // Stale: ask already resolved.
        assertNull(resolveApprovalInput(peer, ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Once), null, null, "m1"))
        // Forged: unknown ask id.
        assertNull(resolveApprovalInput(peer, "shiina:ask:forged:allow", null, confirm, "m1"))
        // Wrong kind (free-text question, not a confirm).
        val inputAsk = confirm.copy(kind = Delivery.Ask.Kind.Input)
        assertNull(resolveApprovalInput(peer, ApprovalButtons.approvalPayload("ask-42", ConfirmChoice.Once), null, inputAsk, "m1"))
        // Tampered choice word.
        assertNull(resolveApprovalInput(peer, "shiina:ask:ask-42:allow_taskx", null, taskWide, "m1"))
        // Empty / foreign payloads.
        assertNull(resolveApprovalInput(peer, "", null, confirm, "m1"))
        assertNull(resolveApprovalInput(peer, "shiina:ask::allow", null, confirm, "m1"))
    }

    @Test fun discordAckIsEphemeralNotPublic() {
        // IMP-182 verify: a button-press ack is type 4 with flags 64
        // (ephemeral) — a plain type-4 payload posts publicly in-channel.
        val payload = com.example.shiina.core.cap.discord.discordInteractionAckPayload("Got it.")
        assertTrue(payload.contains("\"type\":4"))
        assertTrue(payload.contains("\"flags\":64"))
        assertTrue(payload.contains("Got it."))
    }

    @Test fun slackAllowTaskValueMapsToTaskChoice() {
        // The Slack adapter maps the block value allow_task explicitly;
        // pin the shared constants it switches on so a rename breaks here.
        assertEquals("allow_task", ApprovalButtons.ALLOW_TASK)
        val choice = when (ApprovalButtons.ALLOW_TASK) {
            ApprovalButtons.ALLOW -> ConfirmChoice.Once
            ApprovalButtons.ALLOW_TASK -> ConfirmChoice.Task
            ApprovalButtons.REFUSE -> ConfirmChoice.Deny
            else -> null
        }
        assertEquals(ConfirmChoice.Task, choice)
        // And resolution still refuses it on a non-taskWide ask.
        assertNull(resolveApprovalInput(peer, null, choice, confirm, "m3"))
        assertNotNull(resolveApprovalInput(peer, null, choice, taskWide, "m3"))
    }

    @Test fun slackIdLessValueResolvesAgainstActiveAsk() {
        // Slack value carries only "allow"/"refuse" (blocks) — the press
        // resolves the active ask id. Discord custom_id carries the
        // full payload (covered above).
        val value = ApprovalButtons.ALLOW
        val choice = when (value) {
            ApprovalButtons.ALLOW -> ConfirmChoice.Once
            ApprovalButtons.REFUSE -> ConfirmChoice.Deny
            ApprovalButtons.ALLOW_TASK -> ConfirmChoice.Task
            else -> null
        }
        val ok = resolveApprovalInput(peer, null, choice, confirm, "m2")
        assertNotNull(ok)
        assertEquals("ask-42", (ok as ChannelInput.Confirm).askId)
    }
}
