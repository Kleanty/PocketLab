package net.pocketlab.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Uyarı motoru: aşırı ısınma (servisleri durdurur, soğuyunca geri başlatır), düşük pil ve çöken servis uyarıları.
 * Uyarılar bildirim olarak gösterilir; isteğe bağlı olarak ntfy konusuna da gönderilir.
 */
object Alerts {
    private const val CHANNEL = "pocketlab-alerts"
    private val recent = ArrayDeque<Pair<Long, String>>()
    private var thread: Thread? = null
    private var notifId = 100

    // Çalışma durumu
    private var overheated = false
    private var pausedByHeat: List<String> = emptyList()
    private var lowSent = false
    private val startHistory = HashMap<String, ArrayDeque<Pair<Long, Int>>>()
    private val crashAlertAt = HashMap<String, Long>()

    fun config(ctx: Context): JSONObject = JSONObject()
        .put("enabled", Store.getBool(ctx, "al_enabled", true))
        .put("tempLimit", Store.getInt(ctx, "al_temp", 45))
        .put("lowBattery", Store.getInt(ctx, "al_low", 15))
        .put("ntfyTopic", Store.getStr(ctx, "al_topic", ""))
        .put("ntfyServer", Store.getStr(ctx, "al_server", "https://ntfy.sh"))

    /** Geçersiz değerleri reddeder; kabul edilenleri kaydeder. Hata metni veya null döner. */
    fun setConfig(ctx: Context, b: JSONObject): String? {
        if (b.has("tempLimit")) {
            val v = b.getInt("tempLimit")
            if (v !in 35..60) return "sıcaklık sınırı 35–60 °C arasında olmalı"
            Store.putInt(ctx, "al_temp", v)
        }
        if (b.has("lowBattery")) {
            val v = b.getInt("lowBattery")
            if (v !in 5..50) return "düşük pil eşiği %5–%50 arasında olmalı"
            Store.putInt(ctx, "al_low", v)
        }
        if (b.has("ntfyTopic")) {
            val v = b.getString("ntfyTopic").trim()
            if (v.isNotEmpty() && !Regex("[A-Za-z0-9_-]{6,64}").matches(v)) return "ntfy konusu 6–64 karakter; harf, rakam, - ve _ içerebilir"
            Store.putStr(ctx, "al_topic", v)
        }
        if (b.has("ntfyServer")) {
            val v = b.getString("ntfyServer").trim().trimEnd('/')
            if (!(v.startsWith("https://") || v.startsWith("http://"))) return "ntfy sunucusu http(s):// ile başlamalı"
            Store.putStr(ctx, "al_server", v)
        }
        if (b.has("enabled")) Store.putBool(ctx, "al_enabled", b.getBoolean("enabled"))
        return null
    }

    @Synchronized fun history(): JSONArray {
        val a = JSONArray()
        recent.reversed().forEach { a.put(JSONObject().put("time", it.first).put("text", it.second)) }
        return a
    }

    fun start(ctx: Context) {
        if (thread != null) return
        val app = ctx.applicationContext
        thread = Thread {
            while (true) {
                try { Thread.sleep(30_000) } catch (_: InterruptedException) { break }
                try { tick(app) } catch (_: Exception) {}
            }
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() { thread?.interrupt(); thread = null }

    private fun tick(ctx: Context) {
        val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return
        val temp = bat.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) / 10.0
        val level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) * 100 / maxOf(1, bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100))
        val status = bat.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        // Isı koruması bildirimden bağımsız olarak, uyarılar kapalı olsa bile çalışır: donanımı korur.
        val limit = Store.getInt(ctx, "al_temp", 45)
        if (temp > 0 && !overheated && temp >= limit) {
            overheated = true
            pausedByHeat = Host.runners.values.filter { it.running }.map { it.def.id }
            pausedByHeat.forEach { Host.runners[it]?.stop() }
            send(ctx, "Telefon çok ısındı (${"%.1f".format(temp)}°C ≥ $limit°C). ${pausedByHeat.size} servis durduruldu.", urgent = true)
        } else if (overheated && temp > 0 && temp <= limit - 5) {
            overheated = false
            pausedByHeat.forEach { Host.runners[it]?.start() }
            send(ctx, "Telefon soğudu (${"%.1f".format(temp)}°C). Servisler yeniden başlatıldı.")
            pausedByHeat = emptyList()
        }

        val low = Store.getInt(ctx, "al_low", 15)
        if (!charging && level in 0..low && !lowSent) {
            lowSent = true
            send(ctx, "Pil düşük: %$level ve şarjda değil. Telefonu prize tak.", urgent = true)
        } else if (lowSent && (charging || level > low + 5)) {
            lowSent = false
        }

        // Çöken servis: 10 dakikada 4 veya daha fazla başlatma
        val now = System.currentTimeMillis()
        Host.runners.values.forEach { r ->
            val h = startHistory.getOrPut(r.def.id) { ArrayDeque() }
            h.addLast(now to r.starts)
            while (h.isNotEmpty() && now - h.first().first > 10 * 60_000) h.removeFirst()
            val delta = r.starts - (h.firstOrNull()?.second ?: r.starts)
            if (delta >= 4 && now - (crashAlertAt[r.def.id] ?: 0L) > 30 * 60_000) {
                crashAlertAt[r.def.id] = now
                send(ctx, "${r.def.name} 10 dakikada $delta kez yeniden başladı; sürekli çöküyor olabilir (son çıkış: ${r.lastExit.ifEmpty { "?" }}).")
            }
        }
    }

    @Synchronized private fun remember(text: String) {
        if (recent.size >= 50) recent.removeFirst()
        recent.addLast(System.currentTimeMillis() to text)
    }

    /** Uyarıyı kaydeder, bildirim gösterir ve (ayarlıysa) ntfy'ye gönderir. */
    fun send(ctx: Context, text: String, urgent: Boolean = false) {
        remember(text)
        Host.events.add("UYARI: $text")
        if (!Store.getBool(ctx, "al_enabled", true)) return
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "PocketLab uyarıları", NotificationManager.IMPORTANCE_HIGH))
            val n = Notification.Builder(ctx, CHANNEL)
                .setContentTitle("PocketLab")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.stat_sys_warning)
                .setAutoCancel(true)
                .build()
            nm.notify(notifId++, n)
        } catch (_: Exception) {}
        val topic = Store.getStr(ctx, "al_topic", "")
        if (topic.isNotEmpty()) {
            val server = Store.getStr(ctx, "al_server", "https://ntfy.sh")
            Thread {
                try {
                    val c = URL("$server/$topic").openConnection() as HttpURLConnection
                    c.requestMethod = "POST"
                    c.connectTimeout = 8000; c.readTimeout = 8000
                    c.doOutput = true
                    c.setRequestProperty("Title", "PocketLab")
                    c.setRequestProperty("Priority", if (urgent) "high" else "default")
                    c.outputStream.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    val code = c.responseCode
                    if (code !in 200..299) Host.events.add("ntfy yanıtı: HTTP $code")
                    c.disconnect()
                } catch (e: Exception) {
                    Host.events.add("ntfy gönderilemedi: ${e.javaClass.simpleName}")
                }
            }.also { it.isDaemon = true }.start()
        }
    }
}
