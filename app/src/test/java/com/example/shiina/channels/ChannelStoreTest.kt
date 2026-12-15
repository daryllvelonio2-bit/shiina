package com.example.shiina.channels

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM tests for the pure halves of the channels package: the
 * [ChannelConfig] status lines (P194–P199), the [ChannelCatalog] facts and
 * the no-network guards in [ChannelProbe].
 *
 * [ChannelStore] persistence needs AndroidKeyStore-sealed file I/O and
 * [ChannelProbe.probe]/send paths open real HTTPS connections to vendor
 * APIs; both are harness-only (see .verify/eval-harness.md). The probe
 * assertions here stay on the early returns that never touch the network:
 * blank/invalid tokens and WeChat send refusal.
 *
 * Time-format note: [ChannelConfig.probeLine]/[ChannelConfig.sendLine]
 * format with the JVM default zone, so the clock part is asserted
 * structurally (suffix text) except through the fixed epoch-0 rendering
 * being zone-dependent; the zone-independent "not tested yet" branches are
 * asserted exactly.
 */
class ChannelStoreTest {

    private fun config(
        id: String = "telegram",
        label: String = "Telegram",
        token: String = "",
        hasToken: Boolean = false,
        ownerChatId: String = "",
        connectEnabled: Boolean = false,
        lastProbeAtMs: Long = 0L,
        lastProbeResult: String = "",
        lastSendAtMs: Long = 0L,
        lastSendResult: String = "",
    ) = ChannelConfig(
        id = id,
        label = label,
        token = token,
        hasToken = hasToken,
        ownerChatId = ownerChatId,
        connectEnabled = connectEnabled,
        lastProbeAtMs = lastProbeAtMs,
        lastProbeResult = lastProbeResult,
        lastSendAtMs = lastSendAtMs,
        lastSendResult = lastSendResult,
    )

    // -------------------------------------------------------------- statusLine

    @Test
    fun statusLineWalksNoTokenToFullyBonded() {
        assertEquals("No token saved", config().statusLine)
        assertEquals("Token saved · connect is off", config(token = "abc123").statusLine)
        assertEquals(
            "Token saved · connect on · no owner chat",
            config(token = "abc123", connectEnabled = true).statusLine,
        )
        assertEquals(
            "Token saved · connect on · owner chat set",
            config(token = "abc123", connectEnabled = true, ownerChatId = "42").statusLine,
        )
    }

    @Test
    fun statusLineTreatsHasTokenFlagAsSavedEvenWithBlankMemoryToken() {
        // loadAll marks hasToken from the sealed token; a cleared in-memory
        // token with the flag set must not read "No token saved".
        assertEquals("Token saved · connect is off", config(hasToken = true).statusLine)
    }

    @Test
    fun probeAndSendLinesReportAbsenceHonestly() {
        assertEquals("Not tested yet", config().probeLine)
        assertEquals("No test message sent yet", config().sendLine)
        // Timestamp alone without a result still counts as absent.
        assertEquals("Not tested yet", config(lastProbeAtMs = 5L).probeLine)
        assertEquals("No test message sent yet", config(lastSendAtMs = 5L).sendLine)
        // Result alone without a timestamp also counts as absent.
        assertEquals("Not tested yet", config(lastProbeResult = "ok").probeLine)
    }

    @Test
    fun probeAndSendLinesAppendTheStoredResultAfterTheTime() {
        val probe = config(lastProbeAtMs = 1_700_000_000_000L, lastProbeResult = "token rejected (HTTP 401)").probeLine
        assertTrue(probe.endsWith(" · token rejected (HTTP 401)"))
        val send = config(lastSendAtMs = 1_700_000_000_000L, lastSendResult = "accepted").sendLine
        assertTrue(send.endsWith(" · accepted"))
    }

    // ---------------------------------------------------------------- catalog

    @Test
    fun catalogListsTheFourKnownChannelsWithSettingsLabels() {
        assertEquals(
            listOf("telegram", "discord", "slack", "wechat"),
            ChannelCatalog.all.map { it.id },
        )
        assertEquals(
            listOf("Telegram", "Discord", "Slack", "WeChat"),
            ChannelCatalog.all.map { it.label },
        )
        assertEquals("telegram", ChannelCatalog.TELEGRAM)
        assertEquals("discord", ChannelCatalog.DISCORD)
        assertEquals("slack", ChannelCatalog.SLACK)
        assertEquals("wechat", ChannelCatalog.WECHAT)
    }

