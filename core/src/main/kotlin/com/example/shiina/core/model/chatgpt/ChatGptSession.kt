package com.example.shiina.core.model.chatgpt

import com.example.shiina.core.model.BearerToken
import com.example.shiina.core.model.oauth.LoopbackCallback
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One ChatGPT account's sign-in: the registration's [clientId], the verified identity ([sub], [email]), and tokens.
 * The whole thing is stored encrypted like an API Key. After sign-out the tokens are cleared ([signedIn] false) while registration and identity stay, and re-sign-in reuses the same client_id.
 */
@Serializable
data class ChatGptSession(
    val clientId: String,
    val sub: String,
    val email: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val idToken: String = "",
    val expiresAtMs: Long = 0,
    val scopes: List<String> = emptyList(),
) {
    val signedIn: Boolean get() = accessToken.isNotEmpty() || refreshToken.isNotEmpty()

    /** The user agreed to call on plan quota. */
    val planUsage: Boolean get() = ChatGptAuth.PLAN_SCOPE in scopes

    fun signedOut() = copy(accessToken = "", refreshToken = "", idToken = "", expiresAtMs = 0)

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        private val JSON = ShiinaJson.lenientKeys

        fun fromJson(text: String?): ChatGptSession? =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/**
 * The access token used for calls: when nearly expired (within [refreshAheadMs]) or rejected ([BearerToken.get]'s fresh), exchange the refresh token for a new set,
 * storing the new refresh and access tokens together ([save]). Only one exchange runs at a time (a refresh token dies on use; concurrent exchanges would knock each other out).
 * A dead refresh token clears tokens and throws [ModelError.SignInExpired] (sign in again); transient network or server errors are thrown as usual with tokens kept.
 */
class ChatGptTokens(
    private val auth: ChatGptAuth,
    private val load: () -> ChatGptSession?,
    /** (before, after): the host CAS-saves only when the stored session
     *  still equals [before], so a sign-out racing a refresh cannot be
     *  resurrected by tokens the user just cleared (IMP-159). */
    private val save: (before: ChatGptSession, after: ChatGptSession) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val refreshAheadMs: Long = 5 * 60_000L,
    /** Shared lock for cross-instance serialization; null uses this instance's own. */
    lock: Mutex? = null,
) : BearerToken {
    private val lock = lock ?: Mutex()
    /** Access tokens the server rejected (401): a fresh get must not hand one back. */
    @Volatile private var rejectedAccess: String = ""
    override val refreshable: Boolean get() = true

    override suspend fun get(fresh: Boolean): String = lock.withLock {
        val s = load()?.takeIf { it.signedIn } ?: throw ModelError.SignInExpired()
        // IMP-159 rejected-token check: the access token currently stored
        // was rejected by the server (401) after we issued it — refresh
        // instead of handing the dead token back. [fresh] is the same
        // signal from the caller's own rejected attempt.
        val rejected = fresh || (rejectedAccess.isNotEmpty() && s.accessToken == rejectedAccess)
        if (!rejected && s.accessToken.isNotEmpty() && now() < s.expiresAtMs - refreshAheadMs) return@withLock s.accessToken
        if (s.refreshToken.isEmpty()) {
            save(s, s.signedOut())
            throw ModelError.SignInExpired()
        }
        when (val r = auth.refresh(s.clientId, s.refreshToken)) {
            is TokenResult.Ok -> {
                val t = r.tokens
                val next = s.copy(
                    accessToken = t.accessToken,
                    refreshToken = t.refreshToken ?: s.refreshToken,
                    idToken = t.idToken ?: s.idToken,
                    expiresAtMs = now() + t.expiresInSec * 1000,
                    scopes = t.scopes.ifEmpty { s.scopes },
                )
                save(s, next)
                rejectedAccess = s.accessToken
                if (!next.planUsage) throw ModelError.ChatGptNotEligible()
                next.accessToken
            }
            is TokenResult.Rejected -> {
                if (r.terminal) {
                    save(s, s.signedOut())
                    throw ModelError.SignInExpired()
                }
                // Client misconfiguration and the like: retrying will not help, but it is not a dead token either, so keep tokens
                throw ModelError.Auth()
            }
            is TokenResult.Failed -> throw r.error
        }
    }

    companion object {
        /** Lock every shared instance serializes on, so one refresh runs at a time process-wide. */
        val SHARED_LOCK = Mutex()
        private val instances = HashMap<String, ChatGptTokens>()

        /** The one shared instance per [key] (IMP-159): a per-build instance would race rotating refresh tokens. */
        fun shared(key: String, make: () -> ChatGptTokens): ChatGptTokens =
            synchronized(instances) { instances.getOrPut(key) { make() } }
    }
}

/**
 * Run one sign-in: start the local callback -> [openBrowser] opens the authorization page -> wait for the callback -> verify -> exchange tokens -> verify the ID token -> check whether plan quota was granted.
 * Only after those post-callback steps finish (within [finishTimeoutMs]) is a result page returned to the browser: [page] receives null on success, otherwise the failure reason.
 * [clientId] is a previous registration's (null the first time; handed out via [onRegistered] after registration and stored before exchanging);
 * [previous] is the last sign-in (used to carry the ID token and email, skipping account picking). Failures throw [SignInException].
 */
suspend fun signInWithChatGpt(
    auth: ChatGptAuth,
    hostId: String,
    clientId: String?,
    previous: ChatGptSession?,
    openBrowser: (String) -> Unit,
    onRegistered: (String) -> Unit,
    page: (SignInException?) -> String,
    timeoutMs: Long = 5 * 60_000L,
    finishTimeoutMs: Long = 20_000L,
    now: () -> Long = System::currentTimeMillis,
): ChatGptSession {
    var outcome: Result<ChatGptSession>? = null
    LoopbackCallback.open().use { cb ->
        val attempt = auth.newAttempt(cb.redirectUri)
        val hint = previous?.takeIf { it.signedIn && it.clientId == clientId }
        openBrowser(auth.authorizeUrl(attempt, clientId, hostId, hint?.idToken, previous?.email?.takeIf { clientId != null }))
        cb.await(timeoutMs, { it["state"] == attempt.state }) { params ->
            val r = finishSignIn(finishTimeoutMs) { completeSignIn(auth, params, attempt, clientId, onRegistered, now) }
            outcome = r
            page(r.exceptionOrNull() as SignInException?)
        } ?: throw SignInException(SignInFailure.TimedOut)
    }
    return outcome!!.getOrThrow()
}

/** The steps after the callback, within [timeoutMs]: a timeout counts as unreachable; other exceptions fold into [SignInException]; cancellation propagates as-is. */
private suspend fun finishSignIn(timeoutMs: Long, block: suspend () -> ChatGptSession): Result<ChatGptSession> = try {
    Result.success(withTimeout(timeoutMs) { block() })
} catch (e: TimeoutCancellationException) {
    Result.failure(SignInException(SignInFailure.Network, "no answer in ${timeoutMs / 1000}s", e))
} catch (e: CancellationException) {
    throw e
} catch (e: SignInException) {
    Result.failure(e)
} catch (e: Exception) {
    Result.failure(SignInException(SignInFailure.Network, e.message.orEmpty(), e))
}

private suspend fun completeSignIn(
    auth: ChatGptAuth,
    params: Map<String, String>,
    attempt: SignInAttempt,
    clientId: String?,
    onRegistered: (String) -> Unit,
    now: () -> Long,
): ChatGptSession {
    val (code, issued) = auth.readCallback(params, attempt, clientId)
    if (issued != clientId) onRegistered(issued)
    val tokens = when (val r = auth.exchange(issued, code, attempt)) {
        is TokenResult.Ok -> r.tokens
        is TokenResult.Rejected -> throw ChatGptAuth.rejected(r)
        is TokenResult.Failed -> throw SignInException(SignInFailure.Network, r.error.message.orEmpty(), r.error)
    }
    val idToken = tokens.idToken ?: throw SignInException(SignInFailure.IdToken, "no id_token")
    val who = auth.verifyIdToken(idToken, issued, attempt.nonce)
    if (ChatGptAuth.PLAN_SCOPE !in tokens.scopes) throw SignInException(SignInFailure.NoPlanScope, "scope", code = "no_plan_scope")
    return ChatGptSession(
        clientId = issued, sub = who.sub, email = who.email,
        accessToken = tokens.accessToken, refreshToken = tokens.refreshToken.orEmpty(), idToken = idToken,
        expiresAtMs = now() + tokens.expiresInSec * 1000, scopes = tokens.scopes,
    )
}
