package com.example.shiina.channels

import com.example.shiina.core.run.ChannelPeer
import com.example.shiina.core.run.Delivery
import com.example.shiina.core.run.DeliveryRecord
import com.example.shiina.core.run.DeliveryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * JVM tests for P199 pure seams: [ChannelGroupPolicy] normalization,
 * [ChannelGroups] identity rules (file-backed), mention extraction,
 * [ChannelBackoff], [FileOutboxStore] round-trip, and [ChannelJournalStore]
 * dedup/ack semantics.
 */
class ChannelGatewayPolicyTest {

    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------- policy

    @Test
    fun policyDefaultsAllOffAndNormalizesDownward() {
        assertEquals(ChannelGroupPolicy(), ChannelGroupPolicy().normalized())
        assertEquals(
            ChannelGroupPolicy(),
            ChannelGroupPolicy(allowGroupMentions = false, allowAnyone = true, allowNonOwnerPhoneTasks = true).normalized(),
        )
        assertEquals(
            ChannelGroupPolicy(allowGroupMentions = true),
            ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = false, allowNonOwnerPhoneTasks = true).normalized(),
        )
    }

    @Test
    fun allowsRules() {
        val mentionsOnly = ChannelGroupPolicy(allowGroupMentions = true)
        assertTrue(mentionsOnly.allowsGroupMessage(isOwner = true))
        assertFalse(mentionsOnly.allowsGroupMessage(isOwner = false))
        assertTrue(mentionsOnly.allowsPhoneTasks(isOwner = true))
        assertFalse(mentionsOnly.allowsPhoneTasks(isOwner = false))

        val anyonePhone = ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = true, allowNonOwnerPhoneTasks = true)
        assertTrue(anyonePhone.allowsGroupMessage(isOwner = false))
        assertTrue(anyonePhone.allowsPhoneTasks(isOwner = false))
    }

    @Test
    fun groupsIdentityAndAcceptance() {
        val file = File(tmp.root, "groups.json")
        val groups = ChannelGroups(file, ownerId = { "owner1" })
        // Private peer: isOwner always true (channels verify separately), accepts false (groups only).
        val priv = ChannelPeer("discord", "whoever", "dm1")
        assertTrue(groups.isOwner(priv))
        assertFalse(groups.accepts(priv))

        val ownerGroup = groupPeer("discord", "owner1", "g1")
        val otherGroup = groupPeer("discord", "other1", "g1")
        assertTrue(groups.isOwner(ownerGroup))
        assertFalse(groups.isOwner(otherGroup))
        assertEquals(null, groups.peer("discord", "owner1", "g1")) // policy off

        groups.set(ChannelGroupPolicy(allowGroupMentions = true))
        assertEquals(ownerGroup, groups.peer("discord", "owner1", "g1"))
        assertEquals(null, groups.peer("discord", "other1", "g1"))
        assertTrue(groups.accepts(ownerGroup))
        assertTrue(groups.allowsPhoneTasks(ownerGroup))
        assertFalse(groups.allowsPhoneTasks(otherGroup))

        groups.set(ChannelGroupPolicy(allowGroupMentions = true, allowAnyone = true, allowNonOwnerPhoneTasks = true))
        assertEquals(otherGroup, groups.peer("discord", "other1", "g1"))
        assertTrue(groups.allowsPhoneTasks(otherGroup))

        // Persistence round-trip.
        val reloaded = ChannelGroups(file, ownerId = { "owner1" })
        assertEquals(groups.policy.value, reloaded.policy.value)
    }

    // ------------------------------------------------------------ mentions

    @Test
    fun userIdMentionExtraction() {
        assertEquals("hello there", ChannelGroupMentions.extractUserIdMention("<@42> hello  there", "42"))
        assertEquals("hi", ChannelGroupMentions.extractUserIdMention("<@!42> hi", "42"))
        assertEquals(null, ChannelGroupMentions.extractUserIdMention("<@99> hi", "42"))
        assertEquals(null, ChannelGroupMentions.extractUserIdMention("hi", null))
        assertEquals("hey", ChannelGroupMentions.extractUserIdMention("hey <@42>", "42"))
    }

    @Test
    fun telegramMentionExtraction() {
        assertEquals("do it", ChannelGroupMentions.extractTelegramGroupText("@ShiinaBot do it", "ShiinaBot", false))
        assertEquals("x do it", ChannelGroupMentions.extractTelegramGroupText("x @shiinabot do it", "ShiinaBot", false))
        assertEquals(null, ChannelGroupMentions.extractTelegramGroupText("notmine@ShiinaBotx do it", "ShiinaBot", false))
        assertEquals("plain reply", ChannelGroupMentions.extractTelegramGroupText("plain reply", "ShiinaBot", true))
        assertEquals(null, ChannelGroupMentions.extractTelegramGroupText("plain", "ShiinaBot", false))
    }

    @Test
    fun bareMentionDetection() {
        assertTrue(ChannelGroupMentions.isBareMention("", hasAttachments = false, quotesMessage = false))
        assertFalse(ChannelGroupMentions.isBareMention("", hasAttachments = true, quotesMessage = false))
        assertFalse(ChannelGroupMentions.isBareMention("x", hasAttachments = false, quotesMessage = false))
    }

    // ------------------------------------------------------------- backoff

    @Test
    fun backoffDoublesToCapAndResets() {
        val b = ChannelBackoff(initialMs = 1_000, maxMs = 4_000, jitter = { 0.5 })
        assertEquals(1_000L, b.nextDelay())
        assertEquals(2_000L, b.nextDelay())
        assertEquals(4_000L, b.nextDelay())
        assertEquals(4_000L, b.nextDelay())
        b.reset()
        assertEquals(1_000L, b.nextDelay())
    }

    @Test
    fun backoffJitterStaysWithinEnvelope() {
        val b = ChannelBackoff(initialMs = 1_000, maxMs = 4_000, jitter = { 1.0 })
        // +20% spread on the base, still capped at maxMs.
        assertEquals(1_200L, b.nextDelay())
        assertEquals(2_400L, b.nextDelay())
        assertEquals(4_000L, b.nextDelay())
        val low = ChannelBackoff(initialMs = 1_000, maxMs = 4_000, jitter = { 0.0 })
        assertEquals(800L, low.nextDelay())
    }

    // --------------------------------------------------------------- outbox

    @Test
    fun fileOutboxRoundTrips() {
        val file = File(tmp.root, "outbox.json")
        val peer = ChannelPeer("telegram", "owner", "chat1")
        val delivery = Delivery.Result("result:r1", "chat1", "done")
        val store = FileOutboxStore(file)
        store.save(DeliveryRecord(peer, delivery, DeliveryState.Pending))
        val reloaded = FileOutboxStore(file)
        assertEquals(DeliveryState.Pending, reloaded.get("result:r1")?.state)
        assertEquals("done", (reloaded.get("result:r1")?.delivery as? Delivery.Result)?.text)
        reloaded.saveAll(listOf(DeliveryRecord(peer, delivery, DeliveryState.Delivered)))
        assertEquals(DeliveryState.Delivered, FileOutboxStore(file).get("result:r1")?.state)
        assertNull(FileOutboxStore(file).get("missing"))
    }

    // -------------------------------------------------------------- journal

    @Test
    fun journalDedupAckAndSourceImages() {
        val file = File(tmp.root, "telegram-inbox.json")
        val peer = ChannelPeer("telegram", "owner", "chat1")
        val journal = ChannelJournalStore(file)
        val msg = PendingChannelMessage("tg-1-1", peer, "hello")
        assertFalse(journal.hasMessage("tg-1-1"))
        assertEquals(msg, journal.journal(msg, sourceImages = listOf("/workspace/inbox/a.png")))
        assertTrue(journal.hasMessage("tg-1-1"))
        assertEquals(listOf(msg), journal.pending())
        // Idempotent re-journal returns the stored record.
        assertEquals(msg, journal.journal(msg.copy(text = "changed")))
        assertEquals("hello", journal.pending().single().text)

        val reloaded = ChannelJournalStore(file)
        assertEquals(listOf(msg), reloaded.pending())
        assertTrue(reloaded.hasMessage("tg-1-1"))

        reloaded.acknowledge("tg-1-1", alsoHandled = listOf("tg-1-2"))
        assertTrue(reloaded.pending().isEmpty())
        assertTrue(reloaded.hasMessage("tg-1-2")) // seen-set survives ack
    }

    @Test
    fun imagePolicyLimits() {
        ChannelImagePolicy.checkCount(1)
        ChannelImagePolicy.checkBytes(byteArrayOf(1, 2, 3), 10)
        var threw = false
        try { ChannelImagePolicy.checkCount(11) } catch (e: java.io.IOException) { threw = true }
        assertTrue(threw)
        threw = false
        try { ChannelImagePolicy.checkBytes(ByteArray(0), 10) } catch (e: java.io.IOException) { threw = true }
        assertTrue(threw)
        assertEquals(5L, ChannelImagePolicy.byteLimit(settingBytes = 5, protocolCap = 10))
        assertEquals(10L, ChannelImagePolicy.byteLimit(settingBytes = 50, protocolCap = 10))
    }
}
