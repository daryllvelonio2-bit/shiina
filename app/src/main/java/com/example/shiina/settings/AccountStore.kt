package com.example.shiina.settings

import android.content.Context
import com.example.shiina.core.model.chatgpt.ChatGptAuth
import com.example.shiina.core.model.chatgpt.ChatGptSession
import com.example.shiina.core.model.chatgpt.signInWithChatGpt
import com.example.shiina.core.model.oauth.AccountSession
import com.example.shiina.core.model.oauth.DeviceChallenge
import com.example.shiina.core.model.oauth.GithubAuth
import com.example.shiina.core.model.oauth.OpenRouterAuth
import com.example.shiina.core.model.oauth.XaiAuth
import com.example.shiina.core.model.oauth.signInWithOpenRouter
import com.example.shiina.core.secure.SecretEnvelope
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject

/**
 * One persisted subscription-account sign-in (P37): ChatGPT, xAI, or an
 * OpenRouter key obtained through the account flow.
 *
 * Tokens are secrets, so the on-device document seals `accessToken` /
 * `refreshToken` / `idToken` with the AndroidKeyStore key
 * [DEFAULT_KEY_ALIAS] via [SecretEnvelope] (`accessSealed` / `refreshSealed`
 * / `idSealed`), exactly like [ProviderStore]'s keys and
 * [SettingsPrefs]' sealed fields. The no-cipher JSON helpers keep the legacy
 * plaintext shape for JVM tests only; the [AccountStore] object always seals
 * and fails closed (a seal failure writes nothing).
 *
 * One account per [provider] id ("chatgpt" / "xai" / "openrouter"); signing
 * out clears the tokens and keeps the label, mirroring the core sessions.
 */
data class StoredAccountSession(
    val provider: String,
    val accountId: String = "",
    val label: String = "",
    val clientId: String = "",
    val issuer: String = "",
    val tokenUrl: String = "",
    val apiBase: String = "",
    val scopes: List<String> = emptyList(),
    val expiresAtMs: Long = 0,
    val accessToken: String = "",
    val refreshToken: String = "",
    val idToken: String = "",
) {
    val signedIn: Boolean get() = accessToken.isNotEmpty() || refreshToken.isNotEmpty()

    fun signedOut() = copy(accessToken = "", refreshToken = "", idToken = "", expiresAtMs = 0)

    /** The core xAI-shaped session this record refreshes through. */
    fun toCoreAccountSession(): AccountSession = AccountSession(
        provider = provider,
        accountId = accountId,
        label = label,
        accessToken = accessToken,
        refreshToken = refreshToken,
        expiresAtMs = expiresAtMs,
        scopes = scopes,
        apiBase = apiBase,
        clientId = clientId,
        issuer = issuer,
        tokenUrl = tokenUrl,
    )

    /** The core ChatGPT session this record refreshes through. */
    fun toChatGptSession(): ChatGptSession = ChatGptSession(
        clientId = clientId,
        sub = accountId,
        email = label,
        accessToken = accessToken,
        refreshToken = refreshToken,
        idToken = idToken,
        expiresAtMs = expiresAtMs,
        scopes = scopes,
    )

    companion object {
        fun fromCore(session: AccountSession): StoredAccountSession = StoredAccountSession(
            provider = session.provider,
            accountId = session.accountId,
            label = session.label,
            clientId = session.clientId,
            issuer = session.issuer,
            tokenUrl = session.tokenUrl,
            apiBase = session.apiBase,
            scopes = session.scopes,
            expiresAtMs = session.expiresAtMs,
            accessToken = session.accessToken,
            refreshToken = session.refreshToken,
        )

        fun fromChatGpt(session: ChatGptSession): StoredAccountSession = StoredAccountSession(
            provider = PROVIDER_CHATGPT,
            accountId = session.sub,
            label = session.email,
            clientId = session.clientId,
            scopes = session.scopes,
            expiresAtMs = session.expiresAtMs,
            accessToken = session.accessToken,
            refreshToken = session.refreshToken,
            idToken = session.idToken,
        )

        /** An OpenRouter API key obtained via [signInWithOpenRouter]; it is used like any API key. */
        fun openRouterKey(apiKey: String): StoredAccountSession = StoredAccountSession(
            provider = PROVIDER_OPENROUTER,
            accountId = "openrouter",
            label = "OpenRouter",
            apiBase = OpenRouterAuth.API_BASE,
            accessToken = apiKey.trim(),
        )
    }
}

const val PROVIDER_CHATGPT: String = "chatgpt"
const val PROVIDER_XAI: String = "xai"
const val PROVIDER_OPENROUTER: String = "openrouter"
const val PROVIDER_GITHUB: String = "github"

