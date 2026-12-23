package com.example.shiina.core.model.oauth

import com.example.shiina.core.model.BearerToken
import com.example.shiina.core.model.ModelError
import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Why a subscription-account sign-in failed. The UI explains it in plain words from this. Exception text holds only the class and error code, never tokens, authorization codes, or device codes.
 * [NoSubscription] means the account lacks the subscription; [BadIssuer] means the discovered endpoint is not on an allowed host, and no request is sent.
 */
enum class AccountSignInFailure { Denied, Expired, TimedOut, Rejected, NoSubscription, Network, BadIssuer }

/** [code] is the server's error code (not secret). */
class AccountSignInException(
    val reason: AccountSignInFailure,
    val code: String? = null,
    cause: Throwable? = null,
) : Exception(buildString {
    append(reason.name)
    if (!code.isNullOrBlank()) append(": ").append(code)
}, cause)

/** A token set obtained by exchange. Fields a refresh did not give stay null for the caller to fill from the old set. */
data class OauthTokens(
    val accessToken: String,
    val refreshToken: String? = null,
    val idToken: String? = null,
    val expiresInSec: Long = 3600,
    val scopes: List<String> = emptyList(),
    /** The endpoint root obtained; null when not given. */
    val apiBase: String? = null,
)

/** Token-exchange result. On rejection, [terminal] true means this grant is dead and should be cleared for a fresh sign-in. */
sealed interface OauthTokenResult {
    data class Ok(val tokens: OauthTokens) : OauthTokenResult
    data class Rejected(val code: String, val terminal: Boolean) : OauthTokenResult
    data class Failed(val error: ModelError) : OauthTokenResult
}

/**
 * One account sign-in (currently xAI), stored whole and encrypted like an API Key.
 * [accessToken] is the access token for model calls, [refreshToken] exchanges for new ones.
 * After sign-out the tokens are cleared and the account name stays for display.
 */
@Serializable
data class AccountSession(
    val provider: String,
    val accountId: String = "",
    val label: String = "",
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtMs: Long = 0,
    val scopes: List<String> = emptyList(),
    val apiBase: String = "",
    val clientId: String = "",
    val issuer: String = "",
    /** The token endpoint read from the discovery document at sign-in, host-checked; refreshes use it. Absent in old stored sessions, refresh then derives it from the issuer. */
    val tokenUrl: String = "",
) {
    val signedIn: Boolean get() = accessToken.isNotEmpty() || refreshToken.isNotEmpty()

    fun signedOut() = copy(accessToken = "", refreshToken = "", expiresAtMs = 0)

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        private val JSON = ShiinaJson.lenientKeys

        fun fromJson(text: String?): AccountSession? =
            text?.takeIf { it.isNotBlank() }?.let { runCatching { JSON.decodeFromString(serializer(), it) }.getOrNull() }
    }
}

/**
 * The access token used for calls. Near expiry or after a rejection, [refresh] exchanges for new tokens, with only one exchange at a time.
 * Exchanged tokens are [save]d before use; [save] also receives the pre-exchange copy so storage can tell whether the user signed out or in during the exchange (in which case nothing is written back). A dead grant clears tokens and throws [ModelError.SignInExpired]; transient network or server errors are thrown as usual with tokens kept.
 */
class AccountTokens(
    /** Which provider's sign-in (the name shown in the UI), told to the user when sign-in expires. */
    private val account: String,
    private val refresh: suspend (AccountSession) -> OauthTokenResult,
    private val load: () -> AccountSession?,
    private val save: (before: AccountSession, after: AccountSession) -> Unit,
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
        val s = load()?.takeIf { it.signedIn } ?: throw ModelError.SignInExpired(account)
        // IMP-159 rejected-token check: the stored access token was rejected
        // by the server (401) after we issued it — refresh instead of
        // handing the dead token back. [fresh] is the same signal from the
        // caller's own rejected attempt.
        val rejected = fresh || (rejectedAccess.isNotEmpty() && s.accessToken == rejectedAccess)
        if (!rejected && s.accessToken.isNotEmpty() && now() < s.expiresAtMs - refreshAheadMs) return@withLock s.accessToken
        when (val r = refresh(s)) {
            is OauthTokenResult.Ok -> {
                val t = r.tokens
                val next = s.copy(
                    accessToken = t.accessToken,
                    refreshToken = t.refreshToken ?: s.refreshToken,
                    expiresAtMs = now() + t.expiresInSec * 1000,
                    scopes = t.scopes.ifEmpty { s.scopes },
                    apiBase = t.apiBase ?: s.apiBase,
                )
                save(s, next)
                rejectedAccess = s.accessToken
                next.accessToken
            }
            is OauthTokenResult.Rejected -> {
                if (r.terminal) {
                    save(s, s.signedOut())
                    throw ModelError.SignInExpired(account)
                }
                throw ModelError.Auth()
            }
            is OauthTokenResult.Failed -> throw r.error
        }
    }

    companion object {
        /** Lock every shared instance serializes on, so one refresh runs at a time process-wide. */
        val SHARED_LOCK = Mutex()
        private val instances = HashMap<String, AccountTokens>()

        /** The one shared instance per [key] (IMP-159): a per-build instance would race rotating refresh tokens. */
        fun shared(key: String, make: () -> AccountTokens): AccountTokens =
            synchronized(instances) { instances.getOrPut(key) { make() } }
    }
}
