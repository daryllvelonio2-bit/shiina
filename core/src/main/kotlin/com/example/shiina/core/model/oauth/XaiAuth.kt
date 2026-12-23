package com.example.shiina.core.model.oauth

import com.example.shiina.core.net.str
import com.example.shiina.core.model.HttpSupport
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Sign in with an xAI / Grok subscription, then call xAI's own Responses endpoint directly (`https://api.x.ai/v1/responses`).
 *
 * The client identity reuses the public sign-in entry of xAI's official CLI (a public client_id, not an app xAI registered for Shiina). xAI may not support this use,
 * with a risk of account restriction; the UI states this before sign-in, and nothing happens unless tapped. Discovery-document addresses must be https on host [HOST],
 * and any mismatch is refused without connecting. Refresh tokens go through the same provider's token endpoint.
 */
class XaiAuth(
    private val http: OkHttpClient,
    private val issuer: String = ISSUER,
    private val clientId: String = CLIENT_ID,
    /** Allowed host for token, discovery, and device-code endpoints. auth.x.ai only by default; replaced with localhost in tests. */
    private val issuerHosts: Set<String> = setOf(HOST),
    /** Allowed host for the verification page opened for the user. */
    private val verifyHosts: Set<String> = setOf(HOST, "accounts.x.ai"),
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val json = ShiinaJson.lenientKeys

    /** Read the OIDC discovery document, keeping only host-checked device-code and token endpoints. */
    suspend fun discover(): XaiEndpoints {
        val docUrl = OauthUrls.check(issuer.trimEnd('/') + "/.well-known/openid-configuration", issuerHosts)
        val raw = get(docUrl.toString())
        if (raw.status != 200) throw AccountSignInException(AccountSignInFailure.Network, "http_${raw.status}")
        val root = jsonObject(raw.body) ?: throw AccountSignInException(AccountSignInFailure.BadIssuer, "discovery")
        val found = root.str("issuer")?.trimEnd('/')
        if (found != issuer.trimEnd('/')) throw AccountSignInException(AccountSignInFailure.BadIssuer, "issuer")
        val device = root.str("device_authorization_endpoint")
            ?: throw AccountSignInException(AccountSignInFailure.BadIssuer, "no_device")
        val token = root.str("token_endpoint") ?: throw AccountSignInException(AccountSignInFailure.BadIssuer, "no_token")
        OauthUrls.check(device, issuerHosts)
        OauthUrls.check(token, issuerHosts)
        val userinfo = root.str("userinfo_endpoint")?.takeIf { OauthUrls.allowed(it, issuerHosts) }
        return XaiEndpoints(device, token, userinfo)
    }

    suspend fun signIn(
        openBrowser: (String) -> Unit,
        onChallenge: (DeviceChallenge) -> Unit,
        sleep: suspend (Long) -> Unit = ::oauthSleep,
        clock: () -> Long = now,
    ): AccountSession {
        val endpoints = discover()
        val client = DeviceCodeClient(http, endpoints.deviceUrl, endpoints.tokenUrl, clientId, SCOPES, issuerHosts)
        val grant = client.start().also { published ->
            val challenge = published.challenge.withVerifiedHosts()
            onChallenge(challenge)
            openBrowser(challenge.verificationUriComplete ?: challenge.verificationUri)
        }
        val tokens = awaitDeviceGrant(grant, clock, sleep) { client.poll(it) }
        if (tokens.scopes.isNotEmpty() && tokens.scopes.none { it == SCOPE_CLI || it == SCOPE_API }) {
            throw AccountSignInException(AccountSignInFailure.NoSubscription, "scope")
        }
        val who = identity(endpoints.userinfoUrl, tokens)
        return AccountSession(
            provider = PROVIDER,
            accountId = who.first.ifBlank { "xai" },
            label = who.second,
            accessToken = tokens.accessToken,
            refreshToken = tokens.refreshToken.orEmpty(),
            expiresAtMs = clock() + tokens.expiresInSec * 1000,
            scopes = tokens.scopes,
            apiBase = API_BASE,
            clientId = clientId,
            issuer = issuer.trimEnd('/'),
            tokenUrl = endpoints.tokenUrl,
        )
    }

    /** Exchange the refresh token for a new set. The endpoint follows the issuer recorded at sign-in, and its host must still be allowlisted. */
    suspend fun refresh(session: AccountSession): OauthTokenResult {
        if (session.refreshToken.isEmpty()) return OauthTokenResult.Rejected("no_refresh_token", terminal = true)
        val issuer = session.issuer.ifBlank { this.issuer }.trimEnd('/')
        val tokenUrl = session.tokenUrl.ifBlank { "$issuer/oauth2/token" }
        val url = try {
            OauthUrls.check(tokenUrl, issuerHosts)
        } catch (e: AccountSignInException) {
            return OauthTokenResult.Rejected(e.code ?: "host", terminal = true)
        }
        val form = FormBody.Builder()
            .add("grant_type", "refresh_token")
            .add("refresh_token", session.refreshToken)
            .add("client_id", session.clientId.ifBlank { clientId })
            .build()
        val raw = try {
            HttpSupport.execute(http, Request.Builder().url(url).header("Accept", "application/json").post(form).build())
        } catch (e: CancellationException) {
            throw e
        } catch (e: ModelError) {
            return OauthTokenResult.Failed(e)
        }
        if (raw.status in 500..599) return OauthTokenResult.Failed(ModelError.Server(raw.status))
        val root = jsonObject(raw.body)
        val err = root?.str("error")
        if (raw.status != 200 || err != null || root == null) {
            val code = err ?: "http_${raw.status}"
            return OauthTokenResult.Rejected(code, terminal = code in TERMINAL_REFRESH || raw.status == 401)
        }
        val access = root.str("access_token") ?: return OauthTokenResult.Rejected("no_access_token", terminal = false)
        return OauthTokenResult.Ok(
            OauthTokens(
                accessToken = access,
                refreshToken = root.str("refresh_token"),
                idToken = root.str("id_token"),
                expiresInSec = (root["expires_in"] as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 } ?: 3600,
                scopes = root.str("scope")?.split(' ')?.filter { it.isNotEmpty() }.orEmpty(),
                apiBase = API_BASE,
            ),
        )
    }

    private fun DeviceChallenge.withVerifiedHosts(): DeviceChallenge {
        val verify = if (OauthUrls.allowed(verificationUri, verifyHosts)) verificationUri else FALLBACK_VERIFY
        if (!OauthUrls.allowed(verify, verifyHosts)) throw AccountSignInException(AccountSignInFailure.BadIssuer, "verify")
        val complete = verificationUriComplete?.takeIf { OauthUrls.allowed(it, verifyHosts) }
        return copy(verificationUri = verify, verificationUriComplete = complete)
    }

    /** Display identity: prefer userinfo; on failure fall back to ID-token claims (display only, never authorization). Empty when unreadable. */
    private suspend fun identity(userinfoUrl: String?, tokens: OauthTokens): Pair<String, String> {
        if (userinfoUrl != null) {
            val raw = try {
                HttpSupport.execute(
                    http,
                    Request.Builder().url(userinfoUrl).header("Accept", "application/json")
                        .header("Authorization", "Bearer ${tokens.accessToken}").get().build(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            val root = raw?.takeIf { it.status == 200 }?.let { jsonObject(it.body) }
            if (root != null) {
                val sub = root.str("sub").orEmpty()
                val email = root.str("email") ?: root.str("preferred_username") ?: ""
                if (sub.isNotEmpty() || email.isNotEmpty()) return sub to email
            }
        }
        return idClaims(tokens.idToken)
    }

    private suspend fun get(url: String) = try {
        HttpSupport.execute(http, Request.Builder().url(url).header("Accept", "application/json").get().build())
    } catch (e: CancellationException) {
        throw e
    } catch (e: ModelError) {
        throw AccountSignInException(AccountSignInFailure.Network, "http", e)
    }

    private fun jsonObject(body: String): JsonObject? = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()

    companion object {
        const val PROVIDER = "xai"
        const val HOST = "auth.x.ai"
        const val ISSUER = "https://auth.x.ai"
        /** xAI's official CLI public client. Not registered for Shiina; reuse carries risk, see the UI notice. */
        const val CLIENT_ID = "b1a00492-073a-47ea-816f-4c329264a828"
        const val SCOPE_CLI = "grok-cli:access"
        const val SCOPE_API = "api:access"
        const val SCOPES = "openid profile email offline_access $SCOPE_CLI $SCOPE_API"
        /** Endpoint root for subscription sign-in calls: xAI's own Responses, never translated to another protocol. */
        const val API_BASE = "https://api.x.ai/v1"
        private const val FALLBACK_VERIFY = "https://accounts.x.ai/oauth2/device"

        /** Claims from the ID token's middle segment, empty when undecodable. No signature check: display-email only. */
        fun idClaims(idToken: String?): Pair<String, String> {
            val payload = idToken?.split('.')?.getOrNull(1) ?: return "" to ""
            val bytes = runCatching {
                java.util.Base64.getUrlDecoder().decode(payload.trimEnd('='))
            }.getOrNull() ?: return "" to ""
            val obj = runCatching {
                ShiinaJson.lenientKeys.parseToJsonElement(String(bytes, Charsets.UTF_8)) as? JsonObject
            }.getOrNull() ?: return "" to ""
            val email = obj.str("email") ?: (obj["https://api.x.ai/profile"] as? JsonObject)?.str("email") ?: ""
            return obj.str("sub").orEmpty() to email
        }
    }
}

data class XaiEndpoints(val deviceUrl: String, val tokenUrl: String, val userinfoUrl: String?)

