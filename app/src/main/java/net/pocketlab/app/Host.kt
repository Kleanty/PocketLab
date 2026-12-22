package net.pocketlab.app

import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
import fi.iki.elonen.NanoHTTPD
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Son N satırı tutan, iş parçacığı güvenli günlük tamponu. */
class LogBuffer(private val cap: Int = 300) {
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized fun add(msg: String) {
        if (lines.size >= cap) lines.removeFirst()
        lines.addLast("${fmt.format(Date())}  $msg")
    }

    @Synchronized fun snapshot(): List<String> = lines.toList()
}

private const val MAX_QUICK_FAILS = 8

/** Bir servisin süreç gözetmeni: başlatır, ölürse üstel bekleme ile yeniden başlatır, kaynak kullanımını ölçer. */
class Runner(private val ctx: Context, val def: ServiceDef) {
    val log = LogBuffer()
    @Volatile var wanted = false; private set
    @Volatile var pid = -1; private set
    @Volatile var startedAt = 0L; private set
    @Volatile var lastExit = ""; private set
    @Volatile var starts = 0; private set
    @Volatile var rssMb = 0L; private set
    @Volatile var cpuPct = 0.0; private set
    /** Gerçek sağlık: süreç yaşıyor VE servis kendi portunda bağlantı kabul ediyor (sabit süre beklenmez). */
    @Volatile var healthy = false; private set
    /** Art arda hızlı çöküşler eşiği aştı: gözetmen vazgeçti (sonsuz yeniden başlatma döngüsü yok). */
    @Volatile var gaveUp = false; private set

    /** stopped | starting | running | failed */
    val state: String get() = when {
        gaveUp -> "failed"
        !running && wanted && lastExit.isNotEmpty() && starts > 0 -> "failed"
        !running -> "stopped"
        healthy -> "running"
        else -> "starting"
    }

    @Volatile private var proc: Process? = null
    private var thread: Thread? = null
    private var lastTicks = 0L
    private var lastSampleMs = 0L

    val running: Boolean get() = proc?.isAlive == true

    @Synchronized fun start() {
        if (wanted) return
        wanted = true
        gaveUp = false
        thread = Thread({ loop() }, "svc-${def.id}").also { it.isDaemon = true; it.start() }
    }

