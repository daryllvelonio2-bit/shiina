package com.example.shiina.core.cap.web

import com.example.shiina.core.screen.uistate.ScreenCheck
import com.example.shiina.core.screen.uistate.ScreenDiagnosis
import com.example.shiina.core.screen.uistate.ScreenFacts
import com.example.shiina.core.screen.uistate.ScreenState
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI

/**
 * Facts gathered from a web page: [base] shared with the phone (visible text, password fields, black frames...), plus the main document's HTTP status,
 * addresses of frames in the page (cross-origin only), and the current page's host name.
 */
data class WebFacts(val base: ScreenFacts, val httpStatus: Int?, val frameUrls: List<String>, val host: String?)

/** Web barrier judgement: first the web-only signs, then fall back to the same [ScreenDiagnosis.classify] the phone uses. */
object WebBarrier {
    private val RISK_STATUS = setOf(403, 429, 503)
    private val RISK_WORDS = listOf("access restricted", "frequent", "abnormal", "blocked", "too many requests")

    /** Frame hosts of human-verification services (recognized by domain suffix). */
    private val CAPTCHA_HOSTS = listOf(
        "recaptcha.net", "hcaptcha.com", "challenges.cloudflare.com", "geetest.com", "arkoselabs.com", "funcaptcha.com",
    )
    /** Hosts distinguished by path rather than dedicated to verification (host, path prefix). */
    private val CAPTCHA_PATHS = listOf("google.com" to "/recaptcha", "gstatic.com" to "/recaptcha")
    private val CAPTCHA_HOST_WORDS = listOf("captcha")

    /**
     * Wording on risk-control block pages (the site judges this visit inhuman or the environment wrong), counting when it appears alone (whitespace removed, case-insensitive when compared).
     * Recognized only on pages with little text: long articles about such problems do not count.
     */
    private val INTERSTITIAL_WORDS = listOf(
        "abnormal access", "unusual access", "unusual access behavior", "access anomaly", "abnormal environment", "environment anomaly", "security risk", "access risk",
        "too many operations", "operations too frequent", "access too frequent", "requests too frequent", "frequent access",
        "unusualtraffic", "unusualactivity", "suspiciousactivity", "automatedqueries", "automatedrequests", "checkingyourbrowser",
        "accesstemporarilyrestricted", "requestwasblocked", "requesthasbeenblocked",
    )
    /** Titles alone ("security notice", "security check") additionally need abnormal / verify / frequent wording on the same page. */
    private val INTERSTITIAL_TITLES = listOf("security notice", "security check", "security warning", "securitycheck", "securitynotice", "securityverification")
    private val INTERSTITIAL_CUES = listOf("abnormal", "verify", "frequent", "risk", "unusual", "verify", "suspicious", "robot", "automated")
    /** Cap for "little text on the page": total visible-text characters (whitespace removed), and item count. */
    private const val INTERSTITIAL_MAX_CHARS = 800
    private const val INTERSTITIAL_MAX_TEXTS = 40

    /** Wording in API responses saying risk control blocked the visit: the same class as [INTERSTITIAL_WORDS], plus common API spellings. */
    private val API_RISK_WORDS = INTERSTITIAL_WORDS + listOf(
        "environment risk", "account risk", "abnormal request", "access restricted", "abnormal", "riskcontrol", "toomanyrequests", "ratelimit",
    )
    /** Only these top-level response fields that report information are looked at (compared lowercase). */
    private val API_MESSAGE_KEYS = setOf("message", "msg", "errmsg", "errormsg", "error_msg", "errormessage", "error", "tip", "tips", "toast", "reason")
    private const val API_MESSAGE_MAX = 200

    /** Whitespace removed when comparing: "download the app to continue" and "downloadtheapptocontinue" count the same. */
    private val UNSUPPORTED_WORDS = listOf(
        "open in a browser", "browser not supported", "this browser is not supported", "download the app to continue", "browserisnotsupported", "browsernotsupported",
    )

    fun classify(f: WebFacts): ScreenCheck {
        // The phone's own rules already judged that a human is needed (password field, verification-code wording, payment); trust that
        val base = ScreenDiagnosis.classify(f.base)
        if (base.state == ScreenState.NEEDS_HUMAN) return base
        val text = f.base.texts.joinToString("\n").lowercase()
        val compact = text.filterNot(Char::isWhitespace)
        val app = f.base.currentApp ?: f.host
        if (f.httpStatus in RISK_STATUS) {
            RISK_WORDS.firstOrNull { it in text }?.let {
                return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "access_blocked", "HTTP ${f.httpStatus} with text: $it")
            }
        }
        f.frameUrls.firstOrNull { captchaFrame(it, f.host) }?.let {
            return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "captcha", "verification frame from ${WebUrlPolicy.host(it)}")
        }
        interstitial(f.base.texts, compact)?.let {
            return ScreenCheck(ScreenState.NEEDS_HUMAN, app, true, "access_blocked", "risk-control page: \"$it\"")
        }
        UNSUPPORTED_WORDS.firstOrNull { it in compact }?.let {
            return ScreenCheck(ScreenState.NORMAL, app, false, ScreenDiagnosis.UNSUPPORTED_BROWSER,
                "the site refuses this embedded browser (\"$it\"): switch route to the app if it is installed, or end_not_done")
        }
        return base
    }

    /** Risk-control block wording on a page with little text; null when absent. */
    private fun interstitial(texts: List<String>, compact: String): String? {
        if (texts.size > INTERSTITIAL_MAX_TEXTS || compact.length > INTERSTITIAL_MAX_CHARS) return null
        INTERSTITIAL_WORDS.firstOrNull { it in compact }?.let { return it }
        val title = INTERSTITIAL_TITLES.firstOrNull { it in compact } ?: return null
        return INTERSTITIAL_CUES.firstOrNull { it in compact }?.let { "$title … $it" }
    }

    /**
     * Whether an API response the page itself received [body] says risk control blocked the visit: the message-reporting fields (message, msg, error...) at the JSON object's top level carry such wording.
     * Returns that wording (truncated); null when not JSON, no such field, or nothing said.
     */
    fun apiRisk(body: String?): String? {
        val text = body?.trim()?.takeIf { it.startsWith("{") } ?: return null
        val o = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return null
        for ((k, v) in o) {
            if (k.lowercase() !in API_MESSAGE_KEYS) continue
            val s = (v as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
            val compact = s.lowercase().filterNot(Char::isWhitespace)
            if (compact.length > API_MESSAGE_MAX) continue
            if (API_RISK_WORDS.any { it in compact }) return s.trim().take(API_MESSAGE_MAX)
        }
        return null
    }

    /** A cross-origin frame (different host from the page) pointing at a human-verification service. */
    private fun captchaFrame(url: String, pageHost: String?): Boolean {
        val h = WebUrlPolicy.host(url) ?: return false
        if (pageHost != null && h == pageHost.lowercase().removePrefix("www.")) return false
        fun under(d: String) = h == d || h.endsWith(".$d")
        val path = runCatching { URI(url.trim()).rawPath }.getOrNull().orEmpty()
        return CAPTCHA_HOSTS.any(::under) || CAPTCHA_PATHS.any { (d, p) -> under(d) && path.startsWith(p) } ||
            CAPTCHA_HOST_WORDS.any { it in h }
    }
}
