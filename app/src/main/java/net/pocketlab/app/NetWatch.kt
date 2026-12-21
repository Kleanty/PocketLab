package net.pocketlab.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network

/** Ağ değişikliklerini (bağlandı, koptu, adres değişti) PocketLab olay günlüğüne yazar. */
object NetWatch {
    private var cb: ConnectivityManager.NetworkCallback? = null
    private var cm: ConnectivityManager? = null

    @Synchronized fun start(ctx: Context) {
        if (cb != null) return
        val m = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val c = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { Host.events.add("ağ: bağlandı") }
            override fun onLost(network: Network) { Host.events.add("ağ: koptu (servisler çalışmaya devam eder, bağlantı gelince erişilebilir olur)") }
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) { Host.events.add("ağ: adres/DNS bilgisi değişti") }
        }
        try { m.registerDefaultNetworkCallback(c); cb = c; cm = m } catch (e: Exception) { Host.events.add("ağ izleme başlatılamadı: ${e.message}") }
    }

    @Synchronized fun stop() {
        try { cb?.let { cm?.unregisterNetworkCallback(it) } } catch (_: Exception) {}
        cb = null; cm = null
    }
}
