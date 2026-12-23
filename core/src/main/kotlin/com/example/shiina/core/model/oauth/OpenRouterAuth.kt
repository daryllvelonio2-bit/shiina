package com.example.shiina.core.model.oauth

import com.example.shiina.core.model.HttpSupport
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Random values of one OpenRouter authorization: freshly generated each time. [callbackUrl] is this attempt's local callback address. */
data class OpenRouterAttempt(val state: String, val verifier: String, val callbackUrl: String) {
    val challenge: String get() = Pkce.challenge(verifier)
}

/**
 * Sign in with an OpenRouter account: OpenRouter's official OAuth PKCE for third-party apps. Open the authorization page in the browser; after the user agrees, the browser returns to the local callback carrying a `code`,
 * which with the verifier exchanges for an API Key belonging to this user. What comes back is an ordinary OpenRouter Key,
 * used afterwards exactly like a pasted-Key OpenRouter provider (model listing and calls through [API_BASE]).
 * Keys never enter logs; exception text holds only class and error code.
 */
class OpenRouterAuth(
    private val http: OkHttpClient,
    private val authUrl: String = AUTH_URL,
    private val keysUrl: String = KEYS_URL,
) {
    private val json = ShiinaJson.lenientKeys

    fun newAttempt(callbackUrl: String) = OpenRouterAttempt(Pkce.state(), Pkce.verifier(), callbackUrl)

    /** Authorization page URL: callback address, S256 challenge, Key name (prefilled, user-editable), state. */
    fun authorizeUrl(attempt: OpenRouterAttempt): String = authUrl.toHttpUrl().newBuilder()
        .addQueryParameter("callback_url", attempt.callbackUrl)
        .addQueryParameter("code_challenge", attempt.challenge)
        .addQueryParameter("code_challenge_method", "S256")
        .addQueryParameter("key_label", KEY_LABEL)
        .addQueryParameter("state", attempt.state)
        .build().toString()

    /**
     * Whether the local callback accepts this hit: a matching state is accepted; no state, no code, or an `error` (OpenRouter sends no state when the user refuses on the authorization page) is also accepted,
     * counting as not agreed. Anything else (a code with a missing or mismatched state, or nothing at all) is rejected: not from this attempt, reply 400 and keep waiting.
     */
    fun accepts(params: Map<String, String>, attempt: OpenRouterAttempt): Boolean {
        val state = params["state"]
        if (state != null) return state == attempt.state
        return params["code"].isNullOrEmpty() && !params["error"].isNullOrEmpty()
    }

    /** Take the `code` from the callback; absent means the user did not agree (or the authorization page errored). */
    fun readCallback(params: Map<String, String>, attempt: OpenRouterAttempt): String {
        val state = params["state"]
        if (state != null && state != attempt.state) throw AccountSignInException(AccountSignInFailure.Rejected, "state")
        val code = params["code"]?.takeIf { it.isNotEmpty() }
            ?: throw AccountSignInException(AccountSignInFailure.Denied, params["error"]?.take(40) ?: "no_code")
        if (state == null) throw AccountSignInException(AccountSignInFailure.Rejected, "state")
        return code
    }

    /**
     * Exchange `code` + verifier for a Key (`POST /api/v1/auth/keys`). 400 means the challenge method does not match, 403 means a bad code or verifier, or an expired code (10 minutes).
     * On failure only the status code comes back, never the response body.
     */
    suspend fun exchange(code: String, attempt: OpenRouterAttempt): String {
        val body = buildJsonObject {
            put("code", code)
            put("code_verifier", attempt.verifier)
            put("code_challenge_method", "S256")
        }.toString().toRequestBody(JSON_TYPE)
        val raw = try {
            HttpSupport.execute(http, Request.Builder().url(keysUrl).header("Accept", "application/json").post(body).build())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError) {
            throw AccountSignInException(AccountSignInFailure.Network, "http", e)
        }
        when {
            raw.status == 403 -> throw AccountSignInException(AccountSignInFailure.Expired, "http_403")
            raw.status == 429 || raw.status in 500..599 -> throw AccountSignInException(AccountSignInFailure.Network, "http_${raw.status}")
            raw.status != 200 -> throw AccountSignInException(AccountSignInFailure.Rejected, "http_${raw.status}")
        }
        val root = runCatching { json.parseToJsonElement(raw.body) as? JsonObject }.getOrNull()
        return (root?.get("key") as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw AccountSignInException(AccountSignInFailure.Rejected, "no_key")
    }

    companion object {
        const val AUTH_URL = "https://openrouter.ai/auth"
        const val KEYS_URL = "https://openrouter.ai/api/v1/auth/keys"
        /** Endpoint root the obtained Key calls, same as the OpenRouter preset. */
        const val API_BASE = "https://openrouter.ai/api/v1"
        /** The page where the user manages (deletes) Keys on OpenRouter. */
        const val KEYS_PAGE = "https://openrouter.ai/settings/keys"
        /** The Key name prefilled on the authorization page; the user recognizes the key by it on the Keys page. */
        const val KEY_LABEL = "Shiina"
        /** The callback address uses localhost (OpenRouter states any local port works); the listener binds only 127.0.0.1. */
        const val CALLBACK_HOST = "localhost"
        private val JSON_TYPE = "application/json".toMediaType()
    }
}

/**
 * Run one OpenRouter sign-in: start the local callback -> [openBrowser] opens the authorization page -> wait for the callback -> exchange for a Key.
 * Only after the exchange step finishes (within [finishTimeoutMs]) is a result page returned to the browser: [page] receives null on success, otherwise the failure reason.
 * Failures throw [AccountSignInException]; cancellation propagates as-is. Returns the obtained API Key.
 */
suspend fun signInWithOpenRouter(
    auth: OpenRouterAuth,
    openBrowser: (String) -> Unit,
    page: (AccountSignInException?) -> String,
    timeoutMs: Long = 5 * 60_000L,
    finishTimeoutMs: Long = 20_000L,
): String {
    var outcome: Result<String>? = null
    LoopbackCallback.open().use { cb ->
        val attempt = auth.newAttempt(cb.redirectUri(OpenRouterAuth.CALLBACK_HOST))
        openBrowser(auth.authorizeUrl(attempt))
        cb.await(timeoutMs, { auth.accepts(it, attempt) }) { params ->
            val r = try {
                Result.success(withTimeout(finishTimeoutMs) { auth.exchange(auth.readCallback(params, attempt), attempt) })
            } catch (e: TimeoutCancellationException) {
                Result.failure(AccountSignInException(AccountSignInFailure.Network, "timeout", e))
            } catch (e: CancellationException) {
                throw e
            } catch (e: AccountSignInException) {
                Result.failure(e)
            } catch (e: Exception) {
                Result.failure(AccountSignInException(AccountSignInFailure.Network, cause = e))
            }
            outcome = r
            page(r.exceptionOrNull() as AccountSignInException?)
        } ?: throw AccountSignInException(AccountSignInFailure.TimedOut)
    }
    return outcome!!.getOrThrow()
}
