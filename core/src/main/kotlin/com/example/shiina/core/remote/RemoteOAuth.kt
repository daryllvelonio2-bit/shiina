package com.example.shiina.core.remote

import com.example.shiina.core.ShiinaJson
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** One row in the settings page's "authorized AIs". [host] is the site that gets the grant back; the name is self-reported. */
data class OAuthClientInfo(val id: String, val name: String, val host: String, val approvedAt: Long, val lastUsedAt: Long?)

/**
 * The authorization service web AIs (claude.ai, ChatGPT and the like) use to reach Shiina through the
 * remote gateway: OAuth 2.1 authorization code with PKCE (S256 only) and dynamic client registration,
 * serving both metadata documents the MCP authorization spec asks for. The consent page comes from here
 * and the gateway only passes it through; tokens are issued and checked here too, the gateway stores none.
 *
 * Authorizing asks for the 6-digit code shown on the phone ([code]); a correct one is replaced. [maxFailures]
 * wrong codes in a row lock the page for [lockMs]. An access token issued here belongs to the same owner as
 * the token in "copy config" ([RemoteOwnership.NETWORK]) and can do the same things. Only digests are
 * stored; [issuer] is the gateway or public address, and every authorization path behaves as if it does not
 * exist while it is null.
 */
class RemoteOAuth(
    private val issuer: () -> String?,
    /** The entry this authorization protects (the MCP path); remote does not know the protocol, the caller supplies it. */
    private val resourcePath: String,
    private val load: () -> String? = { null },
    private val save: (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxFailures: Int = 5,
    private val lockMs: Long = 60_000,
) {
    @Serializable
    private data class Client(
        val id: String, val name: String, val redirects: List<String>, val createdAt: Long,
        val approvedAt: Long? = null, val lastUsedAt: Long? = null,
        val accessHash: String? = null, val accessExpires: Long = 0,
        val refreshHash: String? = null, val refreshExpires: Long = 0,
    )
    @Serializable private data class Stored(val clients: List<Client> = emptyList())
    private class Pending(val client: String, val redirect: String, val challenge: String, val expires: Long)

    private val random = SecureRandom()
    private val clientMap = LinkedHashMap<String, Client>()
    private val pending = HashMap<String, Pending>()
    private var failures = 0
    private var lockedUntil = 0L
    private val lastSavedUse = HashMap<String, Long>()

    private val mutableCode = MutableStateFlow(newDigits())

    /** The 6-digit authorization code shown on the phone. */
    val code: StateFlow<String> = mutableCode.asStateFlow()
    private val mutableClients = MutableStateFlow<List<OAuthClientInfo>>(emptyList())

    /** Authorized clients, newest first. */
    val clients: StateFlow<List<OAuthClientInfo>> = mutableClients.asStateFlow()

    init {
        runCatching { load()?.let { json.decodeFromString<Stored>(it) } }.getOrNull()?.clients?.forEach { clientMap[it.id] = it }
        publish()
    }

    /** Show a different authorization code (the settings page's "new code", and after every successful grant). */
    fun newCode() { mutableCode.value = newDigits() }

    @Synchronized fun remove(id: String) { if (clientMap.remove(id) != null) persist() }

    @Synchronized fun revokeAll() {
        clientMap.entries.removeAll { it.value.approvedAt != null }
        pending.clear()
        persist()
    }

    /** On a 401, tell the client where the authorization service is (the MCP spec's resource_metadata). Plain Bearer while unpaired. */
    fun challenge(): String = issuer()?.let { "Bearer resource_metadata=\"$it$RESOURCE_METADATA\"" } ?: "Bearer"

    /** Records the use time when the access token is valid. */
    fun accepts(token: String): Boolean = clientFor(token) != null

    /** Which authorized client this access token is (and records the use time); null when it is not valid. */
    @Synchronized fun clientFor(token: String): ClientRef? {
        if (issuer() == null) return null
        val now = clock()
        val h = hash(token)
        val c = clientMap.values.firstOrNull { it.accessHash != null && RemoteAccess.same(it.accessHash, h) && it.accessExpires > now } ?: return null
        clientMap[c.id] = c.copy(lastUsedAt = now)
        // The use time is written to disk every ten minutes, not on every request.
        if (now - (lastSavedUse[c.id] ?: 0) > 10 * 60_000L) { lastSavedUse[c.id] = now; persist() } else publish()
        return ClientRef(c.id, c.name)
    }

    /** One authorized client: [id] says who it is (which conversation to continue), [name] is the name it registered (e.g. Claude). */
    data class ClientRef(val id: String, val name: String)

    /** Handle the request when it is an authorization path and return the answer; return null for the gate behind it. */
    fun handle(req: HttpRequest): HttpResponse? {
        if (!owns(req.path)) return null
        val base = issuer() ?: return notFound()
        return when (req.path) {
            RESOURCE_METADATA, "$RESOURCE_METADATA$resourcePath" -> get(req) {
                jsonResponse(200, buildJsonObject {
                    put("resource", base + resourcePath)
                    putJsonArray("authorization_servers") { add(JsonPrimitive(base)) }
                    putJsonArray("bearer_methods_supported") { add(JsonPrimitive("header")) }
                })
            }
            SERVER_METADATA -> get(req) { jsonResponse(200, metadata(base)) }
            REGISTER -> post(req) { register(req) }
            AUTHORIZE -> when (req.method) {
                "GET" -> authorizePage(req, base, form(req.query), null)
                "POST" -> authorizeSubmit(req, base)
                else -> methodNotAllowed("GET, POST")
            }
            TOKEN -> post(req) { token(form(req.body.toString(Charsets.UTF_8))) }
            else -> notFound()
        }
    }

    private fun metadata(base: String) = buildJsonObject {
        put("issuer", base)
        put("authorization_endpoint", base + AUTHORIZE)
        put("token_endpoint", base + TOKEN)
        put("registration_endpoint", base + REGISTER)
        putJsonArray("response_types_supported") { add(JsonPrimitive("code")) }
        putJsonArray("grant_types_supported") { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) }
        putJsonArray("code_challenge_methods_supported") { add(JsonPrimitive("S256")) }
        putJsonArray("token_endpoint_auth_methods_supported") { add(JsonPrimitive("none")) }
        put("authorization_response_iss_parameter_supported", true)
    }

    // ---- dynamic registration ----

    private fun register(req: HttpRequest): HttpResponse {
        val o = runCatching { json.parseToJsonElement(req.body.toString(Charsets.UTF_8)) as JsonObject }.getOrNull()
            ?: return oauthError(400, "invalid_client_metadata", "Body must be a JSON object")
        val redirects = (o["redirect_uris"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
        if (redirects.isEmpty() || redirects.size > 10 || !redirects.all(::validRedirect))
            return oauthError(400, "invalid_redirect_uri", "redirect_uris must be https URLs or loopback http URLs")
        val name = (o["client_name"] as? JsonPrimitive)?.content?.trim()?.take(80)?.takeIf { it.isNotEmpty() } ?: URI(redirects.first()).host
        val client = Client(token(16), name, redirects, clock())
        synchronized(this) {
            // Unapproved registrations are kept at most [MAX_PENDING] and for 7 days; anyone can register, so they must not grow the store.
            val now = clock()
            clientMap.entries.removeAll { it.value.approvedAt == null && now - it.value.createdAt > 7 * DAY }
            val unapproved = clientMap.values.filter { it.approvedAt == null }.sortedBy { it.createdAt }
            unapproved.take((unapproved.size - MAX_PENDING + 1).coerceAtLeast(0)).forEach { clientMap.remove(it.id) }
            clientMap[client.id] = client
            persist()
        }
        return jsonResponse(201, buildJsonObject {
            put("client_id", client.id)
            put("client_name", client.name)
            putJsonArray("redirect_uris") { redirects.forEach { add(JsonPrimitive(it)) } }
            putJsonArray("grant_types") { add(JsonPrimitive("authorization_code")); add(JsonPrimitive("refresh_token")) }
            putJsonArray("response_types") { add(JsonPrimitive("code")) }
            put("token_endpoint_auth_method", "none")
            put("client_id_issued_at", client.createdAt / 1000)
        })
    }

    // ---- consent page ----

    /** The parts of an authorization request that were checked. When they do not check out the page shows the error instead: the redirect itself may be fake. */
    private class AuthRequest(val client: Client, val redirect: String, val state: String?, val challenge: String)

    private fun parseAuth(p: Map<String, String>): Pair<AuthRequest?, String?> {
        val client = synchronized(this) { p["client_id"]?.let { clientMap[it] } } ?: return null to "unknown_client"
        val redirect = p["redirect_uri"] ?: client.redirects.singleOrNull() ?: return null to "bad_redirect"
        if (redirect !in client.redirects) return null to "bad_redirect"
        if (p["response_type"] != "code") return null to "bad_request"
        val challenge = p["code_challenge"]?.takeIf { Regex("[A-Za-z0-9_-]{43,128}").matches(it) } ?: return null to "bad_request"
        if (p["code_challenge_method"] != "S256") return null to "bad_request"
        return AuthRequest(client, redirect, p["state"]?.take(1024), challenge) to null
    }

    private fun authorizePage(req: HttpRequest, base: String, p: Map<String, String>, error: String?): HttpResponse {
        val (auth, problemCode) = parseAuth(p)
        if (auth == null) return html(400, page(title(null), "<p class=\"who\">${esc(problem(problemCode))}</p>"))
        val host = URI(auth.redirect).host ?: auth.redirect
        val hidden = listOf("client_id" to auth.client.id, "redirect_uri" to auth.redirect, "response_type" to "code",
            "code_challenge" to auth.challenge, "code_challenge_method" to "S256") + (auth.state?.let { listOf("state" to it) } ?: emptyList())
        val locked = synchronized(this) { lockedUntil > clock() }
        val body = buildString {
            append("<div class=\"brand\">Shiina</div>")
            append("<h1>").append(esc(title(auth.client.name))).append("</h1>")
            append("<p class=\"who\">").append(returnsTo(esc(host))).append("</p>")
            if (error == null) {
                append("<div class=\"card\">")
                ABILITIES.forEach { append("<p>").append(esc(it)).append("</p>") }
                append("</div>")
            }
            append("<form method=\"post\" action=\"").append(AUTHORIZE).append("\">")
            hidden.forEach { (k, v) -> append("<input type=\"hidden\" name=\"").append(k).append("\" value=\"").append(esc(v)).append("\">") }
            append("<label class=\"field").append(if (error != null) " err" else "").append("\"><span>").append(esc(CODE_LABEL)).append("</span>")
            append("<input name=\"code\" inputmode=\"numeric\" autocomplete=\"one-time-code\" maxlength=\"7\" placeholder=\"000000\" autofocus></label>")
            when {
                locked -> append("<p class=\"ferr\">").append(esc(LOCKED)).append("</p>")
                error != null -> append("<p class=\"ferr\">").append(esc(WRONG_CODE)).append("</p>")
            }
            append("<p class=\"help\">").append(esc(CODE_HELP)).append("</p>")
            append("<div class=\"btns\"><button name=\"action\" value=\"deny\" class=\"t\">").append(esc("Deny"))
            append("</button><button name=\"action\" value=\"allow\">").append(esc("Allow")).append("</button></div></form>")
        }
        return html(if (error != null) 400 else 200, page(title(auth.client.name), body))
    }

    private fun authorizeSubmit(req: HttpRequest, base: String): HttpResponse {
        val p = form(req.body.toString(Charsets.UTF_8))
        val (auth, _) = parseAuth(p)
        if (auth == null) return authorizePage(req, base, p, null)
        if (p["action"] != "allow") return redirect(auth, base, "error" to "access_denied")
        val given = p["code"].orEmpty().filter { it.isDigit() }
        val now = clock()
        synchronized(this) {
            if (lockedUntil > now) return authorizePage(req, base, p, "locked")
            if (given.length != 6 || !RemoteAccess.same(given, code.value)) {
                failures++
                if (failures >= maxFailures) { failures = 0; lockedUntil = now + lockMs }
                return authorizePage(req, base, p, "wrong")
            }
            failures = 0
            newCode()
            pending.entries.removeAll { it.value.expires < now }
            val issued = token(32)
            pending[hash(issued)] = Pending(auth.client.id, auth.redirect, auth.challenge, now + CODE_TTL)
            return redirect(auth, base, "code" to issued)
        }
    }

    private fun redirect(auth: AuthRequest, base: String, result: Pair<String, String>): HttpResponse {
        val params = listOfNotNull(result, auth.state?.let { "state" to it }, "iss" to base)
            .joinToString("&") { (k, v) -> "$k=${URLEncoder.encode(v, Charsets.UTF_8)}" }
        val sep = if ('?' in auth.redirect) '&' else '?'
        return HttpResponse(302, ByteArray(0), mapOf("Location" to "${auth.redirect}$sep$params"))
    }

    // ---- tokens ----

    private fun token(p: Map<String, String>): HttpResponse {
        val now = clock()
        val clientId = p["client_id"] ?: return oauthError(400, "invalid_client", "client_id is required")
        synchronized(this) {
            val client = clientMap[clientId] ?: return oauthError(400, "invalid_client", "Unknown client")
            return when (p["grant_type"]) {
                "authorization_code" -> {
                    val issued = p["code"]?.let { pending.remove(hash(it)) }
                    if (issued == null || issued.expires < now || issued.client != clientId)
                        return oauthError(400, "invalid_grant", "Authorization code is invalid or expired")
                    if (p["redirect_uri"] != null && p["redirect_uri"] != issued.redirect)
                        return oauthError(400, "invalid_grant", "redirect_uri does not match")
                    val verifier = p["code_verifier"] ?: return oauthError(400, "invalid_grant", "code_verifier is required")
                    if (!RemoteAccess.same(s256(verifier), issued.challenge)) return oauthError(400, "invalid_grant", "PKCE verification failed")
                    grant(client.copy(approvedAt = client.approvedAt ?: now), now)
                }
                "refresh_token" -> {
                    val given = p["refresh_token"]?.let(::hash)
                    if (given == null || client.refreshHash == null || !RemoteAccess.same(given, client.refreshHash) || client.refreshExpires < now)
                        return oauthError(400, "invalid_grant", "Refresh token is invalid or expired")
                    grant(client, now)
                }
                else -> oauthError(400, "unsupported_grant_type", "Only authorization_code and refresh_token are supported")
            }
        }
    }

    /** Every new token replaces the refresh token with it; the old ones stop working at once. */
    private fun grant(client: Client, now: Long): HttpResponse {
        val access = token(32)
        val refresh = token(32)
        clientMap[client.id] = client.copy(accessHash = hash(access), accessExpires = now + ACCESS_TTL,
            refreshHash = hash(refresh), refreshExpires = now + REFRESH_TTL)
        persist()
        return jsonResponse(200, buildJsonObject {
            put("access_token", access)
            put("token_type", "Bearer")
            put("expires_in", ACCESS_TTL / 1000)
            put("refresh_token", refresh)
        })
    }

    // ---- storage and helpers ----

    private fun persist() {
        publish()
        runCatching { save(json.encodeToString(Stored(clientMap.values.toList()))) }
    }

    private fun publish() {
        mutableClients.value = clientMap.values.filter { it.approvedAt != null }.sortedByDescending { it.approvedAt }
            .map { OAuthClientInfo(it.id, it.name, URI(it.redirects.first()).host ?: "", it.approvedAt!!, it.lastUsedAt) }
    }

    private fun newDigits() = (0 until 6).joinToString("") { random.nextInt(10).toString() }
    private fun token(bytes: Int) = ByteArray(bytes).also(random::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }

    private fun get(req: HttpRequest, ok: () -> HttpResponse) = if (req.method == "GET") ok() else methodNotAllowed("GET")
    private fun post(req: HttpRequest, ok: () -> HttpResponse) = if (req.method == "POST") ok() else methodNotAllowed("POST")
    private fun methodNotAllowed(allow: String) = oauthError(405, "invalid_request", "Method not allowed", mapOf("Allow" to allow))
    private fun notFound() = oauthError(404, "not_found", "No such endpoint")

    /** [host] is already escaped; the <b> markers in the result belong to the page. */
    private fun returnsTo(host: String) = "You'll return to <b>$host</b> afterwards. If you don't recognize this site, choose Deny."

    private fun title(name: String?) = if (name == null) "Can't authorize" else "Allow \u201c$name\u201d to use Shiina on your phone?"

    private fun problem(code: String?) = when (code) {
        "unknown_client" -> "This AI's registration has expired. Go back to the AI and connect again."
        "bad_redirect" -> "The return address doesn't match the registered one. Refused."
        else -> "The authorization request is incomplete. Go back to the AI and connect again."
    }

    private fun page(title: String, body: String) = "<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"utf-8\">" +
        "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><meta name=\"referrer\" content=\"no-referrer\">" +
        "<title>${esc(title)}</title><style>$STYLE</style></head><body><main>$body</main></body></html>"

    companion object {
        const val RESOURCE_METADATA = "/.well-known/oauth-protected-resource"
        const val SERVER_METADATA = "/.well-known/oauth-authorization-server"
        const val REGISTER = "/oauth/register"
        const val AUTHORIZE = "/oauth/authorize"
        const val TOKEN = "/oauth/token"
        private const val DAY = 24 * 3600_000L
        const val ACCESS_TTL = 3600_000L
        const val REFRESH_TTL = 90 * DAY
        private const val CODE_TTL = 5 * 60_000L
        private const val MAX_PENDING = 20
        private val json = ShiinaJson.lenientKeysNoDefaults

        /** What the gateway and the phone only pass through and only answer: these paths. */
        fun owns(path: String) = path.startsWith(RESOURCE_METADATA) || path == SERVER_METADATA || path.startsWith("/oauth/")

        private val ABILITIES = listOf(
            "Hand tasks to Shiina on your phone, answer its questions and get the results",
            "See the tasks it gave Shiina; it can't see your conversations on the phone",
            "Payments and steps that need your confirmation still happen only on the phone",
        )
        private const val CODE_LABEL = "Authorization code"
        private const val CODE_HELP = "Find it in Shiina on your phone: Settings \u203a Computer access \u203a Use from other AIs."
        private const val WRONG_CODE = "That code is wrong. Check the digits currently shown on your phone."
        private const val LOCKED = "Too many wrong codes. Wait a minute and try again."

        private fun validRedirect(u: String): Boolean {
            val uri = runCatching { URI(u) }.getOrNull() ?: return false
            if (uri.fragment != null || uri.host.isNullOrEmpty() || uri.userInfo != null) return false
            return uri.scheme == "https" || (uri.scheme == "http" && uri.host in setOf("localhost", "127.0.0.1", "[::1]", "::1"))
        }

        fun hash(s: String): String = MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

        fun s256(verifier: String): String = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))

        private fun form(s: String): Map<String, String> = s.split('&').filter { it.isNotEmpty() }.mapNotNull { part ->
            val i = part.indexOf('=')
            runCatching {
                val k = URLDecoder.decode(if (i < 0) part else part.substring(0, i), Charsets.UTF_8)
                val v = if (i < 0) "" else URLDecoder.decode(part.substring(i + 1), Charsets.UTF_8)
                k to v
            }.getOrNull()
        }.toMap()

        private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")

        private fun jsonResponse(status: Int, o: JsonObject) = HttpResponse.json(status, o.toString())
        private fun oauthError(status: Int, error: String, description: String, headers: Map<String, String> = emptyMap()) =
            HttpResponse.json(status, buildJsonObject { put("error", error); put("error_description", description) }.toString(), headers)
        private fun html(status: Int, page: String) =
            HttpResponse(status, page.toByteArray(Charsets.UTF_8), mapOf("Content-Type" to "text/html; charset=utf-8"))

        private const val STYLE = "*{box-sizing:border-box;margin:0;padding:0}" +
            "body{font-family:-apple-system,Roboto,'Helvetica Neue',sans-serif;background:#F2F2F5;color:#1C1C1E;line-height:1.5}" +
            "main{max-width:420px;margin:0 auto;padding:40px 22px}" +
            ".brand{font-size:13px;color:#8A8B93;margin-bottom:18px}" +
            "h1{font-size:20px;font-weight:600;line-height:1.4;margin-bottom:6px}" +
            ".who{font-size:13px;color:#8A8B93;margin-bottom:18px}" +
            ".card{background:#fff;border-radius:16px;padding:6px 16px;margin-bottom:16px}" +
            ".card p{font-size:14px;padding:8px 0}.card p+p{border-top:.5px solid rgba(0,0,0,.08)}" +
            ".field{display:block;background:#fff;border-radius:14px;padding:12px 16px;margin-bottom:6px}" +
            ".field span{display:block;font-size:12px;color:#8A8B93;margin-bottom:4px}" +
            ".field input{border:0;outline:0;width:100%;font-size:24px;letter-spacing:8px;font-variant-numeric:tabular-nums;background:transparent;color:inherit}" +
            ".field.err{box-shadow:inset 0 0 0 1.5px #D93636}" +
            ".ferr{font-size:12px;color:#D93636;margin:0 4px 6px}" +
            ".help{font-size:12px;color:#8A8B93;margin:0 4px 18px}" +
            ".btns{display:flex;gap:10px}" +
            "button{flex:1;height:44px;border:0;border-radius:22px;background:#1C1C1E;color:#fff;font-size:15px;font-family:inherit;cursor:pointer}" +
            "button.t{background:#E6E6EA;color:#1C1C1E}" +
            "@media (prefers-color-scheme:dark){body{background:#000;color:#F2F2F5}.card,.field{background:#1C1C1E}" +
            ".card p+p{border-top-color:rgba(255,255,255,.1)}button{background:#F2F2F5;color:#1C1C1E}button.t{background:#2C2C2E;color:#F2F2F5}}"
    }
}