    @Synchronized fun stop() {
        wanted = false
        val p = proc
        p?.destroy()
        Thread {
            try {
                if (p != null && !p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS)) p.destroyForcibly()
            } catch (_: Exception) {}
        }.start()
        thread?.interrupt()
    }

    private fun loop() {
        var backoff = 2_000L
        var quickFails = 0
        while (wanted) {
            val t0 = System.currentTimeMillis()
            try {
                launch()
            } catch (e: InterruptedException) {
                break
            } catch (e: Exception) {
                log.add("başlatma hatası: ${e.javaClass.simpleName}: ${e.message}")
                lastExit = "hata: ${e.javaClass.simpleName}"
            }
            if (!wanted) break
            val quick = System.currentTimeMillis() - t0 < 15_000
            quickFails = if (quick) quickFails + 1 else 0
            if (quickFails >= MAX_QUICK_FAILS) {
                log.add("HATA: $quickFails ardışık hızlı çöküş; yeniden başlatma durduruldu. Günlüğe bak, sonra elle başlat")
                gaveUp = true
                wanted = false
                break
            }
            backoff = if (quick) minOf(backoff * 2, 60_000L) else 2_000L
            log.add("${backoff / 1000} sn sonra yeniden başlatılacak")
            try { Thread.sleep(backoff) } catch (_: InterruptedException) { break }
        }
        pid = -1
    }

    private fun launch() {
        val bin = Catalog.bin(ctx, def)
        if (!bin.exists()) {
            log.add("HATA: ikili APK içinde yok (${def.lib}); bu mimari için derlenmemiş olabilir")
            lastExit = "ikili yok"
            wanted = false
            return
        }
        killStale(bin.name)
        Catalog.prepare(ctx, def)
        val pb = ProcessBuilder(listOf(bin.absolutePath) + Catalog.args(ctx, def))
            .directory(Catalog.dataDir(ctx, def))
            .redirectErrorStream(true)
        pb.environment().putAll(Catalog.env(ctx, def))
        val p = pb.start()
        proc = p
        pid = pidOf(p)
        startedAt = System.currentTimeMillis()
        starts++
        Store.setSavedPid(ctx, def.id, pid)
        lastTicks = 0; lastSampleMs = 0
        log.add("başladı (pid $pid)")
        healthy = false
        Thread { probe(p) }.also { it.isDaemon = true; it.start() }
        val reader = Thread {
            try { p.inputStream.bufferedReader().forEachLine { log.add(it.take(300)) } } catch (_: Exception) {}
        }.also { it.isDaemon = true; it.start() }
        val code = p.waitFor()
        reader.join(500)
        lastExit = if (code > 128) "sinyal ${code - 128}" else "kod $code"
        log.add("bitti ($lastExit)")
        proc = null
        pid = -1
        healthy = false
        rssMb = 0; cpuPct = 0.0
    }

    /** Süreç yaşadığı sürece portu yoklar; ilk başarılı bağlantıda healthy olur, 45 sn'de olmazsa uyarı yazar. */
    private fun probe(p: Process) {
        val t0 = System.currentTimeMillis()
        var warned = false
        while (p.isAlive) {
            try {
                java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", def.port), 500) }
                if (p.isAlive) { healthy = true; log.add("hazır (:${def.port}, ${(System.currentTimeMillis() - t0) / 1000} sn)") }
                watchdog(p)
                return
            } catch (_: Exception) {}
            if (!warned && System.currentTimeMillis() - t0 > 45_000) { warned = true; log.add("uyarı: 45 sn sonra port ${def.port} hâlâ yanıt vermiyor") }
            try { Thread.sleep(500) } catch (_: InterruptedException) { return }
        }
    }

    /** Hazır olduktan sonra portu periyodik yoklar; üst üste 3 başarısızlıkta donmuş süreci öldürür, gözetmen yeniden başlatır. */
    private fun watchdog(p: Process) {
        var fails = 0
        while (p.isAlive && wanted) {
            try { Thread.sleep(15_000) } catch (_: InterruptedException) { return }
            if (!p.isAlive) return
            try {
                java.net.Socket().use { it.connect(java.net.InetSocketAddress("127.0.0.1", def.port), 2_000) }
                if (fails > 0) { log.add("port yeniden yanıt verdi"); }
                fails = 0
                healthy = true
            } catch (_: Exception) {
                fails++
                healthy = false
                log.add("uyarı: port ${def.port} yanıt vermedi ($fails/3)")
                if (fails >= 3) { log.add("servis yanıt vermiyor; yeniden başlatılıyor"); p.destroy(); return }
            }
        }
    }

    /** Process.pid() derleme API'sinde görünmüyor; yansıma ile dene, olmazsa eski "pid" alanına düş. */
    private fun pidOf(p: Process): Int {
        try {
            val v = p.javaClass.getMethod("pid").invoke(p)
            if (v is Number) return v.toInt()
        } catch (_: Exception) {}
        return try {
            p.javaClass.getDeclaredField("pid").apply { isAccessible = true }.getInt(p)
        } catch (_: Exception) { -1 }
    }

    /** Uygulama süreci öldüyse çocuk süreç portu tutmaya devam edebilir; eski süreci temizle. */
    private fun killStale(binName: String) {
        val old = Store.savedPid(ctx, def.id)
        if (old <= 0) return
        try {
            val cmd = File("/proc/$old/cmdline").readText()
            if (cmd.contains(binName)) {
                log.add("önceki oturumdan kalan süreç temizleniyor (pid $old)")
                android.os.Process.killProcess(old)
                Thread.sleep(500)
            }
        } catch (_: Exception) {}
        Store.setSavedPid(ctx, def.id, -1)
    }

    /** /proc/<pid>'den bellek ve CPU kullanımını okur. */
    fun sample() {
        val id = pid
        if (id <= 0 || !running) { rssMb = 0; cpuPct = 0.0; return }
        try {
            File("/proc/$id/status").forEachLine {
                if (it.startsWith("VmRSS:")) rssMb = it.filter { c -> c.isDigit() }.toLong() / 1024
            }
            val s = File("/proc/$id/stat").readText()
            val f = s.substring(s.lastIndexOf(')') + 2).split(' ')
            val ticks = f[11].toLong() + f[12].toLong()
            val now = System.currentTimeMillis()
            if (lastSampleMs > 0) {
                val hz = try { Os.sysconf(OsConstants._SC_CLK_TCK).toDouble() } catch (_: Exception) { 100.0 }
                val secs = (now - lastSampleMs) / 1000.0
                cpuPct = if (secs > 0) ((ticks - lastTicks) / hz) / secs * 100.0 else 0.0
            }
            lastTicks = ticks; lastSampleMs = now
        } catch (_: Exception) {}
    }
}

