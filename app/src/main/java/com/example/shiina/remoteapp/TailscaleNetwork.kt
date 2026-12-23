package com.example.shiina.remoteapp

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The "via Tailscale" child process has to know the current network: from Android 11 on, ordinary apps
 * cannot list interfaces themselves (netlink is denied) and there is no /etc/resolv.conf.
 * This reads the default network's interface, addresses and DNS from the system and builds the JSON the
 * child process understands; when the default network or its addresses change, it hands over a new one.
 */
internal class TailscaleNetwork(context: Context, private val changed: (String) -> Unit) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private var callback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var last: String? = null

    /** The current network (with no network the interface list is empty; the child process still starts and connects later). */
    fun current(): String = describe(connectivity.activeNetwork?.let { connectivity.getLinkProperties(it) })

    @Synchronized fun start() {
        if (callback != null) return
        val observer = object : ConnectivityManager.NetworkCallback() {
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = report(describe(lp))
            override fun onLost(network: Network) = report(describe(null))
        }
        runCatching { connectivity.registerDefaultNetworkCallback(observer); callback = observer }
    }

    private fun report(net: String) {
        if (net == last) return
        last = net
        changed(net)
    }

    @Synchronized fun stop() {
        callback?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        callback = null; last = null
    }

    companion object {
        fun describe(lp: LinkProperties?): String {
            val name = lp?.interfaceName
            val addrs = lp?.linkAddresses.orEmpty().mapNotNull { a -> a.address.hostAddress?.substringBefore('%')?.let { "$it/${a.prefixLength}" } }
            return buildJsonObject {
                put("ifaces", if (name == null) JsonArray(emptyList()) else buildJsonArray {
                    add(buildJsonObject { put("name", name); put("addrs", JsonArray(addrs.map(::JsonPrimitive))) })
                })
                put("default", name.orEmpty())
                put("dns", JsonArray(lp?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.let(::JsonPrimitive) }))
            }.toString()
        }
    }
}