    @Test
    fun catalogByIdFindsKnownAndMissesUnknown() {
        assertEquals("Slack", ChannelCatalog.byId("slack")?.label)
        assertEquals(null, ChannelCatalog.byId("matrix"))
        assertEquals(null, ChannelCatalog.byId(""))
    }

    @Test
    fun catalogBasesAreTheVendorHttpsRoots() {
        assertEquals("https://api.telegram.org", ChannelCatalog.TELEGRAM_BASE)
        assertEquals("https://ilinkai.weixin.qq.com", ChannelCatalog.WECHAT_BASE)
        assertTrue(ChannelCatalog.DISCORD_BASE.startsWith("https://"))
        assertTrue(ChannelCatalog.SLACK_BASE.startsWith("https://"))
    }

    @Test
    fun catalogHintsCoverEveryChannelAndDefault() {
        assertEquals("BotFather bot token", ChannelCatalog.tokenHint("telegram"))
        assertTrue(ChannelCatalog.tokenHint("slack").contains("xoxb-"))
        assertEquals("Token", ChannelCatalog.tokenHint("smoke-signals"))
        assertTrue(ChannelCatalog.ownerChatHint("telegram").contains("numeric"))
        assertEquals("Owner chat id", ChannelCatalog.ownerChatHint("smoke-signals"))
    }

    // ------------------------------------------------------- probe early exits

    @Test
    fun probeWithBlankTokenNeverTouchesTheNetwork() {
        for (id in listOf("telegram", "discord", "slack")) {
            val result = ChannelProbe.probe(config(id = id, label = id))
            assertEquals("No token saved — nothing to test.", result.line)
            assertTrue(result.atMs > 0L)
        }
    }

    @Test
    fun probeWithMalformedTelegramTokenStopsBeforeTheNetwork() {
        val result = ChannelProbe.probe(config(token = "not-a-bot-token"))
        assertEquals(
            "Token format does not look like a Telegram bot token. Reachability was not tested with it.",
            result.line,
        )
    }

    @Test
    fun probeOfUnknownChannelIsHonestWithoutNetwork() {
        val result = ChannelProbe.probe(config(id = "matrix", label = "Matrix"))
        assertEquals("Unknown channel.", result.line)
    }

    @Test
    fun canSendTestNeedsTokenOwnerAndNonWeChat() {
        assertFalse(ChannelProbe.canSendTest(config(ownerChatId = "1")))
        assertTrue(ChannelProbe.canSendTest(config(token = "t", ownerChatId = "1")))
        assertTrue(ChannelProbe.canSendTest(config(token = "t", ownerChatId = "1", id = "discord", label = "Discord")))
        assertFalse(
            ChannelProbe.canSendTest(config(token = "t", ownerChatId = "1", id = "wechat", label = "WeChat")),
        )
        // Whitespace-only values do not count as set for the first two checks
        // (blank owner) — token whitespace is non-blank here by design of the
        // predicate, so assert only the owner branch.
        assertFalse(ChannelProbe.canSendTest(config(token = "t", ownerChatId = "  ")))
    }

    @Test
    fun sendTestMessageGuardsFireBeforeAnyNetwork() {
        val wechat = ChannelProbe.sendTestMessage(
            config(id = "wechat", label = "WeChat", token = "t", ownerChatId = "u", connectEnabled = true),
        )
        assertEquals(ChannelProbe.wechatSendUnavailableLine(), wechat.line)
        assertTrue(wechat.line.contains("contextToken"))

        val connectOff = ChannelProbe.sendTestMessage(
            config(token = "t", ownerChatId = "42", connectEnabled = false),
        )
        assertEquals("Connect is off for Telegram — the test message was not sent.", connectOff.line)

        val noToken = ChannelProbe.sendTestMessage(
            config(token = "", ownerChatId = "42", connectEnabled = true),
        )
        assertEquals("No token saved — nothing was sent.", noToken.line)

        val noOwner = ChannelProbe.sendTestMessage(
            config(token = "t", ownerChatId = "", connectEnabled = true),
        )
        assertEquals("No owner chat set — nothing was sent.", noOwner.line)
    }

    @Test
    fun wechatSendUnavailableLineNamesBothMissingInputs() {
        val line = ChannelProbe.wechatSendUnavailableLine()
        assertTrue(line.contains("channelVersion"))
        assertTrue(line.contains("contextToken"))
    }

    @Test
    fun newClientIdIsPrefixedAndUnique() {
        val a = ChannelProbe.newClientId()
        val b = ChannelProbe.newClientId()
        assertTrue(a.startsWith("shiina-test-"))
        assertFalse(a == b)
    }
}