/** Uygulama genelinde tek örnek: servis gözetmenleri + panel sunucusu. */
object Host {
    const val PANEL_PORT = 8765
    const val TLS_PORT = 8766
    @Volatile var tlsUp = false
    private var apiTls: Api? = null
    val runners = LinkedHashMap<String, Runner>()
    val events = LogBuffer()
    @Volatile var startedAt = 0L
    @Volatile var panelUp = false
    private var api: Api? = null
    private var appCtx: Context? = null
    fun appContext(): Context = appCtx ?: throw IllegalStateException("Host başlatılmadı")
    private var sampler: Thread? = null

    @Synchronized fun init(ctx: Context) {
        if (api != null) return
        val app = ctx.applicationContext
        appCtx = app
        Catalog.load(app)
        Catalog.all.forEach { runners[it.id] = Runner(app, it) }
        startedAt = System.currentTimeMillis()
        startPanel(app)
        NetWatch.start(app)
        if (Store.isSetup(app)) startEnabled(app)
        Alerts.start(app)
        Updates.start(app)
        sampler = Thread {
            var n = 0
            while (true) {
                try { Thread.sleep(3000) } catch (_: InterruptedException) { break }
                runners.values.forEach { it.sample() }
                if (n++ % 5 == 0) try { History.sample(app) } catch (_: Exception) {}   // 15 sn'de bir
                if (n % 20 == 0) try { BackupSchedule.tick(app) } catch (_: Exception) {}   // dakikada bir
            }
        }.also { it.isDaemon = true; it.start() }
    }

    /** Panel sunucusunu başlatır. "Yalnızca bu telefon" açıksa sadece 127.0.0.1'e bağlanır (LAN'dan hiç görünmez). */
    @Synchronized fun startPanel(ctx: Context) {
        val lan = Store.getBool(ctx, "panel_lan", true)
        try {
            api = Api(ctx, if (lan) null else "127.0.0.1", PANEL_PORT).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
            panelUp = true
            events.add("panel sunucusu :$PANEL_PORT (" + (if (lan) "LAN dahil" else "yalnızca bu telefon") + ")")
        } catch (e: Exception) {
            panelUp = false
            events.add("panel sunucusu başlatılamadı: ${e.message}")
        }
        if (Store.getBool(ctx, "panel_https", false)) {
            try {
                apiTls = Api(ctx, if (lan) null else "127.0.0.1", TLS_PORT, true).also { it.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false) }
                tlsUp = true
                events.add("HTTPS panel :$TLS_PORT (kendinden imzalı sertifika; parmak izi Ayarlar'da)")
            } catch (e: Throwable) {
                tlsUp = false
                events.add("HTTPS panel başlatılamadı: ${e.message}")
            }
        }
    }

    /** Ayar değişince paneli yeniden başlatır; çağıran istek bittikten sonra çalışsın diye ayrı iş parçacığında. */
    fun restartPanelSoon(ctx: Context) {
        Thread {
            try { Thread.sleep(600) } catch (_: InterruptedException) {}
            synchronized(this) {
                try { api?.stop() } catch (_: Exception) {}; api = null; panelUp = false
                try { apiTls?.stop() } catch (_: Exception) {}; apiTls = null; tlsUp = false
            }
            startPanel(ctx)
        }.also { it.isDaemon = true; it.start() }
    }

    fun startEnabled(ctx: Context) {
        runners.values.forEach { if (Store.enabled(ctx, it.def.id)) it.start() }
    }

    fun anyRunning() = runners.values.any { it.running }
    fun runningCount() = runners.values.count { it.running }

    @Synchronized fun shutdown() {
        Alerts.stop()
        NetWatch.stop()
        Updates.stop()
        runners.values.forEach { it.stop() }
        try { api?.stop() } catch (_: Exception) {}
        try { apiTls?.stop() } catch (_: Exception) {}
        api = null; apiTls = null
        panelUp = false; tlsUp = false
        sampler?.interrupt()
        sampler = null
        runners.clear()
    }
}
