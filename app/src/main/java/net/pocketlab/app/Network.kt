package net.pocketlab.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.NetworkInterface

/** Ağ durumu: bağlantı türü, IP'ler, ağ geçidi, DNS, internet erişimi ve port tablosu (çakışmalar dahil). */
object Network {
    fun info(ctx: Context): JSONObject {
        val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val lp = net?.let { cm.getLinkProperties(it) }
        val type = when {
            caps == null -> "yok"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobil"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            else -> "diğer"
        }
        val gw = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
        val dns = JSONArray().also { a -> lp?.dnsServers?.forEach { a.put(it.hostAddress) } }
        val ips = JSONArray()
        try {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && !it.isLoopback }.forEach { ni ->
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>().forEach { ips.put(JSONObject().put("iface", ni.name).put("ip", it.hostAddress)) }
            }
        } catch (_: Exception) {}
        return JSONObject()
            .put("type", type)
            .put("internet", caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true)
            .put("metered", cm.isActiveNetworkMetered)
            .put("gateway", gw ?: JSONObject.NULL)
            .put("dns", dns)
            .put("addresses", ips)
            .put("ports", ports())
    }

    /** Panel ve servis portları: kim tutuyor, sağlıklı mı, başka bir uygulama mı kullanıyor. */
    private fun ports(): JSONArray {
        val a = JSONArray()
        a.put(JSONObject().put("port", Host.PANEL_PORT).put("name", "PocketLab paneli").put("state", if (Host.panelUp) "listening" else "down").put("lan", true))
        if (Host.tlsUp) a.put(JSONObject().put("port", Host.TLS_PORT).put("name", "PocketLab paneli (HTTPS)").put("state", "listening").put("lan", true))
        Catalog.all.forEach { d ->
            val r = Host.runners[d.id]
            val state = when {
                r?.running == true -> if (r.healthy) "listening" else "starting"
                busy(d.port) -> "conflict"      // servis kapalı ama port başka bir uygulamada
                else -> "free"
            }
            a.put(JSONObject().put("port", d.port).put("name", d.name).put("service", d.id).put("state", state).put("lan", d.lan))
        }
        return a
    }

    private fun busy(port: Int): Boolean = try { java.net.ServerSocket(port).close(); false } catch (_: Exception) { true }
}
