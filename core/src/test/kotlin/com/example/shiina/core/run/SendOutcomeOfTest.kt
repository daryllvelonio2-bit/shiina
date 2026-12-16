package com.example.shiina.core.run

import com.example.shiina.core.cap.discord.DiscordApiException
import com.example.shiina.core.cap.slack.SlackApiException
import com.example.shiina.core.cap.telegram.TelegramApiException
import com.example.shiina.core.cap.telegram.TelegramHttpException
import com.example.shiina.core.cap.wechat.WechatApiException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

/** One algorithm for all four channels' send exceptions: an explicit server rejection counts as failed, network IO as uncertain, everything else as failed. */
class SendOutcomeOfTest {
    @Test fun apiRejectionsFailOnEveryChannel() {
        for (e in listOf(
            WechatApiException(1, "x"), TelegramApiException(400, "x"),
            DiscordApiException(403, message = "x"), SlackApiException("channel_not_found", "x"),
        )) assertEquals(e.javaClass.simpleName, SendOutcome.Failed, sendOutcomeOf(e))
    }

    @Test fun networkIoIsUncertainAndLocalErrorsFail() {
        assertEquals(SendOutcome.Uncertain, sendOutcomeOf(SocketTimeoutException()))
        assertEquals(SendOutcome.Uncertain, sendOutcomeOf(IOException("reset")))
        assertEquals(SendOutcome.Uncertain, sendOutcomeOf(TelegramHttpException(502)))
        assertEquals(SendOutcome.Failed, sendOutcomeOf(IllegalStateException()))
    }

    @Test(expected = CancellationException::class) fun cancellationIsRethrown() {
        sendOutcomeOf(CancellationException("stop"))
    }
}
