package com.example.shiina.core.model.oauth

import com.example.shiina.core.net.str
import com.example.shiina.core.model.HttpSupport
import com.example.shiina.core.ShiinaJson
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Sign in with GitHub via the OAuth device flow, then call api.github.com.
 *
 * The client identity reuses the GitHub CLI's public OAuth client id
 * (`178c6fc778ccc68e1d6a`, published in cli/cli's internal/authflow — a
 * public client, not a Shiina-registered one). Device flow needs no secret.
 * GitHub may not support this reuse; the UI states it, and nothing happens
 * unless tapped. Endpoints are host-checked to github.com only.
 *
 * Two entry points share [begin]/[finish]:
 * - Settings: [signIn] opens the browser and polls in the background.
 * - Chat: [begin] returns the challenge for the tool to show via ask_user,
 *   then [finish] polls after the user approves on GitHub.
 */
class GithubAuth(
    private val http: OkHttpClient,
    private val clientId: String = CLIENT_ID,
    /** Allowed host for device/token/user endpoints. github.com only by default; replaced with localhost in tests. */
    private val issuerHosts: Set<String> = setOf(HOST),
    /** Allowed hosts for the verification page opened for the user; tests replace with the loopback host. */
    private val verifyHosts: Set<String> = setOf(HOST),
    /** Test seams: device/token/user URLs (defaults are the live GitHub endpoints). */
    private val deviceUrl: String = DEVICE_URL,
    private val tokenUrl: String = TOKEN_URL,
    private val userUrl: String = USER_URL,
    private val now: () -> Long = { System.currentTimeMillis() },
) {
    private val json = ShiinaJson.lenientKeys

    private fun client() = DeviceCodeClient(
        http = http,
        deviceUrl = deviceUrl,
        tokenUrl = tokenUrl,
        clientId = clientId,
        scope = SCOPES,
        allowedHosts = issuerHosts,
    )

    /** Start a device grant without opening anything; the challenge is for the caller to show the user. */
    suspend fun begin(): DeviceGrant = client().start().let { grant ->
        DeviceGrant(grant.challenge.withVerifiedHosts(), grant.deviceCode)
    }

    /** Poll [grant] until tokens arrive, then resolve the signed-in login via GET /user. */
    suspend fun finish(
        grant: DeviceGrant,
        sleep: suspend (Long) -> Unit = ::oauthSleep,
        clock: () -> Long = now,
    ): AccountSession {
        val tokens = awaitDeviceGrant(grant, clock, sleep) { client().poll(it) }
        val login = identity(tokens.accessToken)
        return AccountSession(
            provider = PROVIDER,
            accountId = login.ifBlank { "github" },
            label = login,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken.orEmpty(),
            expiresAtMs = clock() + tokens.expiresInSec * 1000,
            scopes = tokens.scopes,
            apiBase = API_BASE,
            clientId = clientId,
            issuer = ISSUER,
            tokenUrl = tokenUrl,
        )
    }

    /** Settings flow: publish the challenge, open the verification page, then poll to completion. */
    suspend fun signIn(
        openBrowser: (String) -> Unit,
        onChallenge: (DeviceChallenge) -> Unit,
        sleep: suspend (Long) -> Unit = ::oauthSleep,
        clock: () -> Long = now,
    ): AccountSession {
        val grant = begin().also { published ->
            onChallenge(published.challenge)
            openBrowser(published.challenge.verificationUriComplete ?: published.challenge.verificationUri)
        }
        return finish(grant, sleep, clock)
    }

    /** Display identity: the GitHub login from GET /user. Empty when unreadable (display only, never authorization). */
    private suspend fun identity(accessToken: String): String {
        val raw = try {
            HttpSupport.execute(
                http,
                Request.Builder().url(userUrl).header("Accept", "application/vnd.github+json")
                    .header("Authorization", "Bearer $accessToken")
                    .header("X-GitHub-Api-Version", "2022-11-28").get().build(),
            )
        } catch (e: Exception) {
            return ""
        }
        if (raw.status != 200) return ""
        val root = jsonObject(raw.body) ?: return ""
        return root.str("login").orEmpty()
    }

    private fun DeviceChallenge.withVerifiedHosts(): DeviceChallenge {
        val verify = if (OauthUrls.allowed(verificationUri, verifyHosts)) verificationUri else FALLBACK_VERIFY
        if (!OauthUrls.allowed(verify, verifyHosts)) {
            throw AccountSignInException(AccountSignInFailure.BadIssuer, "verify")
        }
        val complete = verificationUriComplete?.takeIf { OauthUrls.allowed(it, verifyHosts) }
        return copy(verificationUri = verify, verificationUriComplete = complete)
    }

    private fun jsonObject(body: String): JsonObject? =
        runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()

    companion object {
        const val PROVIDER = "github"
        const val HOST = "github.com"
        const val ISSUER = "https://github.com"
        /** The GitHub CLI's public OAuth client (cli/cli internal/authflow). Not registered for Shiina; reuse carries risk, see the UI notice. */
        const val CLIENT_ID = "178c6fc778ccc68e1d6a"
        const val DEVICE_URL = "https://github.com/login/device/code"
        const val TOKEN_URL = "https://github.com/login/oauth/access_token"
        const val USER_URL = "https://api.github.com/user"
        const val VERIFY_HOST = "github.com"
        private const val FALLBACK_VERIFY = "https://github.com/login/device"
        /** Minimal scopes for PR/issue/CI/release work (mirrors the documented `gh` minimum, plus workflow). */
        const val SCOPES = "repo workflow read:org"
        const val API_BASE = "https://api.github.com"
    }
}
