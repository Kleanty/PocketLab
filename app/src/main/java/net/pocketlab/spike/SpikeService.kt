package net.pocketlab.spike

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.net.wifi.WifiManager
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Faz 0 deneyi: statik bir ikiliyi (File Browser) ön plan servisinden çalıştırır, öldüyse yeniden başlatır
 * ve her olayı kalıcı bir günlüğe yazar. Amaç: "targetSdk 35'te APK içinden çalışıyor mu ve ne kadar yaşıyor?"
 */
class SpikeService : Service() {

    companion object {
        const val PORT = 8080
        const val ACTION_STOP = "net.pocketlab.spike.STOP"
        private const val CHANNEL = "pocketlab"
        // lib<ad>.so adıyla paketlenen çalıştırılabilir dosya (bkz. scripts/fetch-binaries.sh)
        private const val BIN_NAME = "libfilebrowser.so"

        @Volatile var running = false
        @Volatile var childAlive = false

        fun logFile(ctx: Context) = File(ctx.filesDir, "spike.log")

        fun log(ctx: Context, msg: String) {
            val line = "${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())}  $msg\n"
            try {
                val f = logFile(ctx)
                if (f.length() > 512 * 1024) f.writeText("") // basit döndürme
                f.appendText(line)
            } catch (_: Exception) {}
        }

        fun prefs(ctx: Context) = ctx.getSharedPreferences("spike", Context.MODE_PRIVATE)
    }

    @Volatile private var proc: Process? = null
    @Volatile private var stopping = false
    private var worker: Thread? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown("kullanıcı durdurdu")
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(1, buildNotification("Başlatılıyor…"))
        if (!running) {
            running = true
            stopping = false
            val p = prefs(this)
            // Servis daha önce ölmüş ve sistem yeniden başlatmışsa bunu da say.
            if (p.getLong("sessionStart", 0) == 0L) p.edit().putLong("sessionStart", System.currentTimeMillis()).apply()
            acquireLocks()
            logPreviousExits()
            worker = Thread({ superviseLoop() }, "supervisor").also { it.start() }
        }
        return START_STICKY
    }

    private fun superviseLoop() {
        val bin = File(applicationInfo.nativeLibraryDir, BIN_NAME)
        log(this, "ABI=${Build.SUPPORTED_ABIS.joinToString()} SDK=${Build.VERSION.SDK_INT} model=${Build.MODEL}")
        log(this, "ikili: ${bin.absolutePath} var=${bin.exists()} calistirilabilir=${bin.canExecute()}")
        if (!bin.exists()) {
            log(this, "HATA: ikili APK içinde yok (fetch-binaries.sh çalıştırıldı mı? Bu cihazın ABI'si için dosya var mı?)")
            prefs(this).edit().putString("lastError", "ikili yok").apply()
            running = false
            stopSelf()
            return
        }
        val dataDir = File(filesDir, "fb").apply { mkdirs() }
        val root = File(filesDir, "share").apply { mkdirs() }
        val db = File(dataDir, "filebrowser.db")

        var backoff = 2_000L
        while (!stopping) {
            val started = System.currentTimeMillis()
            try {
                val pb = ProcessBuilder(
                    bin.absolutePath, "-a", "0.0.0.0", "-p", PORT.toString(),
                    "-r", root.absolutePath, "-d", db.absolutePath
                ).directory(dataDir).redirectErrorStream(true)
                val p = pb.start()
                proc = p
                childAlive = true
                prefs(this).edit().putInt("starts", prefs(this).getInt("starts", 0) + 1).apply()
                log(this, "süreç başladı")
                updateNotification("File Browser çalışıyor :$PORT")
                // Çıktıyı günlüğe aktar (ilk satırlar tanı için yeterli)
                Thread {
                    try { p.inputStream.bufferedReader().useLines { it.take(200).forEach { l -> log(this, "fb: $l") } } }
                    catch (_: Exception) {}
                }.start()
                val code = p.waitFor()
                childAlive = false
                log(this, "süreç bitti, çıkış kodu=$code (${if (code > 128) "sinyal ${code - 128}" else "normal"})")
                prefs(this).edit().putString("lastExit", "kod $code @ ${System.currentTimeMillis()}").apply()
            } catch (e: Exception) {
                childAlive = false
                log(this, "başlatma hatası: ${e.javaClass.simpleName}: ${e.message}")
                prefs(this).edit().putString("lastError", "${e.javaClass.simpleName}: ${e.message}").apply()
            }
            if (stopping) break
            // Hızlı çöküş döngüsünde bekleme süresini artır
            backoff = if (System.currentTimeMillis() - started < 15_000) minOf(backoff * 2, 60_000L) else 2_000L
            updateNotification("Yeniden başlatılıyor (${backoff / 1000} sn)…")
            Thread.sleep(backoff)
        }
    }

    /** Android 11+: sistem uygulamamızı neden öldürdüğünü söyler. Faz 0'ın en değerli verisi. */
    private fun logPreviousExits() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(packageName, 0, 5).forEach {
                log(this, "önceki çıkış: ${reasonName(it.reason)} (${it.description}) @ ${java.util.Date(it.timestamp)}")
            }
        } catch (_: Exception) {}
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        else -> "KOD_$r"
    }

    private fun acquireLocks() {
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "pocketlab:spike").apply { setReferenceCounted(false); acquire() }
        val wm = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "pocketlab:spike").apply { setReferenceCounted(false); acquire() }
    }

    private fun shutdown(reason: String) {
        stopping = true
        log(this, "durduruluyor: $reason")
        proc?.destroy()
        try { wakeLock?.release() } catch (_: Exception) {}
        try { wifiLock?.release() } catch (_: Exception) {}
        running = false
        childAlive = false
        prefs(this).edit().putLong("sessionStart", 0).apply()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        log(this, "görev listesinden kaydırıldı (servis sürüyor olmalı)")
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        if (!stopping) log(this, "onDestroy çağrıldı (sistem servisi kapattı)")
        shutdown("onDestroy")
        super.onDestroy()
    }

    private fun buildNotification(text: String): Notification {
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "PocketLab", NotificationManager.IMPORTANCE_LOW))
        }
        val open = android.app.PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            android.app.PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL)
            .setContentTitle("PocketLab Spike")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(1, buildNotification(text))
    }
}

/** Servisin gerçekten HTTP yanıt verip vermediğini yerel adresten dener. */
object Probe {
    fun httpOk(port: Int): Boolean = try {
        val c = URL("http://127.0.0.1:$port/").openConnection() as HttpURLConnection
        c.connectTimeout = 1500; c.readTimeout = 1500
        val code = c.responseCode
        c.disconnect()
        code in 200..399
    } catch (_: Exception) { false }
}