/** Serializes accounts; with [cipher] tokens are written only as `*Sealed` values. Pure. */
fun accountsToJson(accounts: List<StoredAccountSession>, cipher: KeyCipher? = null): String {
    val arr = JSONArray()
    for (a in accounts) {
        val o = JSONObject()
            .put("provider", a.provider)
            .put("accountId", a.accountId)
            .put("label", a.label)
            .put("clientId", a.clientId)
            .put("issuer", a.issuer)
            .put("tokenUrl", a.tokenUrl)
            .put("apiBase", a.apiBase)
            .put("scopes", JSONArray(a.scopes))
            .put("expiresAtMs", a.expiresAtMs)
        if (cipher == null) {
            o.put("accessToken", a.accessToken).put("refreshToken", a.refreshToken).put("idToken", a.idToken)
        } else {
            o.put("accessSealed", a.accessToken.takeIf { it.isNotBlank() }?.let { SecretEnvelope.sealText(cipher, it) } ?: "")
            o.put("refreshSealed", a.refreshToken.takeIf { it.isNotBlank() }?.let { SecretEnvelope.sealText(cipher, it) } ?: "")
            o.put("idSealed", a.idToken.takeIf { it.isNotBlank() }?.let { SecretEnvelope.sealText(cipher, it) } ?: "")
        }
        arr.put(o)
    }
    return arr.toString()
}

/**
 * Parses accounts defensively. With [cipher], `*Sealed` fields win and open
 * via [SecretEnvelope] (a value that does not open reads empty, never as
 * plaintext); plaintext token fields are read only as the migration source.
 * Without [cipher] the plaintext shape is read (JVM tests / export). Pure.
 */
fun accountsFromJson(raw: String?, cipher: KeyCipher? = null): List<StoredAccountSession> {
    if (raw.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        buildList {
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val provider = o.optString("provider").trim()
                if (provider.isEmpty()) continue
                fun token(sealedKey: String, legacyKey: String): String = when {
                    cipher == null -> o.optString(legacyKey)
                    o.has(sealedKey) ->
                        runCatching { SecretEnvelope.openText(cipher, o.optString(sealedKey)) }.getOrNull().orEmpty()
                    else -> o.optString(legacyKey) // legacy plaintext, read once for migration
                }
                val scopesArr = o.optJSONArray("scopes")
                val scopes = mutableListOf<String>()
                if (scopesArr != null) for (j in 0 until scopesArr.length()) scopes += scopesArr.optString(j)
                add(
                    StoredAccountSession(
                        provider = provider,
                        accountId = o.optString("accountId"),
                        label = o.optString("label"),
                        clientId = o.optString("clientId"),
                        issuer = o.optString("issuer"),
                        tokenUrl = o.optString("tokenUrl"),
                        apiBase = o.optString("apiBase"),
                        scopes = scopes,
                        expiresAtMs = o.optLong("expiresAtMs", 0L),
                        accessToken = token("accessSealed", "accessToken"),
                        refreshToken = token("refreshSealed", "refreshToken"),
                        idToken = token("idSealed", "idToken"),
                    )
                )
            }
        }
    }.getOrDefault(emptyList()).distinctBy { it.provider }
}

/**
 * Persisted subscription accounts in SharedPreferences (sealed tokens, see
 * [StoredAccountSession]) plus the real core sign-in flows behind them:
 * xAI device-code ([XaiAuth.signIn]), ChatGPT loopback PKCE
 * ([signInWithChatGpt]) and OpenRouter loopback PKCE
 * ([signInWithOpenRouter]). Each helper saves the obtained session before
 * returning it; failures throw the core exception and save nothing.
 */
object AccountStore {
    private const val PREFS = "shiina_accounts"
    private const val KEY_ACCOUNTS = "accounts_json"
    private const val KEY_CHATGPT_HOST_ID = "chatgpt_host_id"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun cipher(): KeyCipher = KeystoreKeyCipher(DEFAULT_KEY_ALIAS)

