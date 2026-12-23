package com.example.shiina.core.net

import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import java.io.IOException
import java.lang.ref.WeakReference
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.CopyOnWriteArrayList
import java.net.Authenticator as JavaAuthenticator
import okhttp3.Authenticator as OkAuthenticator

/** Errors that occur while going through a network proxy, reported separately from provider-side errors. */
enum class ProxyFailure {
    /** Could not connect to the proxy, or the proxy did not forward this request. */
    Unreachable,
    /** The proxy requires a username and password, but the ones given were wrong (or none were given). */
    AuthFailed,
}

/**
 * The network proxy used by Shiina's own connections (model calls, model listing, account sign-in token exchange, update downloads, and downloads in the built-in browser).
 * [source] returns the currently stored proxy address each time (empty string means unused); parse results are cached by the raw text, and [changed] is called after the setting changes.
 *
 * - OkHttp clients built via [client] ask [selector] for every request: this machine and LAN addresses ([LocalHosts.bypassesProxy]) go direct, everything else goes through the proxy;
 *   when no proxy is set or the proxy does not apply ([ProxyAddress.forApp] is false), connect directly. Streaming replies are still read segment by segment, without buffering.
 * - HTTP proxy credentials are sent as `Proxy-Authorization` when the proxy asks (and before tunnel setup); if the same request was already rejected with them, do not retry.
 * - SOCKS proxy credentials can only be supplied through the single process-wide [java.net.Authenticator]: the one installed by [installSocksAuth]
 *   only answers challenges addressed to the current SOCKS proxy (host and port both matching), and refuses all others.
 */
class NetProxy(private val source: () -> String) {
    private class Parsed(val raw: String, val address: ProxyAddress?)

    @Volatile private var parsed: Parsed? = null
    private val pools = CopyOnWriteArrayList<WeakReference<okhttp3.ConnectionPool>>()

    /** The proxy Shiina's own connections should use right now; null when unset, malformed, or not applicable. */
    fun current(): ProxyAddress? {
        val raw = runCatching(source).getOrDefault("")
        parsed?.takeIf { it.raw == raw }?.let { return it.address }
        val address = ProxyAddress.parse(raw)?.takeIf { it.forApp }
        parsed = Parsed(raw, address)
        return address
    }

    /** The proxy to use for this host; this machine and LAN addresses go direct (null). */
    fun proxyFor(host: String): ProxyAddress? = current()?.takeUnless { LocalHosts.bypassesProxy(host) }

    val selector: ProxySelector = Selector()

    val authenticator: OkAuthenticator = OkAuthenticator { route, response -> authenticate(route, response) }

    private fun authenticate(route: Route?, response: Response): Request? {
        // Credentials were already sent and still rejected: do not retry; let the caller report "the proxy username or password is wrong"
        if (response.request.header(PROXY_AUTHORIZATION) != null) return null
        val proxy = current() ?: return null
        if (proxy.socks || !proxy.hasCredentials) return null
        if (route != null && route.proxy.type() != Proxy.Type.HTTP) return null
        return response.request.newBuilder().header(PROXY_AUTHORIZATION, Credentials.basic(proxy.user, proxy.password)).build()
    }

    /** Build a client using [builder] that follows this proxy setting; its connection pool clears idle connections when the setting changes. */
    fun client(builder: OkHttpClient.Builder = base().newBuilder()): OkHttpClient =
        builder.proxySelector(selector).proxyAuthenticator(authenticator).build().also { pools += WeakReference(it.connectionPool) }

    /** One process-wide base client: callers derive theirs via [base]`().newBuilder()` so Dispatcher/ConnectionPool threads are shared instead of leaked per construction. */
    fun base(): OkHttpClient = sharedBase

    private val sharedBase: OkHttpClient by lazy { OkHttpClient.Builder().build() }

    /** Setting changed: re-parse, disconnect all idle connections, and connect the next request with the new setting (in-flight requests finish as before). */
    fun changed() {
        parsed = null
        pools.removeAll { it.get() == null }
        pools.forEach { it.get()?.evictAll() }
    }

    /** SOCKS proxy credentials: only answers challenges addressed to the current SOCKS proxy. */
    val socksAuthenticator: JavaAuthenticator = object : JavaAuthenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? =
            socksCredentials(requestingProtocol, requestingHost, requestingPort)
    }

    internal fun socksCredentials(protocol: String?, host: String?, port: Int): PasswordAuthentication? {
        val proxy = current() ?: return null
        if (!proxy.socks || !proxy.hasCredentials) return null
        if (protocol?.startsWith("SOCKS", ignoreCase = true) != true) return null
        if (host == null || !host.removeSurrounding("[", "]").equals(proxy.host, ignoreCase = true) || port != proxy.port) return null
        return PasswordAuthentication(proxy.user, proxy.password.toCharArray())
    }

    /** Install [socksAuthenticator] (the single process-wide one); called once at app startup. */
    fun installSocksAuth() = JavaAuthenticator.setDefault(socksAuthenticator)

    private inner class Selector : ProxySelector() {
        val owner: NetProxy get() = this@NetProxy

        override fun select(uri: URI?): List<Proxy> {
            val host = uri?.host ?: return listOf(Proxy.NO_PROXY)
            return listOf(proxyFor(host)?.javaProxy() ?: Proxy.NO_PROXY)
        }

        override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) = Unit
    }

    companion object {
        private const val PROXY_AUTHORIZATION = "Proxy-Authorization"

        /** The product instance: at app startup, [sharedSource] is wired to the stored setting. */
        @Volatile var sharedSource: () -> String = { "" }
        val shared: NetProxy = NetProxy { sharedSource() }

        /** The instance corresponding to a client built via [client]; null for other clients. */
        fun of(http: OkHttpClient): NetProxy? = (http.proxySelector as? Selector)?.owner

        /** Whether this failure is a proxy problem: [http] used a proxy to reach [url], and the error is in the connect-to-proxy or through-proxy stage. */
        fun failure(http: OkHttpClient, url: HttpUrl, e: IOException): ProxyFailure? {
            of(http)?.proxyFor(url.host) ?: return null
            return classify(e)
        }

        /**
         * Classify a network error that occurred through a proxy: proxy credential rejection is [ProxyFailure.AuthFailed]; failure to connect to the proxy (connection refused, host not found, connect timeout),
         * proxy tunnel setup failure, and SOCKS handshake errors are [ProxyFailure.Unreachable]; things like a connection dropping while reading the reply are not proxy problems (null).
         */
        fun classify(e: IOException): ProxyFailure? {
            val chain = generateSequence(e as Throwable) { it.cause }.take(6).toList()
            val messages = chain.map { it.message.orEmpty() }
            if (messages.any { it.contains("authenticate with proxy", true) || (it.contains("SOCKS", true) && it.contains("auth", true)) }) {
                return ProxyFailure.AuthFailed
            }
            if (messages.any { it.contains("for CONNECT", true) || it.contains("SOCKS", true) }) return ProxyFailure.Unreachable
            val connecting = chain.any {
                it is ConnectException || it is NoRouteToHostException || it is UnknownHostException ||
                    (it is SocketTimeoutException && it.message.orEmpty().contains("connect", true))
            }
            return if (connecting) ProxyFailure.Unreachable else null
        }
    }
}
