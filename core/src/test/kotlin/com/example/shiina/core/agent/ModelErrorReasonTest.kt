package com.example.shiina.core.agent

import com.example.shiina.core.model.ModelError
import com.example.shiina.core.model.NetworkFailureKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelErrorReasonTest {
    /** Stand-in for the deleted production helper: the same text the UI would show. */
    private fun userReason(e: ModelError): String = FailureTexts.text(FailureCode.of(e))

    @Test fun rateLimitHasStableFailureCode() {
        val failure = StopRules.modelFailed(ModelError.RateLimited(null))
        assertEquals(FailKind.Model, failure.kind)
        assertEquals(FailureCode.ModelRateLimited, failure.code)
        assertEquals(
            FailureCode.Network(NetworkFailureKind.Other),
            StopRules.modelFailed(ModelError.Network()).code,
        )
        // IMP-104: each transport subtype keeps its own failure code and actionable text.
        assertEquals(FailureCode.Network(NetworkFailureKind.Dns), StopRules.modelFailed(ModelError.Network(java.net.UnknownHostException("api.example.com"))).code)
        val timeout = StopRules.modelFailed(ModelError.Network(java.net.SocketTimeoutException("timeout"))).reason
        val tls = StopRules.modelFailed(ModelError.Network(javax.net.ssl.SSLHandshakeException("handshake failed"))).reason
        val refused = StopRules.modelFailed(ModelError.Network(java.net.ConnectException("Connection refused"))).reason
        val dns = StopRules.modelFailed(ModelError.Network(java.net.UnknownHostException("api.example.com"))).reason
        assertTrue(timeout.startsWith("The model service did not respond in time"))
        assertTrue(tls.startsWith("The secure connection (TLS)"))
        assertTrue(refused.startsWith("The model service refused the connection"))
        assertTrue(dns.startsWith("Could not find the model service's address"))
        assertTrue(java.util.Set.of(timeout, tls, refused, dns).size == 4)
        // A wrapped cause is still classified through the chain.
        assertEquals(NetworkFailureKind.Refused, ModelError.Network(java.io.IOException("wrapper", java.net.ConnectException("refused"))).kind)
    }

    /** Model not found: when the model name is known, say which one, where to change it and what a model name roughly looks like; fall back to the general wording when it is unknown. */
    @Test fun modelNotFoundNamesTheModel() {
        assertEquals(
            "Model \"gemini\" does not exist at this provider. Go to Settings > Models and check the model name (enter the full model ID, e.g. a Gemini name like gemini-flash-latest) or switch to the matching preset.",
            StopRules.modelFailed(ModelError.ModelNotFound("gemini")).reason,
        )
        assertEquals("That model could not be found. Check the model name and Base URL in Settings > Models.", StopRules.modelFailed(ModelError.ModelNotFound()).reason)
        assertEquals("Model not found: gemini", ModelError.ModelNotFound("gemini").message)
    }

    /** A 404 may also be a gateway or relay saying something else: with server wording, quote it and do not assert the model does not exist, and do not double a trailing period; without wording, the same as above. */
    @Test fun modelNotFoundCarriesWhatTheServerSaid() {
        assertEquals(
            "Calling model \"group/rpa\": Server reply: none of group/rpa's models is ready. The model name may be wrong, or the service is temporarily unavailable." +
                " Go to Settings > Models and check the model name (enter the full model ID, e.g. a Gemini name like gemini-flash-latest) or switch to the matching preset.",
            StopRules.modelFailed(ModelError.ModelNotFound("group/rpa", "none of group/rpa's models is ready")).reason,
        )
        assertEquals(
            "Server reply: The model `x` does not exist. The model name may be wrong, or the service is temporarily unavailable. Check the model name and Base URL in Settings > Models.",
            StopRules.modelFailed(ModelError.ModelNotFound("", "The model `x` does not exist.")).reason,
        )
        val said = StopRules.modelFailed(ModelError.ModelNotFound("m", "gone")).reason
        assertFalse(said.contains("does not exist"))
    }

    /** Server wording quoted mid-sentence: all three failures that carry wording drop only one trailing period; a truncation ellipsis is left alone. */
    @Test fun quotedServerTextDropsOneTrailingPeriod() {
        fun reasons(detail: String) = listOf(
            StopRules.modelFailed(ModelError.ModelNotFound("m", detail)).reason,
            StopRules.modelFailed(ModelError.ChatGptNotEligible(detail)).reason,
            StopRules.modelFailed(ModelError.AccountPlanNotAllowed("ChatGPT", detail)).reason,
        )
        reasons("Not allowed.").forEach { assertTrue(it, it.contains("Not allowed.") && !it.contains("Not allowed..")) }
        reasons("Denied.").forEach { assertTrue(it, it.contains("Denied.") && !it.contains("Denied..")) }
        reasons("Not allowed").forEach { assertTrue(it, it.contains("Not allowed. ")) }
        reasons("Too long…").forEach { assertTrue(it, it.contains("Too long….")) }
        reasons("Wait...").forEach { assertTrue(it, it.contains("Wait....")) }
    }

    /** A model this account cannot use, or one that does not support tools: say which one, where to switch, or how to enable it in the provider console. */
    @Test fun modelNotAvailableNamesTheModel() {
        assertEquals(
            "Model \"qwen-max\" is not enabled for this account, or the account lacks permission. Go to Settings > Models to pick another model, or enable it in the provider console.",
            StopRules.modelFailed(ModelError.ModelNotAvailable("qwen-max", "not activated")).reason,
        )
        assertEquals(
            "Model \"gemma\" does not support tool calls, and Shiina needs tools to work. Go to Settings > Models to pick a model that supports tool calls.",
            StopRules.modelFailed(ModelError.ToolsUnsupported("gemma")).reason,
        )
    }

    /** A model that refuses attached images: say plainly that the image was refused and where to set a vision-capable model. */
    @Test fun imageUnsupportedSaysTheImageWasRefused() {
        assertEquals(
            "Model \"gemma\" refused the attached image because it does not accept images, so Shiina could not read it. " +
                "Server reply: gemma does not support image input. " +
                "Set a vision-capable model in Settings > Models > Vision, or pick a main model that accepts images, then send the image again.",
            StopRules.modelFailed(ModelError.ImageUnsupported("gemma", "gemma does not support image input.")).reason,
        )
        val bare = StopRules.modelFailed(ModelError.ImageUnsupported()).reason
        assertTrue(bare, bare.contains("refused the attached image") && bare.contains("Settings > Models > Vision"))
        assertFalse(bare, bare.contains("Server reply"))
    }

    /** When the server rejects the thinking effort, keep the parameter error and point at the level setting instead of blaming the Base URL or the API type. */
    @Test fun rejectedReasoningEffortPointsToTheActualSetting() {
        val detail = "Invalid value: 'ultra'. Supported values are: 'none', 'minimal', 'low', 'medium', 'high', 'xhigh', and 'max'."
        val reason = StopRules.modelFailed(ModelError.ReasoningEffortRejected(detail)).reason
        assertTrue(reason.contains(detail.dropLast(1)))
        assertTrue(reason.contains("set thinking effort to the default"))
        assertFalse(reason.contains("Base URL"))
        assertFalse(reason.contains("API type"))
    }

    /** The whole chain failed: the main message is the main model's error, followed by each model's status code and a one-line summary (MK-1 batch 2). */
    @Test fun chainFailedLeadsWithPrimaryAndListsTrail() {
        val primary = ModelError.RateLimited(null)
        val e = ModelError.ChainFailed(primary, listOf("inferx-main" to primary, "gemini-backup" to ModelError.Server(400)))
        val reason = StopRules.modelFailed(e).reason
        assertTrue(reason.startsWith(userReason(primary)))
        assertTrue(reason.contains("\"inferx-main\" HTTP 429"))
        assertTrue(reason.contains("\"gemini-backup\" HTTP 400"))
    }

    /** A cut stream has its own wording and does not mention the Base URL; only when the reply really cannot be parsed (format mismatch) does it point at the Base URL and API type. */
    @Test fun serverErrorIncludesQuotedDetailWhenPresentAndOmitsWhenBlank() {
        val withDetail = userReason(ModelError.Server(400, "Invalid schema: Pointer '/\$defs/Filter' does not exist."))
        assertTrue(withDetail.contains("HTTP 400: Invalid schema: Pointer '/\$defs/Filter' does not exist"))
        assertFalse(withDetail.contains("does not exist.)"))

        assertEquals("Model service error (HTTP 500); please try again later.", userReason(ModelError.Server(500, null)))
        assertEquals("Model service error (HTTP 502); please try again later.", userReason(ModelError.Server(502, "   ")))
        assertEquals("Model service error (HTTP 502); please try again later.", userReason(ModelError.Server(502, "<html><body>502 Bad Gateway</body></html>")))

        val redacted = userReason(ModelError.Server(400, "Invalid key sk-1234567890abcdef123456 or Bearer secretToken123456"))
        assertFalse(redacted.contains("sk-1234567890abcdef123456"))
        assertFalse(redacted.contains("secretToken123456"))
        assertTrue(redacted.contains("***"))
    }

    @Test fun streamCutIsNotBlamedOnConfiguration() {
        val cut = StopRules.modelFailed(ModelError.StreamCut()).reason
        assertTrue(cut.contains("connection was broken upstream"))
        assertTrue(cut.contains("after retries"))
        assertFalse(cut.contains("Base URL"))
        assertFalse(cut.contains("API type"))
        assertTrue(StopRules.modelFailed(ModelError.BadResponse("streaming reply is not valid JSON")).reason.contains("Check that the Base URL and API type match"))
    }

    /** Once the UI translation is installed, failures produced by core take their text from the UI by failure code; the code and its parameters are carried as they are. */
    @Test fun installedTranslationRendersEveryStopRule() {
        try {
            FailureTexts.localized = { "L:$it" }
            assertEquals("L:${FailureCode.StepLimit(5)}", StopRules.stepLimit(5).reason)
            assertEquals(FailureCode.NoAnswer, StopRules.noAnswer().code)
            assertTrue(StopRules.modelFailed(ModelError.Server(502)).reason.startsWith("L:Server"))
            assertTrue(StopRules.modelFailed(IllegalStateException("x")).code is FailureCode.ModelException)
        } finally {
            FailureTexts.localized = null
        }
    }
}