    fun load(context: Context): List<StoredAccountSession> {
        val raw = prefs(context).getString(KEY_ACCOUNTS, null) ?: return emptyList()
        val accounts = runCatching { accountsFromJson(raw, cipher()) }.getOrDefault(emptyList())
        val hasLegacy = runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).any { i ->
                val o = arr.optJSONObject(i)
                o != null && (o.has("accessToken") || o.has("refreshToken") || o.has("idToken"))
            }
        }.getOrDefault(false)
        if (hasLegacy) writeDocument(context, accounts)
        return accounts
    }

    fun loadByProvider(context: Context, provider: String): StoredAccountSession? =
        load(context).firstOrNull { it.provider == provider }

    /** Upserts [session] by provider. Returns false — writing nothing — when sealing fails. */
    fun save(context: Context, session: StoredAccountSession): Boolean {
        if (session.provider.isBlank()) return false
        val next = load(context).filterNot { it.provider == session.provider } + session
        return writeDocument(context, next)
    }

    /**
     * IMP-159 compare-and-save for token refreshes: persist [after] only
     * when the stored session still equals [before] (the session the
     * refresh started from). A sign-out (or a newer sign-in) in between
     * makes the stored record differ, so the stale refresh is dropped
     * instead of resurrecting tokens the user just cleared.
     */
    fun saveRefreshed(
        context: Context,
        provider: String,
        before: StoredAccountSession,
        after: StoredAccountSession,
    ): Boolean {
        val current = loadByProvider(context, provider) ?: return false
        if (current != before) return false
        return save(context, after)
    }

    /** Clears the tokens for [provider] (the label/account id stay for display). */
    fun signOut(context: Context, provider: String): Boolean {
        val current = load(context)
        val next = current.map { if (it.provider == provider) it.signedOut() else it }
        if (next == current) return false
        return writeDocument(context, next)
    }

    private fun writeDocument(context: Context, accounts: List<StoredAccountSession>): Boolean {
        val sealed = runCatching { accountsToJson(accounts, cipher()) }.getOrNull() ?: return false
        prefs(context).edit().putString(KEY_ACCOUNTS, sealed).apply()
        return true
    }

    /** This device's stable ChatGPT host id, generated once and kept for every sign-in. */
    fun chatGptHostId(context: Context): String {
        val existing = prefs(context).getString(KEY_CHATGPT_HOST_ID, null)?.takeIf { it.isNotBlank() }
        if (existing != null) return existing
        val generated = ChatGptAuth.newHostId()
        prefs(context).edit().putString(KEY_CHATGPT_HOST_ID, generated).apply()
        return generated
    }

    /**
     * xAI device-code sign-in: [onChallenge] publishes the user code and
     * verification page for the UI to show; [openBrowser] opens that page.
     * The session is persisted (sealed) before this returns.
     */
    suspend fun signInXai(
        context: Context,
        http: OkHttpClient,
        openBrowser: (String) -> Unit,
        onChallenge: (DeviceChallenge) -> Unit,
    ): StoredAccountSession {
        val session = XaiAuth(http).signIn(openBrowser, onChallenge)
        return StoredAccountSession.fromCore(session).also { save(context, it) }
    }

    /**
     * ChatGPT loopback sign-in. The client id issued on first registration is
     * persisted as soon as the callback issues it, before the token exchange.
     */
    suspend fun signInChatGpt(
        context: Context,
        http: OkHttpClient,
        openBrowser: (String) -> Unit,
        page: (String?) -> String = { error ->
            if (error == null) "Shiina sign-in complete — return to the app."
            else "Shiina sign-in did not finish ($error). Return to the app and try again."
        },
    ): StoredAccountSession {
        val auth = ChatGptAuth(http)
        val previous = loadByProvider(context, PROVIDER_CHATGPT)?.toChatGptSession()
        val session = signInWithChatGpt(
            auth = auth,
            hostId = chatGptHostId(context),
            clientId = previous?.clientId,
            previous = previous,
            openBrowser = openBrowser,
            onRegistered = { issued ->
                save(context, StoredAccountSession(provider = PROVIDER_CHATGPT, clientId = issued))
            },
            page = { error -> page(error?.reason?.name) },
        )
        return StoredAccountSession.fromChatGpt(session).also { save(context, it) }
    }

    /** OpenRouter loopback sign-in; the obtained API key is stored as the account's access token. */
    suspend fun signInOpenRouter(
        context: Context,
        http: OkHttpClient,
        openBrowser: (String) -> Unit,
        page: (String?) -> String = { error ->
            if (error == null) "Shiina sign-in complete — return to the app."
            else "Shiina sign-in did not finish ($error). Return to the app and try again."
        },
    ): StoredAccountSession {
        val key = signInWithOpenRouter(
            auth = OpenRouterAuth(http),
            openBrowser = openBrowser,
            page = { error -> page(error?.reason?.name) },
        )
        return StoredAccountSession.openRouterKey(key).also { save(context, it) }
    }

    /**
     * GitHub device-code sign-in (Settings flow): [onChallenge] publishes
     * the user code and verification page; [openBrowser] opens that page.
     * The session is persisted (sealed) before this returns.
     */
    suspend fun signInGithub(
        context: Context,
        http: OkHttpClient,
        openBrowser: (String) -> Unit,
        onChallenge: (DeviceChallenge) -> Unit,
    ): StoredAccountSession {
        val session = GithubAuth(http).signIn(openBrowser, onChallenge)
        return StoredAccountSession.fromCore(session).also { save(context, it) }
    }

    /**
     * GitHub device-code sign-in (chat flow): begin a grant for the caller
     * to show via ask_user, then [finishGithubLogin] polls after approval.
     * Kept in-memory only until the user approves; the sealed save happens
     * in [finishGithubLogin] so a cancelled chat never stores a half grant.
     */
    suspend fun beginGithubLogin(http: OkHttpClient): com.example.shiina.core.model.oauth.DeviceGrant =
        GithubAuth(http).begin()

    suspend fun finishGithubLogin(
        context: Context,
        http: OkHttpClient,
        grant: com.example.shiina.core.model.oauth.DeviceGrant,
    ): StoredAccountSession {
        val session = GithubAuth(http).finish(grant)
        return StoredAccountSession.fromCore(session).also { save(context, it) }
    }
}
