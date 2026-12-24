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
 * blank/invalid tokens and WeChat send refusal. IMP-155 adds the pure
 * halves: [ChannelStore.sealedRowsOrNull] (fail-closed seal ordering) and
 * [ChannelBackoff] (jitter envelope, Retry-After, offline pause).
 * IMP-030 adds the distinct per-channel notification ids on
 * [ChannelKeepAliveService] (Telegram keeps the legacy shared id).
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
        appToken: String = "",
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
        appToken = appToken,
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

    // ------------------------------------------------ IMP-155 sealedRowsOrNull

    @Test
    fun sealedRowsAbortsOnAnySealFailureInsteadOfWritingEmptyTokens() {
        // A transient keystore failure on ANY row must abort the whole
        // write (null) so channels.json keeps its previous contents —
        // never a partial/all-empty rewrite.
        val rows = ChannelStore.sealedRowsOrNull(
            listOf(
                config(token = "tok-1"),
                config(id = "slack", token = "xoxb", appToken = "xapp-1"),
            ),
        ) { v -> if (v == "xapp-1") null else "sealed($v)" }
        assertEquals(null, rows)
    }

    @Test
    fun sealedRowsSealsEveryTokenSlotWhenSealingSucceeds() {
        val rows = ChannelStore.sealedRowsOrNull(
            listOf(config(token = "tok-1"), config(id = "slack", token = "xoxb", appToken = "xapp-1")),
        ) { v -> if (v.isBlank()) "" else "sealed($v)" }
        assertEquals(2, rows!!.size)
        assertEquals("sealed(tok-1)", rows[0].optString("tokenSealed"))
        assertEquals("", rows[0].optString("appTokenSealed"))
        assertEquals("sealed(xoxb)", rows[1].optString("tokenSealed"))
        assertEquals("sealed(xapp-1)", rows[1].optString("appTokenSealed"))
        assertEquals("slack", rows[1].optString("id"))
        assertFalse(rows[1].optBoolean("connectEnabled"))
    }

    // ---------------------------------------------------- IMP-155 ChannelBackoff

    @Test
    fun backoffDoublesToCapAndResetRestarts() {
        val b = ChannelBackoff(initialMs = 1_000L, jitter = { 0.5 }, jitterFraction = 0.0)
        assertEquals(1_000L, b.nextDelay())
        assertEquals(2_000L, b.nextDelay())
        assertEquals(4_000L, b.nextDelay())
        b.reset()
        assertEquals(1_000L, b.nextDelay())
    }

    @Test
    fun backoffJitterStaysWithinEnvelopeAndCap() {
        // jitter() = 0.0 -> -20% offset; 1.0 -> +20%; never above maxMs.
        val low = ChannelBackoff(initialMs = 1_000L, jitter = { 0.0 })
        assertEquals(800L, low.nextDelay())
        val high = ChannelBackoff(initialMs = 1_000L, jitter = { 1.0 })
        assertEquals(1_200L, high.nextDelay())
        val capped = ChannelBackoff(initialMs = 100_000L, maxMs = 30_000L, jitter = { 1.0 })
        assertEquals(ChannelBackoff.MAX_MS, capped.nextDelay())
    }

    @Test
    fun backoffHonoursRetryAfterAboveComputedAndCapsIt() {
        val b = ChannelBackoff(initialMs = 1_000L, jitterFraction = 0.0)
        // Server asks for much longer than the computed 1s -> honoured.
        assertEquals(ChannelBackoff.MAX_MS, b.honorRetryAfter(45_000L))
        // A hostile/huge hint is capped at the 5-minute ceiling via maxMs
        // when maxMs is the default 30s... (maxMs caps the return).
        val capped = ChannelBackoff(initialMs = 1_000L, maxMs = ChannelBackoff.MAX_RETRY_AFTER_MS, jitterFraction = 0.0)
        assertEquals(ChannelBackoff.MAX_RETRY_AFTER_MS, capped.honorRetryAfter(10 * 60_000L))
        // Null / non-positive hint degrades to plain backoff.
        assertEquals(1_000L, ChannelBackoff(initialMs = 1_000L, jitterFraction = 0.0).honorRetryAfter(null))
        assertEquals(1_000L, ChannelBackoff(initialMs = 1_000L, jitterFraction = 0.0).honorRetryAfter(0L))
    }

    @Test
    fun backoffParsesRetryAfterDeltaSecondsAndDates() {
        assertEquals(5_000L, ChannelBackoff.parseRetryAfterMs("5"))
        assertEquals(5_000L, ChannelBackoff.parseRetryAfterMs(" 5 "))
        // Fractional delta-seconds (Discord retry_after is a Double).
        assertEquals(1_500L, ChannelBackoff.parseRetryAfterMs("1.5"))
        assertEquals(250L, ChannelBackoff.parseRetryAfterMs("0.25"))
        assertEquals(null, ChannelBackoff.parseRetryAfterMs("-1.5"))
        assertEquals(null, ChannelBackoff.parseRetryAfterMs(null))
        assertEquals(null, ChannelBackoff.parseRetryAfterMs(""))
        assertEquals(null, ChannelBackoff.parseRetryAfterMs("garbage"))
        assertEquals(null, ChannelBackoff.parseRetryAfterMs("0"))
        assertEquals(null, ChannelBackoff.parseRetryAfterMs("-3"))
        // Capped at 5 minutes.
        assertEquals(ChannelBackoff.MAX_RETRY_AFTER_MS, ChannelBackoff.parseRetryAfterMs("99999"))
        // HTTP-date form: 10s in the future -> ~10s wait (bounded check,
        // the exact ms depends on the injected now).
        val now = 1_700_000_000_000L
        val future = java.time.ZonedDateTime.ofInstant(
            java.time.Instant.ofEpochMilli(now + 10_000L), java.time.ZoneOffset.UTC,
        ).format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        val parsed = ChannelBackoff.parseRetryAfterMs(future, nowMs = now)
        assertTrue(parsed != null && parsed in 9_000L..10_000L)
    }

    @Test
    fun backoffPausesWhileOfflineAndResumesOnline() {
        var online = false
        val b = ChannelBackoff(initialMs = 1_000L, jitterFraction = 0.0, online = { online })
        assertTrue(b.shouldPauseOffline())
        // Offline: full cap pause, sequence not burned.
        assertEquals(ChannelBackoff.MAX_MS, b.nextDelayWhileOffline())
        online = true
        assertFalse(b.shouldPauseOffline())
        assertEquals(1_000L, b.nextDelayWhileOffline())
        // Online + Retry-After header: the larger wait wins.
        val b2 = ChannelBackoff(initialMs = 1_000L, jitterFraction = 0.0, online = { true })
        assertEquals(20_000L, b2.nextDelayWhileOffline(retryAfterHeader = "20"))
    }

    // ------------------------------------------------- IMP-030 notification ids

    @Test
    fun keepAliveNotificationIdsAreDistinctPerChannel() {
        // IMP-030: the four dataSync keep-alive services must not share one
        // notification id (one channel starting/stopping cancelled the
        // others' foreground notifications). Telegram keeps the legacy
        // shared id 7910; the rest are distinct neighbours.
        val ids = ChannelKeepAliveService.NOTIF_IDS
        assertEquals(setOf("telegram", "discord", "slack", "wechat"), ids.keys)
        assertEquals(4, ids.values.toSet().size)
        assertEquals(7910, ids["telegram"])
        assertEquals(ChannelKeepAliveService.NOTIF_ID, ids["telegram"])
        assertEquals(ChannelKeepAliveService.NOTIF_TELEGRAM, ids["telegram"])
        assertEquals(ChannelKeepAliveService.NOTIF_DISCORD, ids["discord"])
        assertEquals(ChannelKeepAliveService.NOTIF_SLACK, ids["slack"])
        assertEquals(ChannelKeepAliveService.NOTIF_WECHAT, ids["wechat"])
        // The adapter channel ids the map is keyed by are the real ones.
        assertEquals(ids["telegram"], ChannelKeepAliveService.NOTIF_IDS[TelegramChannelAdapter.ID])
        assertEquals(ids["discord"], ChannelKeepAliveService.NOTIF_IDS[DiscordChannelAdapter.ID])
        assertEquals(ids["slack"], ChannelKeepAliveService.NOTIF_IDS[SlackChannelAdapter.ID])
        assertEquals(ids["wechat"], ChannelKeepAliveService.NOTIF_IDS[WechatChannelAdapter.ID])
    }
}
