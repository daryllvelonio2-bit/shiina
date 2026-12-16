package com.example.shiina.core.device.adb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Wireless-debugging port connected to last time (App-private storage). */
interface PortCache {
    fun load(): Int?
    fun save(port: Int)
}

/**
 * Candidates from each source for this connection-port search (the port itself excluded; diagnostic information).
 * When [scanned] is true this machine was scanned: [scanOpen] ports were open, [scanAdb] of them looked like adbd; [manual] is the port the user filled in this time.
 */
data class ConnectCandidates(
    val property: Int,
    val mdns: Int,
    val cache: Int,
    val connected: Boolean,
    val scanned: Boolean = false,
    val scanOpen: Int = 0,
    val scanAdb: Int = 0,
    val manual: Boolean = false,
)

/**
 * Find this device's wireless-debugging connection port and connect. Try in order and stop at the first success: the port connected to last time, the system property (only when readable), every port found by mDNS,
 * scanning this machine ([scan], only when everything before failed), the port the user entered on the guidance page ([manual]).
 * mDNS alone does not suffice: adbd registers its service only once when wireless debugging is turned on, the registration is lost when the mDNS daemon restarts, and some networks block multicast;
 * mDNS may also return already-stale old ports together, so try every one found. A cached port that is stale is refused quickly, hence first.
 * When the user entered a port, do not scan (they were asked to enter one precisely because scanning found nothing); try it directly.
 * A TLS refusal (UNAUTHORIZED, TLS_FAILED) does not necessarily mean a wrong key: on some systems another service takes the first TLS handshake on the same port,
 * refusing every certificate, and only an immediate reconnect lands on adbd. So retry the same port after [tlsRetryDelayMs]; if that still fails, continue with the other candidates;
 * only when every candidate fails and some port refused us this way, report UNAUTHORIZED (re-pairing needed). Even when a port refused us, still scan this machine (skipping tried ones):
 * cache, property and mDNS may have given an old port, with a service answering above it but not accepting the current key, while adbd has moved to another port.
 * Scanning has a time cap; report UNAUTHORIZED only when no other port was found.
 */
class AdbConnectPort(
    private val property: () -> Int?,
    private val finder: AdbServiceFinder,
    private val cache: PortCache,
    private val mdnsTimeoutMs: Long = 3_000,
    /** Report each source's candidate count once when each connection attempt ends (connected or failed). */
    private val report: (ConnectCandidates) -> Unit = {},
    private val scan: LocalPortScan? = null,
    /** The port the user entered this time; null when none. */
    private val manual: () -> Int? = { null },
    /** Reported once each when local scanning starts and ends (the UI shows "Searching on this device..."). */
    private val scanning: (Boolean) -> Unit = {},
    private val localHost: String = LOCALHOST,
    private val tlsRetryDelayMs: Long = 300,
) {
    /** Try candidates in order via [open] and return the first connected result; when none connect, throw UNAUTHORIZED if some port refused us, otherwise throw the last error. */
    suspend fun <T> connect(open: (host: String, port: Int) -> T): T {
        val tried = HashSet<AdbEndpoint>()
        val triedPorts = HashSet<Int>()
        var last: AdbConnectionException? = null
        var rejected: AdbConnectionException? = null
        val manualPort = manual()?.takeIf { it in 1..65535 }
        var scanResult: ScanResult? = null
        fun local(vararg ports: Int?) = ports.filterNotNull().map { AdbEndpoint(localHost, it) }
        val sources: List<suspend () -> List<AdbEndpoint>> = listOf(
            { local(cache.load()) },
            { local(property()) },
            { finder.findPorts(AdbServiceTypes.CONNECT, mdnsTimeoutMs).map { AdbEndpoint(localHost, it) } },
            {
                if (scan == null || manualPort != null) emptyList() else {
                    scanning(true)
                    try {
                        scan.scan(triedPorts).also { scanResult = it }.endpoints
                    } finally {
                        scanning(false)
                    }
                }
            },
            { local(manualPort) },
        )
        val counts = IntArray(sources.size)
        var connected = false
        try {
            for ((i, source) in sources.withIndex()) {
                // Sources that cannot be read (property blocked, mDNS failed to start) count as absent, not as failures
                val endpoints = try {
                    source()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    emptyList()
                }
                counts[i] = endpoints.size
                for (ep in endpoints) {
                    if (ep.port !in 1..65535 || !tried.add(ep)) continue
                    triedPorts += ep.port
                    var retried = false
                    while (true) {
                        try {
                            return open(ep.host, ep.port).also { cache.save(ep.port); connected = true }
                        } catch (e: AdbConnectionException) {
                            // An address-policy failure is not this port being temporarily unavailable: do not continue on another port, still less auto-retry later.
                            if (e.reason == AdbConnectionException.Reason.NOT_LOCAL) throw e
                            val tls = e.reason == AdbConnectionException.Reason.UNAUTHORIZED ||
                                e.reason == AdbConnectionException.Reason.TLS_FAILED
                            if (tls && !retried) {
                                retried = true
                                delay(tlsRetryDelayMs)
                                continue
                            }
                            if (e.reason == AdbConnectionException.Reason.UNAUTHORIZED) rejected = e
                            last = e
                            break
                        }
                    }
                }
            }
            throw rejected ?: last ?: AdbConnectionException(AdbConnectionException.Reason.CONNECT_FAILED, "no wireless debugging port found")
        } finally {
            val s = scanResult
            report(
                ConnectCandidates(
                    property = counts[1], mdns = counts[2], cache = counts[0], connected = connected,
                    scanned = s != null, scanOpen = s?.open ?: 0, scanAdb = s?.adb ?: 0, manual = manualPort != null,
                ),
            )
        }
    }

    companion object {
        const val LOCALHOST = "127.0.0.1"
        /** Local port opened by `adb tcpip` (the one the USB start command uses). */
        const val TCPIP_PORT = 5555
    }
}
