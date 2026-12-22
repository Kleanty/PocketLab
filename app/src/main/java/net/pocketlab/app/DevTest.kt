package net.pocketlab.app

import android.app.ActivityManager
import android.app.NotificationManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.system.Os
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Geliştirici modu "Tam test": cihazı, ağı, güvenliği, yedeği, depolamayı ve her servisi gerçekten çalıştırıp
 * tek bir metin raporu üretir. Rapor IP adresi (son bölüm maskelenir), seri no, parola veya belirteç içermez.
 * Sonuç durumları: PASS (geçti), FAIL (başarısız), WARN (dikkat), INFO (bilgi), SKIP (atlandı).
 */
object DevTest {
    class Item(val section: String, val name: String, val status: String, val detail: String, val ms: Long)

    private val items = ArrayList<Item>()
    @Volatile var state = "idle"        // idle | running | done
        private set
    @Volatile private var step = ""
    @Volatile private var section = ""
    @Volatile private var startedAt = 0L
    @Volatile private var finishedAt = 0L
    @Volatile private var report = ""

    private val pool = Executors.newCachedThreadPool { r -> Thread(r).also { it.isDaemon = true } }

    fun start(ctx: Context): Boolean {
        synchronized(this) {
            if (state == "running") return false
            state = "running"
            synchronized(items) { items.clear() }
            report = ""
            startedAt = System.currentTimeMillis()
            finishedAt = 0
        }
        Thread { runAll(ctx.applicationContext) }.also { it.isDaemon = true; it.name = "devtest"; it.start() }
        return true
    }

    fun statusJson(): JSONObject {
        val snap = synchronized(items) { items.toList() }
        val counts = JSONObject()
        listOf("PASS", "FAIL", "WARN", "INFO", "SKIP").forEach { s -> counts.put(s, snap.count { it.status == s }) }
        val recent = JSONArray()
        snap.takeLast(14).forEach { recent.put("[${it.status}] ${it.section.take(26)}: ${it.name.take(60)}") }
        val end = if (finishedAt > 0) finishedAt else System.currentTimeMillis()
        return JSONObject().put("state", state).put("step", step).put("done", snap.size).put("counts", counts)
            .put("elapsedMs", if (startedAt > 0) end - startedAt else 0).put("recent", recent)
    }

    fun reportText(): String = report

    // ---------- yardımcılar ----------

    private fun now() = System.currentTimeMillis()
    private fun add(name: String, status: String, detail: String, ms: Long = 0) {
        synchronized(items) { items.add(Item(section, name, status, detail.replace('\n', ' ').take(700), ms)) }
    }
    private fun pass(d: String) = "PASS" to d
    private fun fail(d: String) = "FAIL" to d
    private fun warn(d: String) = "WARN" to d
    private fun info(d: String) = "INFO" to d

    private fun check(name: String, block: () -> Pair<String, String>) {
        step = "$section: $name"
        val t0 = now()
        try {
            val (s, d) = block()
            add(name, s, d, now() - t0)
        } catch (e: Throwable) {
            add(name, "FAIL", "istisna: ${e.javaClass.simpleName}: ${(e.message ?: "").take(160)}", now() - t0)
        }
    }

    private fun <T> timed(sec: Long, f: () -> T): T {
        val fu = pool.submit(Callable { f() })
        try { return fu.get(sec, TimeUnit.SECONDS) } catch (e: java.util.concurrent.TimeoutException) { fu.cancel(true); throw java.io.IOException("$sec sn zaman aşımı") }
        catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    }

    private fun readFile(path: String): String? = try { FileInputStream(File(path)).use { String(it.readBytes()).trim() } } catch (_: Throwable) { null }

    private fun sh(cmd: String, sec: Long = 8): String = try {
        val p = ProcessBuilder("/system/bin/sh", "-c", cmd).redirectErrorStream(true).start()
        try { p.outputStream.close() } catch (_: Exception) {}
        val sb = StringBuilder()
        val rd = Thread { try { p.inputStream.bufferedReader().use { r -> val b = CharArray(2048); while (true) { val n = r.read(b); if (n < 0) break; if (sb.length < 4000) sb.append(b, 0, n) } } } catch (_: Exception) {} }
        rd.isDaemon = true; rd.start()
        if (!p.waitFor(sec, TimeUnit.SECONDS)) p.destroyForcibly()
        rd.join(500)
        sb.toString().trim()
    } catch (e: Throwable) { "(çalıştırılamadı: ${e.javaClass.simpleName}: ${(e.message ?: "").take(80)})" }

    private fun maskIp(ip: String): String {
        val parts = ip.split('.')
        return if (parts.size == 4) "${parts[0]}.${parts[1]}.${parts[2]}.x" else ip.substringBefore('%').take(12) + "…"
    }

    private class Resp(val code: Int, val headers: String, val body: String, val ms: Long)

    /** Ham HTTP/1.1 isteği (istemci yol normalleştirmesi olmadan, yol geçişi testleri için). */
    private fun http(host: String, port: Int, method: String, path: String, headers: Map<String, String> = emptyMap(), body: String? = null, timeoutMs: Int = 6000): Resp {
        val t0 = now()
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), timeoutMs)
            s.soTimeout = timeoutMs
            val sb = StringBuilder("$method $path HTTP/1.1\r\nHost: $host:$port\r\nConnection: close\r\n")
            headers.forEach { (k, v) -> sb.append("$k: $v\r\n") }
            val bytes = body?.toByteArray()
            if (bytes != null) sb.append("Content-Length: ${bytes.size}\r\nContent-Type: application/json\r\n")
            sb.append("\r\n")
            val o = s.getOutputStream()
            o.write(sb.toString().toByteArray()); if (bytes != null) o.write(bytes); o.flush()
            val buf = java.io.ByteArrayOutputStream()
            val tmp = ByteArray(4096)
            val ins = s.getInputStream()
            try { while (buf.size() < 65536) { val n = ins.read(tmp); if (n < 0) break; buf.write(tmp, 0, n) } } catch (_: java.net.SocketTimeoutException) {}
            val txt = String(buf.toByteArray(), Charsets.ISO_8859_1)
            val head = txt.substringBefore("\r\n\r\n", txt)
            val code = head.lineSequence().firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: -1
            return Resp(code, head, txt.substringAfter("\r\n\r\n", ""), now() - t0)
        }
    }

    private fun elf(f: File): String = try {
        FileInputStream(f).use { i ->
            val h = ByteArray(20); val n = i.read(h)
            if (n < 20 || h[0].toInt() != 0x7f || h[1] != 'E'.code.toByte()) "ELF değil"
            else {
                val cls = if (h[4].toInt() == 2) "ELF64" else "ELF32"
                val m = (h[18].toInt() and 0xff) or ((h[19].toInt() and 0xff) shl 8)
                val arch = when (m) { 183 -> "aarch64"; 40 -> "arm"; 62 -> "x86_64"; 3 -> "x86"; else -> "makine=$m" }
                "$cls $arch"
            }
        }
    } catch (e: Exception) { "okunamadı" }

    private fun dirSize(f: File): Long = try { if (f.isFile) f.length() else f.walkTopDown().filter { it.isFile }.sumOf { it.length() } } catch (_: Exception) { 0L }

    // ---------- ana akış ----------

    private fun runAll(ctx: Context) {
        var child: Process? = null
        val childStart = now()
        val memStart = memAvail()
        val batStart = batteryTempC(ctx)
        try {
            child = try { ProcessBuilder("/system/bin/sh", "-c", "sleep 3000").start() } catch (_: Throwable) { null }
            val sections: List<Pair<String, (Context) -> Unit>> = listOf(
                "Cihaz" to ::secDevice, "Çalıştırma ortamı" to ::secExec, "İkililer" to ::secBinaries,
                "Ağ" to ::secNetwork, "Depolama" to ::secStorage, "Güvenlik" to ::secSecurity,
                "Yedek" to ::secBackup, "Servisler" to ::secServices
            )
            for ((name, fn) in sections) {
                section = name
                try { fn(ctx) } catch (e: Throwable) { add("bölüm çöktü", "FAIL", "${e.javaClass.simpleName}: ${(e.message ?: "").take(160)}") }
            }
            section = "Dayanıklılık"
            check("alt süreç ömrü") {
                val c = child
                val life = (now() - childStart) / 1000
                if (c == null) info("alt süreç başlatılamadı")
                else if (c.isAlive) pass("uygulamanın başlattığı `sleep` süreci $life sn sonra hâlâ yaşıyor (Android arka plan süreç öldürücüsü bu sürede müdahale etmedi)")
                else warn("alt süreç $life sn içinde öldü; Android 12+ 'phantom process killer' servisleri öldürebilir")
            }
            check("bellek ve kaynak") {
                val rss = readFile("/proc/self/status")?.lineSequence()?.firstOrNull { it.startsWith("VmRSS") }?.filter { it.isDigit() }?.toLongOrNull()?.div(1024)
                val thr = readFile("/proc/self/status")?.lineSequence()?.firstOrNull { it.startsWith("Threads") }?.filter { it.isDigit() }
                val fds = File("/proc/self/fd").list()?.size
                info("uygulama RSS=${rss ?: "?"} MB, iş parçacığı=${thr ?: "?"}, açık dosya=${fds ?: "?"}; boş RAM başta ${memStart} MB → şimdi ${memAvail()} MB")
            }
            check("sıcaklık değişimi") { info("pil sıcaklığı başta ${batStart ?: "?"} °C → şimdi ${batteryTempC(ctx) ?: "?"} °C") }
            check("son süreç çıkış nedenleri") {
                val e = Report.exitReasons(ctx)
                if (e.isEmpty()) info("kayıt yok / Android 11 altı") else info(e.joinToString("; "))
            }
        } catch (e: Throwable) {
            add("test motoru çöktü", "FAIL", "${e.javaClass.simpleName}: ${(e.message ?: "").take(200)}")
        } finally {
            try { child?.destroyForcibly() } catch (_: Throwable) {}
            finishedAt = now()
            report = try { buildReport(ctx) } catch (e: Throwable) { "rapor oluşturulamadı: ${e.message}" }
            try { File(Catalog.shareDir(ctx), "pocketlab-test-raporu.txt").writeText(report) } catch (_: Throwable) {}
            Host.events.add("tam test bitti")
            state = "done"
        }
    }

    private fun memAvail(): Long = readFile("/proc/meminfo")?.lineSequence()?.firstOrNull { it.startsWith("MemAvailable") }?.filter { it.isDigit() }?.toLongOrNull()?.div(1024) ?: -1

    private fun batteryTempC(ctx: Context): String? = try {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val t = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        if (t < 0) null else "%.1f".format(t / 10.0)
    } catch (_: Throwable) { null }

    // ---------- 1. cihaz ----------

    @Suppress("DEPRECATION")
    private fun secDevice(ctx: Context) {
        check("cihaz") { info("${Build.MANUFACTURER} ${Build.MODEL} (kod adı ${Build.DEVICE}, board ${Build.BOARD}, donanım ${Build.HARDWARE})") }
        check("Android") { info("${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), güvenlik yaması ${Build.VERSION.SECURITY_PATCH}, yapı ${Build.DISPLAY}") }
        check("ABI listesi") { info(Build.SUPPORTED_ABIS.joinToString()) }
        check("çekirdek") { val u = Os.uname(); info("${u.sysname} ${u.release} ${u.machine}") }
        check("SELinux") {
            val v = readFile("/sys/fs/selinux/enforce")
            when (v) { "1" -> info("Enforcing"); "0" -> info("Permissive"); else -> info("okunamadı (${sh("getenforce 2>&1").take(40)})") }
        }
        check("RAM") {
            val m = readFile("/proc/meminfo") ?: return@check info("okunamadı")
            fun g(k: String) = m.lineSequence().firstOrNull { it.startsWith(k) }?.filter { c -> c.isDigit() }?.toLongOrNull()?.div(1024) ?: -1
            val total = g("MemTotal")
            val s = "toplam $total MB, kullanılabilir ${g("MemAvailable")} MB, takas ${g("SwapTotal")} MB (boş ${g("SwapFree")})"
            if (total in 0 until 1800) warn(s) else info(s)
        }
        check("işlemci") {
            val ci = readFile("/proc/cpuinfo") ?: ""
            val name = ci.lineSequence().firstOrNull { it.startsWith("Hardware") || it.startsWith("model name") || it.startsWith("Processor") }?.substringAfter(':')?.trim() ?: "?"
            val freqs = (0 until Runtime.getRuntime().availableProcessors()).map { readFile("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq")?.toLongOrNull()?.div(1000) ?: -1 }
            info("$name; ${Runtime.getRuntime().availableProcessors()} çekirdek; azami MHz: ${freqs.joinToString(",")}")
        }
        check("pil") {
            val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (i == null) return@check info("okunamadı")
            val lvl = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1); val sc = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val st = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1); val pl = i.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
            val hl = i.getIntExtra(BatteryManager.EXTRA_HEALTH, -1); val tech = i.getStringExtra(BatteryManager.EXTRA_TECHNOLOGY) ?: "?"
            val volt = i.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
            val stName = mapOf(2 to "şarj oluyor", 3 to "deşarj", 4 to "şarj olmuyor", 5 to "dolu")[st] ?: "kod $st"
            val hlName = mapOf(2 to "iyi", 3 to "aşırı ısınmış", 4 to "ölü", 5 to "aşırı gerilim", 7 to "soğuk")[hl] ?: "kod $hl"
            val s = "%${lvl * 100 / sc} · $stName · fiş ${if (pl == 0) "yok" else "var"} · sağlık $hlName · ${batteryTempC(ctx)} °C · $volt mV · $tech"
            if (hl == 3 || hl == 4) warn(s) else info(s)
        }
        check("termal") {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val ts = if (Build.VERSION.SDK_INT >= 29) mapOf(0 to "yok", 1 to "hafif", 2 to "orta", 3 to "ciddi", 4 to "kritik", 5 to "acil", 6 to "kapanış")[pm.currentThermalStatus] else "API<29"
            val zones = (File("/sys/class/thermal").list() ?: emptyArray()).filter { it.startsWith("thermal_zone") }.sorted().take(10).mapNotNull { z ->
                val t = readFile("/sys/class/thermal/$z/temp")?.toLongOrNull() ?: return@mapNotNull null
                "${readFile("/sys/class/thermal/$z/type") ?: z}=${if (t > 1000) t / 1000 else t}"
            }
            info("durum $ts; bölgeler: ${if (zones.isEmpty()) "okunamadı (SELinux)" else zones.joinToString(", ")}")
        }
        check("depolama alanı") {
            val sf = StatFs(ctx.filesDir.absolutePath)
            val tot = sf.totalBytes / 1048576; val fr = sf.availableBytes / 1048576
            val s = "uygulama verisi bölümü: toplam $tot MB, boş $fr MB"
            if (fr < 1024) warn(s) else info(s)
        }
        check("harici depolama") {
            val dirs = ctx.getExternalFilesDirs(null).filterNotNull()
            val d = dirs.joinToString("; ") { f -> "${if (Environment.isExternalStorageRemovable(f)) "çıkarılabilir" else "dahili"} ${StatFs(f.absolutePath).availableBytes / 1048576} MB boş" }
            val all = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else null
            info("${dirs.size} konum: $d; tüm dosyalara erişim: ${all ?: "API<30"}; durum ${Environment.getExternalStorageState()}")
        }
        check("ekran") {
            val dm = ctx.resources.displayMetrics
            info("${dm.widthPixels}x${dm.heightPixels}, yoğunluk ${dm.densityDpi} dpi, en küçük genişlik ${ctx.resources.configuration.smallestScreenWidthDp} dp")
        }
        check("dil ve saat") { info("${Locale.getDefault()}, ${TimeZone.getDefault().id}") }
        check("güç ve arka plan") {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val bucket = try {
                val b = (ctx.getSystemService(Context.USAGE_STATS_SERVICE) as UsageStatsManager).appStandbyBucket
                mapOf(5 to "exempted", 10 to "active", 20 to "working_set", 30 to "frequent", 40 to "rare", 45 to "restricted", 50 to "never")[b] ?: "kod $b"
            } catch (_: Throwable) { "?" }
            val optOut = pm.isIgnoringBatteryOptimizations(ctx.packageName)
            val restricted = am.isBackgroundRestricted
            val s = "pil muafiyeti ${if (optOut) "var" else "YOK"}, arka plan kısıtı ${if (restricted) "VAR" else "yok"}, tasarruf modu ${pm.isPowerSaveMode}, doze ${pm.isDeviceIdleMode}, bekleme kovası $bucket, düşük RAM cihazı ${am.isLowRamDevice}, bellek sınıfı ${am.memoryClass} MB"
            if (!optOut || restricted) warn(s) else info(s)
        }
        check("bildirim izni") {
            val ok = (ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).areNotificationsEnabled()
            if (ok) pass("açık") else warn("kapalı; ön plan servisi bildirimi görünmeyebilir")
        }
        check("uygulama") {
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            info("${pi.versionName} (kod ${if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()}), hedef API ${ctx.applicationInfo.targetSdkVersion}, uid ${Os.getuid()}, panel ${if (Host.panelUp) "çalışıyor" else "KAPALI"}")
        }
    }

    // ---------- 2. çalıştırma ortamı ----------

    private fun secExec(ctx: Context) {
        check("süreç kısıtları") {
            val st = readFile("/proc/self/status") ?: return@check info("okunamadı")
            fun g(k: String) = st.lineSequence().firstOrNull { it.startsWith(k) }?.substringAfter(':')?.trim() ?: "?"
            info("Seccomp=${g("Seccomp")} (2=filtreli), NoNewPrivs=${g("NoNewPrivs")}, CapEff=${g("CapEff")}")
        }
        check("ptrace / kullanıcı alanı") {
            info("yama ptrace_scope=${readFile("/proc/sys/kernel/yama/ptrace_scope") ?: "yok/okunamadı"}, max_user_namespaces=${readFile("/proc/sys/user/max_user_namespaces") ?: "okunamadı"}, overcommit=${readFile("/proc/sys/vm/overcommit_memory") ?: "?"} (proot uygunluğu için)")
        }
        check("bağlama seçenekleri") {
            val p = ctx.filesDir.canonicalPath
            val l = ctx.applicationInfo.nativeLibraryDir
            val mounts = readFile("/proc/self/mounts")?.lines()?.map { it.split(' ') }?.filter { it.size >= 4 } ?: return@check info("okunamadı")
            fun opts(path: String) = mounts.filter { path == it[1] || path.startsWith(it[1].trimEnd('/') + "/") }.maxByOrNull { it[1].length }?.let { "${it[1]} (${it[2]}) ${it[3].split(',').filter { o -> o in setOf("ro", "rw", "noexec", "nosuid", "nodev") }.joinToString(",")}" } ?: "?"
            info("veri: ${opts(p)}; ikili dizini: ${opts(l)}")
        }
        check("ikili dizini") {
            val d = File(ctx.applicationInfo.nativeLibraryDir)
            val files = d.listFiles()?.filter { it.name.startsWith("lib") && it.name.endsWith(".so") } ?: emptyList()
            info("${d.absolutePath.replace(ctx.packageName, "<pkg>")}: ${files.size} dosya, toplam ${files.sumOf { it.length() } / 1048576} MB")
        }
        check("veri dizininden çalıştırma (W^X)") {
            val src = Catalog.all.map { Catalog.bin(ctx, it) }.filter { it.exists() }.minByOrNull { it.length() } ?: return@check info("ikili yok")
            val dst = File(ctx.filesDir, "devtest-exec").also { it.delete() }
            src.copyTo(dst, true); dst.setExecutable(true, false)
            val r = try {
                val p = ProcessBuilder(dst.absolutePath, "--version").redirectErrorStream(true).start()
                try { p.outputStream.close() } catch (_: Exception) {}
                p.waitFor(5, TimeUnit.SECONDS); p.destroyForcibly(); "çalıştı (beklenmedik; hedef API 29+ için)"
            } catch (e: Exception) { "engellendi: ${(e.message ?: "").take(90)}" }
            dst.delete()
            info("kopya çalıştırma denemesi: $r — bu yüzden ikililer lib*.so olarak paketlenir")
        }
        check("kabuk araçları") {
            val tools = listOf("sh", "toybox", "ls", "cat", "ps", "df", "tar", "gzip", "ping", "ip", "nc", "netstat", "ss", "top", "vi", "curl", "wget", "sqlite3", "getprop", "logcat", "su", "busybox")
            val have = tools.filter { File("/system/bin/$it").exists() || File("/system/xbin/$it").exists() }
            info("var: ${have.joinToString(" ")}; yok: ${(tools - have.toSet()).joinToString(" ")}; su=${if ("su" in have) "VAR (cihaz rootlu olabilir)" else "yok"}")
        }
        check("ulimit") { info(sh("ulimit -n; ulimit -u").lines().joinToString(" / ")) }
        check("toybox sürümü") { info(sh("toybox --version 2>&1 | head -1")) }
    }

    // ---------- 3. ikililer ----------

    private fun secBinaries(ctx: Context) {
        val res = try { SelfTest.run(ctx) } catch (e: Throwable) { add("öz test", "FAIL", e.message ?: ""); return }
        res.forEach { r ->
            val d = Catalog.byId(r.id)
            val f = d?.let { Catalog.bin(ctx, it) }
            val meta = if (f != null && f.exists()) "${elf(f)}, ${f.length() / 1048576} MB, " else ""
            add(r.id, if (r.ok) "PASS" else "FAIL", meta + r.detail)
        }
    }

    // ---------- 4. ağ ----------

    private fun secNetwork(ctx: Context) {
        val lanIps = ArrayList<String>()
        check("arayüzler") {
            val out = ArrayList<String>()
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { ni ->
                if (!ni.isUp || ni.isLoopback) return@forEach
                ni.inetAddresses.toList().filter { it is java.net.Inet4Address }.forEach { a -> out.add("${ni.name}=${maskIp(a.hostAddress ?: "")}"); lanIps.add(a.hostAddress ?: "") }
            }
            if (out.isEmpty()) warn("etkin IPv4 arayüzü yok; ağa bağlı değil") else info(out.joinToString(", "))
        }
        check("bağlantı türü") {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val n = cm.activeNetwork ?: return@check warn("etkin ağ yok")
            val c = cm.getNetworkCapabilities(n)
            val tr = listOf(NetworkCapabilities.TRANSPORT_WIFI to "wifi", NetworkCapabilities.TRANSPORT_CELLULAR to "mobil", NetworkCapabilities.TRANSPORT_ETHERNET to "ethernet", NetworkCapabilities.TRANSPORT_VPN to "vpn")
                .filter { c?.hasTransport(it.first) == true }.joinToString("+") { it.second }
            val lp = cm.getLinkProperties(n)
            val dns = lp?.dnsServers?.joinToString(",") { maskIp(it.hostAddress ?: "") } ?: "?"
            val validated = c?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
            val s = "$tr, doğrulanmış=$validated, ölçülü=${cm.isActiveNetworkMetered}, özel DNS=${if (Build.VERSION.SDK_INT >= 28) lp?.isPrivateDnsActive else "?"}, DNS=$dns"
            if (!validated) warn(s) else info(s)
        }
        check("Wi-Fi sinyali") {
            @Suppress("DEPRECATION")
            val wi = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager).connectionInfo
            info("RSSI ${wi.rssi} dBm, bağlantı hızı ${wi.linkSpeed} Mbps, ${wi.frequency} MHz")
        }
        for (h in listOf("github.com", "api.github.com", "cloudflare.com", "api.trycloudflare.com", "google.com")) {
            check("DNS $h") {
                val t0 = now()
                val a = timed(6) { InetAddress.getAllByName(h) }
                pass("${a.size} adres, ${now() - t0} ms (${a.any { it is java.net.Inet6Address }.let { if (it) "IPv6 var" else "yalnızca IPv4" }})")
            }
        }
        for ((h, p) in listOf("1.1.1.1" to 443, "8.8.8.8" to 53)) {
            check("TCP $h:$p") {
                val t0 = now()
                Socket().use { it.connect(InetSocketAddress(h, p), 4000) }
                pass("bağlandı, ${now() - t0} ms")
            }
        }
        for (u in listOf("https://www.google.com/generate_204", "https://api.github.com/", "https://github.com/")) {
            check("HTTPS $u") {
                val t0 = now()
                val c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 6000; c.readTimeout = 6000; c.requestMethod = "GET"; c.setRequestProperty("User-Agent", "PocketLab-devtest")
                val code = c.responseCode; c.disconnect()
                if (code in 200..399 || code == 403) pass("HTTP $code, ${now() - t0} ms (sertifika doğrulandı)") else warn("HTTP $code, ${now() - t0} ms")
            }
        }
        check("port bağlama (1024 üstü)") {
            ServerSocket(0).use { s -> pass("rastgele yüksek port ${s.localPort} bağlandı") }
        }
        for (p in listOf(80, 53, 443)) {
            check("port bağlama :$p") {
                try { ServerSocket(p).close(); warn("bağlanabildi (beklenmedik; kök dışında genelde engelli)") }
                catch (e: Exception) { info("engellendi (beklenen: 1024 altı portlar kök ister)") }
            }
        }
        check("paneli LAN adresinden açma") {
            val ip = lanIps.firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.") } ?: return@check info("özel ağ IP'si yok; atlandı")
            val lan = Store.getBool(ctx, "panel_lan", true)
            try {
                val r = http(ip, Host.PANEL_PORT, "GET", "/api/auth/status")
                if (r.code == 200) pass("LAN IP üzerinden panel yanıt verdi (${r.ms} ms)") else warn("HTTP ${r.code}")
            } catch (e: Exception) { if (lan) fail("panel LAN'a açık olmalıydı ama bağlanılamadı: ${e.message}") else info("'yalnızca bu telefon' modu açık; beklenen") }
        }
    }

    // ---------- 5. depolama ----------

    private fun secStorage(ctx: Context) {
        fun bench(dir: File, mb: Int, label: String) {
            check("$label yazma/okuma") {
                val f = File(dir, "devtest.bin")
                val chunk = ByteArray(1 shl 20).also { java.util.Random().nextBytes(it) }
                val t0 = now()
                FileOutputStream(f).use { o -> repeat(mb) { o.write(chunk) }; o.fd.sync() }
                val tw = now() - t0
                val t1 = now()
                var n = 0L
                FileInputStream(f).use { i -> val b = ByteArray(1 shl 20); while (true) { val r = i.read(b); if (r < 0) break; n += r } }
                val tr = now() - t1
                f.delete()
                val ws = mb * 1000.0 / maxOf(tw, 1)
                val s = "$mb MB: yazma %.1f MB/s (fsync dahil), okuma %.1f MB/s (önbellekli olabilir)".format(ws, n / 1048576.0 * 1000.0 / maxOf(tr, 1))
                if (ws < 5) warn("$s — yavaş depolama; Syncthing/Navidrome yavaşlayabilir") else info(s)
            }
        }
        bench(ctx.filesDir, 16, "dahili")
        check("küçük dosyalar") {
            val d = File(ctx.cacheDir, "devtest-small").apply { deleteRecursively(); mkdirs() }
            val t0 = now()
            repeat(300) { File(d, "f$it").writeBytes(ByteArray(4096)) }
            val t = now() - t0
            d.deleteRecursively()
            info("300 x 4 KB dosya oluşturma ${t} ms")
        }
        ctx.getExternalFilesDirs(null).filterNotNull().filter { Environment.isExternalStorageRemovable(it) }.forEach { bench(it, 8, "çıkarılabilir kart") }
    }

    // ---------- 6. güvenlik ----------

    private fun secSecurity(ctx: Context) {
        val admin = Store.newSession("admin", "devtest", "127.0.0.1")
        val user = Store.newSession("user", "devtest", "127.0.0.1")
        val port = Host.PANEL_PORT
        val lanIp = try {
            NetworkInterface.getNetworkInterfaces()?.toList()?.filter { it.isUp && !it.isLoopback }?.flatMap { it.inetAddresses.toList() }
                ?.filterIsInstance<java.net.Inet4Address>()?.map { it.hostAddress ?: "" }?.firstOrNull { it.startsWith("192.168.") || it.startsWith("10.") || it.startsWith("172.") }
        } catch (_: Throwable) { null }
        try {
            fun expect(name: String, want: Set<Int>, req: () -> Resp) = check(name) {
                val r = req()
                if (r.code in want) pass("HTTP ${r.code} (beklenen)") else fail("HTTP ${r.code}; beklenen $want")
            }
            expect("belirteçsiz /api/state reddedilir", setOf(401)) { http("127.0.0.1", port, "GET", "/api/state") }
            expect("sahte belirteç reddedilir", setOf(401)) { http("127.0.0.1", port, "GET", "/api/state", mapOf("x-token" to "0".repeat(64))) }
            expect("yönetici belirteci ile /api/state", setOf(200)) { http("127.0.0.1", port, "GET", "/api/state", mapOf("x-token" to admin)) }
            expect("terminal: loopback ama x-local yok → red", setOf(403)) { http("127.0.0.1", port, "POST", "/api/term", mapOf("x-token" to admin), """{"cmd":"echo hi"}""") }
            check("terminal: LAN adresinden (x-local sızsa bile) → red") {
                if (lanIp == null) return@check info("LAN IP yok; atlandı")
                if (!Store.getBool(ctx, "panel_lan", true)) return@check info("panel yalnızca loopback; atlandı")
                val r = http(lanIp, port, "POST", "/api/term", mapOf("x-token" to admin, "x-local" to Store.localKey), """{"cmd":"echo hi"}""")
                if (r.code == 403) pass("HTTP 403 (ağdan terminal engellendi)") else fail("HTTP ${r.code}; ağdan terminal çalıştı mı?")
            }
            check("terminal: uygulama içi (loopback + x-local) çalışır") {
                val r = http("127.0.0.1", port, "POST", "/api/term", mapOf("x-token" to admin, "x-local" to Store.localKey), """{"cmd":"echo pl-ok; id"}""")
                if (r.code == 200 && r.body.contains("pl-ok")) pass("komut çalıştı: ${r.body.substringAfter("pl-ok").take(120).replace("\\n", " ")}") else fail("HTTP ${r.code} ${r.body.take(120)}")
            }
            expect("kullanıcı rolü: /api/state izinli", setOf(200)) { http("127.0.0.1", port, "GET", "/api/state", mapOf("x-token" to user)) }
            expect("kullanıcı rolü: yedekler yasak", setOf(403)) { http("127.0.0.1", port, "GET", "/api/backups", mapOf("x-token" to user)) }
            expect("kullanıcı rolü: terminal yasak", setOf(403)) { http("127.0.0.1", port, "POST", "/api/term", mapOf("x-token" to user, "x-local" to Store.localKey), """{"cmd":"id"}""") }
            expect("kullanıcı rolü: servis parolaları yasak", setOf(403)) { http("127.0.0.1", port, "GET", "/api/service/filebrowser/credentials", mapOf("x-token" to user)) }
            expect("kullanıcı rolü: ayarlar yasak", setOf(403)) { http("127.0.0.1", port, "POST", "/api/settings", mapOf("x-token" to user), "{}") }
            expect("kurulumdan sonra /api/auth/setup yasak", setOf(403)) { http("127.0.0.1", port, "POST", "/api/auth/setup", mapOf("x-local" to Store.localKey), """{"password":"aaaaaaaaaaaaaaaa"}""") }
            expect("bozuk JSON ile giriş 500 vermez", setOf(401)) { http("127.0.0.1", port, "POST", "/api/auth/login", emptyMap(), "{{{") }
            expect("yanlış yöntem (GET login)", setOf(400)) { http("127.0.0.1", port, "GET", "/api/auth/login") }
            for (p in listOf("/../../../../etc/hosts", "/%2e%2e/%2e%2e/etc/hosts", "/..%2f..%2fetc/hosts", "/www/../../../system/etc/hosts")) {
                check("yol geçişi $p") {
                    val r = http("127.0.0.1", port, "GET", p)
                    if (r.code == 200 && (r.body.contains("localhost") || r.body.contains("127.0.0.1"))) fail("sistem dosyası okundu!") else pass("HTTP ${r.code}, içerik sızmadı")
                }
            }
            check("yedek indirme yol geçişi") {
                val t = Store.newTicket()
                val r = http("127.0.0.1", port, "GET", "/api/backups/download?ticket=$t&name=../../shared_prefs/pocketlab.xml")
                if (r.code == 200) fail("uygulama ayar dosyası indirildi!") else pass("HTTP ${r.code}")
            }
            expect("geçersiz indirme bileti", setOf(401)) { http("127.0.0.1", port, "GET", "/api/backups/download?ticket=bogus&name=x.plbk") }
            check("CORS başlığı") {
                val r = http("127.0.0.1", port, "OPTIONS", "/api/state")
                info("preflight HTTP ${r.code}; Access-Control-Allow-Origin: ${r.headers.lineSequence().firstOrNull { it.startsWith("Access-Control-Allow-Origin", true) }?.substringAfter(':')?.trim() ?: "yok"}")
            }
            check("panel arayüzü sunuluyor") {
                val r = http("127.0.0.1", port, "GET", "/")
                if (r.code == 200 && r.body.contains("<html", true)) pass("HTTP 200, ${r.ms} ms") else fail("HTTP ${r.code}")
            }
        } finally {
            Store.session(admin)?.let { Store.revoke(it.id) }
            Store.session(user)?.let { Store.revoke(it.id) }
        }
        check("AndroidKeyStore (HTTPS anahtarı)") {
            val t0 = now()
            Tls.factory()
            pass("EC anahtarı ve sertifika hazır, parmak izi ${Tls.fingerprint().take(23)}…, ${now() - t0} ms")
        }
        check("HTTPS el sıkışma") {
            if (!Host.tlsUp) return@check info("HTTPS paneli kapalı; atlandı (Ayarlar → Güvenlik'ten açılabilir)")
            val trustAll = arrayOf<javax.net.ssl.TrustManager>(object : javax.net.ssl.X509TrustManager {
                override fun checkClientTrusted(c: Array<java.security.cert.X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<java.security.cert.X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers() = arrayOf<java.security.cert.X509Certificate>()
            })
            val sc = javax.net.ssl.SSLContext.getInstance("TLS").apply { init(null, trustAll, null) }
            sc.socketFactory.createSocket("127.0.0.1", Host.TLS_PORT).use { s ->
                val ss = s as javax.net.ssl.SSLSocket
                ss.soTimeout = 5000; ss.startHandshake()
                val c = ss.session.peerCertificates[0] as java.security.cert.X509Certificate
                val san = c.subjectAlternativeNames?.joinToString(",") { maskIp(it[1].toString()) } ?: "yok"
                pass("${ss.session.protocol}, ${ss.session.cipherSuite}, imza ${c.sigAlgName}, geçerlilik ${c.notAfter}, SAN: $san")
            }
        }
        check("servis parolaları düz metin mi?") {
            val dir = File(ctx.applicationInfo.dataDir, "shared_prefs")
            val text = dir.listFiles()?.joinToString("\n") { try { it.readText() } catch (_: Exception) { "" } } ?: ""
            val leaked = Catalog.all.filter { Catalog.hasCredentials(it.id) }.filter { d -> Catalog.credentials(ctx, d.id)?.second?.let { text.contains(it) } == true }.map { it.id }
            if (leaked.isEmpty()) pass("düz metin parola bulunmadı") else warn("SharedPreferences içinde düz metin: ${leaked.joinToString()} (bilinen risk; Keystore ile şifrelenmeli). Cihaz rootlu değilse yalnızca uygulama okuyabilir")
        }
        check("giriş hız sınırı") { info("atlandı: sınayınca bu telefondan panel girişi 1 dk kilitlenir (kod: IP başına 5/dk)") }
    }

    // ---------- 7. yedek ----------

    private fun secBackup(ctx: Context) {
        val made = ArrayList<String>()
        val undoBefore = File(ctx.filesDir, "restore-undo").list()?.toSet() ?: emptySet()
        fun cleanup() {
            made.forEach { n -> Backup.find(ctx, n)?.let { Backup.delete(it) } }
            File(ctx.filesDir, "restore-undo").listFiles()?.filter { it.name !in undoBefore }?.forEach { it.deleteRecursively() }
        }
        try {
            val data = dirSize(Catalog.shareDir(ctx)) + Catalog.all.sumOf { dirSize(File(ctx.filesDir, "svc/${it.id}")) }
            check("veri boyutu") { info("yedeklenecek veri ${data / 1048576} MB") }
            if (data > 300L * 1048576) { add("yedek testleri", "SKIP", "veri 300 MB üstünde; hızlı test atlandı"); return }
            var plain: String? = null
            var enc: String? = null
            check("şifresiz yedek oluştur") { val t0 = now(); plain = Backup.create(ctx, null); made.add(plain!!); pass("$plain, ${Backup.find(ctx, plain!!)?.file?.length()?.div(1024)} KB, ${now() - t0} ms") }
            check("şifresiz yedek doğrula") { val p = plain ?: return@check info("yedek yok"); pass(Backup.verify(ctx, Backup.find(ctx, p)!!, null)) }
            check("şifreli yedek oluştur") { val t0 = now(); enc = Backup.create(ctx, "devtest-parola-1234"); made.add(enc!!); pass("$enc, ${now() - t0} ms") }
            check("şifreli yedek doğru parolayla doğrulanır") { val e = enc ?: return@check info("yedek yok"); pass(Backup.verify(ctx, Backup.find(ctx, e)!!, "devtest-parola-1234")) }
            check("şifreli yedek yanlış parolayı reddeder") {
                val e = enc ?: return@check info("yedek yok")
                try { Backup.verify(ctx, Backup.find(ctx, e)!!, "yanlis-parola-0000"); fail("yanlış parola kabul edildi!") }
                catch (ex: Exception) { pass("reddedildi: ${(ex.message ?: "").take(80)}") }
            }
            check("bozulmuş yedek yakalanır") {
                val p = plain ?: return@check info("yedek yok")
                val src = Backup.find(ctx, p)!!.file
                val b = src.readBytes()
                val bad = File(Backup.dir(ctx), "devtest-bozuk.plbk"); made.add(bad.name)
                val c = b.copyOf(); c[c.size / 2] = (c[c.size / 2].toInt() xor 0x55).toByte(); bad.writeBytes(c)
                try { Backup.verify(ctx, Backup.find(ctx, bad.name)!!, null); fail("bozuk yedek doğrulandı!") }
                catch (ex: Exception) { pass("yakalandı: ${(ex.message ?: "").take(80)}") }
            }
            check("yarım kalmış yedek yakalanır") {
                val p = plain ?: return@check info("yedek yok")
                val b = Backup.find(ctx, p)!!.file.readBytes()
                val cut = File(Backup.dir(ctx), "devtest-yarim.plbk"); made.add(cut.name)
                cut.writeBytes(b.copyOf(b.size / 2))
                try { Backup.verify(ctx, Backup.find(ctx, cut.name)!!, null); fail("yarım yedek doğrulandı!") }
                catch (ex: Exception) { pass("yakalandı: ${(ex.message ?: "").take(80)}") }
            }
            check("geri yükleme turu (işaretli dosya)") {
                if (Host.runners.values.any { it.wanted }) return@check info("çalışan servis var; atlandı (geri yükleme servisleri durdurur)")
                if (data > 60L * 1048576) return@check info("veri 60 MB üstünde; atlandı")
                val marker = File(Catalog.shareDir(ctx), ".devtest-isaret")
                val token = Store.randomPassword(24)
                marker.writeText(token)
                val name = Backup.create(ctx, null); made.add(name)
                marker.delete()
                val msg = Backup.restore(ctx, Backup.find(ctx, name)!!, null)
                val back = marker.exists() && marker.readText() == token
                marker.delete()
                val undoNew = File(ctx.filesDir, "restore-undo").list()?.count { it !in undoBefore } ?: 0
                if (back) pass("işaretli dosya geri geldi; $msg; geri alma kopyası: $undoNew") else fail("işaretli dosya geri gelmedi")
            }
        } finally {
            cleanup()
        }
    }

    // ---------- 8. servisler ----------

    private fun basic(u: String, p: String) = "Basic " + Base64.encodeToString("$u:$p".toByteArray(), Base64.NO_WRAP)

    private fun sanitize(ctx: Context, d: ServiceDef, line: String): String {
        var s = line
        Catalog.credentials(ctx, d.id)?.second?.let { s = s.replace(it, "***") }
        s = s.replace(Regex("https://[a-z0-9-]+\\.trycloudflare\\.com"), "https://***.trycloudflare.com")
        return s.take(160)
    }

    private fun secServices(ctx: Context) {
        val passed = ArrayList<Pair<ServiceDef, Long>>()
        for (d in Catalog.all) {
            val r = Host.runners[d.id] ?: continue
            section = "Servis: ${d.name}"
            if (r.wanted) {
                check("zaten çalışıyor") {
                    val h = http("127.0.0.1", d.port, "GET", "/")
                    info("kullanıcı çalıştırıyor; durum=${r.state}, RSS ${r.rssMb} MB, HTTP ${h.code}")
                }
                continue
            }
            if (d.dependencies.isNotEmpty()) { add("bağımlılık", "SKIP", "bağımlı servis testi henüz yok: ${d.dependencies.joinToString()}"); continue }
            val pre = Catalog.preflight(d)
            if (pre != null) { add("ön kontrol", "FAIL", pre); continue }
            val t0 = now()
            r.start()
            val limit = 45_000L
            while (now() - t0 < limit && !(r.state == "running" || r.state == "failed" || (r.gaveUp)) ) { Thread.sleep(400) }
            val st = r.state
            val ttr = now() - t0
            add("başlatma", if (st == "running") "PASS" else "FAIL", "durum=$st, hazır olma ${ttr} ms, çıkış=${r.lastExit.ifEmpty { "-" }}", ttr)
            if (st == "running") {
                check("HTTP yanıtı") {
                    val h = http("127.0.0.1", d.port, "GET", "/")
                    val sv = h.headers.lineSequence().firstOrNull { it.startsWith("Server", true) }?.substringAfter(':')?.trim() ?: "-"
                    if (h.code in 100..499) pass("HTTP ${h.code}, ${h.ms} ms, sunucu: $sv") else warn("HTTP ${h.code}; TCP açık ama HTTP beklenen gibi değil")
                }
                if (Catalog.hasCredentials(d.id)) check("kimlik doğrulama") {
                    val (u, pw) = Catalog.credentials(ctx, d.id)!!
                    when (d.id) {
                        "filebrowser" -> {
                            val x = http("127.0.0.1", d.port, "POST", "/api/login", emptyMap(), JSONObject().put("username", u).put("password", pw).toString())
                            if (x.code == 200) pass("servis parolasıyla giriş çalıştı") else fail("giriş HTTP ${x.code}")
                        }
                        "dufs" -> {
                            val a = http("127.0.0.1", d.port, "GET", "/")
                            val b = http("127.0.0.1", d.port, "GET", "/", mapOf("Authorization" to basic(u, pw)))
                            if (b.code in 200..299) { if (a.code == 401) pass("parolasız 401, parolalı ${b.code}") else warn("parolalı ${b.code} ama parolasız ${a.code}: erişim açık olabilir") } else fail("parolalı HTTP ${b.code}")
                        }
                        "ntfy" -> {
                            val a = http("127.0.0.1", d.port, "GET", "/v1/account")
                            val b = http("127.0.0.1", d.port, "GET", "/v1/account", mapOf("Authorization" to basic(u, pw)))
                            if (b.code == 200) pass("parolalı 200, parolasız ${a.code}") else fail("parolalı HTTP ${b.code} (ilk kurulum/kullanıcı oluşturma doğrulanamadı)")
                        }
                        "navidrome" -> {
                            val x = http("127.0.0.1", d.port, "GET", "/rest/ping.view?u=$u&p=${java.net.URLEncoder.encode(pw, "UTF-8")}&v=1.16.1&c=devtest&f=json")
                            if (x.code == 200 && x.body.contains("\"ok\"")) pass("Subsonic ping başarılı (yönetici otomatik oluştu)") else fail("HTTP ${x.code} ${x.body.take(100)}")
                        }
                        else -> info("kimlik testi tanımlı değil")
                    }
                }
                if (d.id == "cloudflared") check("tünel adresi") {
                    var url = false
                    val t1 = now()
                    while (now() - t1 < 30_000 && !url) { url = r.log.snapshot().any { it.contains("trycloudflare.com") }; if (!url) Thread.sleep(1000) }
                    if (url) pass("hızlı tünel adresi alındı, ${(now() - t1) / 1000} sn") else fail("30 sn içinde adres yok (DNS/QUIC engeli olabilir)")
                }
                Thread.sleep(4000)
                r.sample(); Thread.sleep(2500); r.sample()
                add("kaynak kullanımı", "INFO", "RSS ${r.rssMb} MB, CPU %.1f%%, hâlâ yaşıyor=${r.running}".format(r.cpuPct))
                passed.add(d to r.rssMb)
            }
            add("günlük (son satırlar)", "INFO", r.log.snapshot().takeLast(6).joinToString(" | ") { sanitize(ctx, d, it) })
            val tStop = now()
            r.stop()
            while (now() - tStop < 9000 && r.running) Thread.sleep(300)
            Thread.sleep(500)
            val closed = try { Socket().use { it.connect(InetSocketAddress("127.0.0.1", d.port), 600) }; false } catch (_: Exception) { true }
            add("kapanış", if (!r.running && closed) "PASS" else "FAIL", "süreç durdu=${!r.running}, port kapandı=$closed, ${now() - tStop} ms", now() - tStop)
        }

        // Dayanıklılık: en hafif başarılı servisle yeniden başlatma turları ve süreç öldürme
        val light = passed.minByOrNull { it.second }?.first
        section = "Dayanıklılık (servis)"
        if (light == null) { add("tekrarlı başlat/durdur", "SKIP", "başarıyla çalışan servis yok"); return }
        val r = Host.runners[light.id]!!
        check("${light.name}: 3 başlat/durdur turu") {
            val times = ArrayList<Long>()
            repeat(3) { i ->
                val t0 = now(); r.start()
                while (now() - t0 < 30_000 && r.state != "running" && !r.gaveUp) Thread.sleep(300)
                if (r.state != "running") { r.stop(); return@check fail("tur ${i + 1}: hazır olmadı (${r.state})") }
                times.add(now() - t0)
                r.stop(); val ts = now(); while (now() - ts < 9000 && r.running) Thread.sleep(200); Thread.sleep(400)
                if (r.running) return@check fail("tur ${i + 1}: durmadı")
            }
            pass("hazır olma süreleri ms: ${times.joinToString(", ")}")
        }
        check("${light.name}: süreç öldürülünce gözetmen yeniden başlatır") {
            val t0 = now(); r.start()
            while (now() - t0 < 30_000 && r.state != "running") Thread.sleep(300)
            if (r.state != "running") { r.stop(); return@check fail("başlamadı") }
            val oldPid = r.pid; val s0 = r.starts
            android.os.Process.killProcess(oldPid)
            val t1 = now()
            while (now() - t1 < 40_000 && !(r.starts > s0 && r.state == "running")) Thread.sleep(400)
            val ok = r.starts > s0 && r.state == "running"
            val took = (now() - t1) / 1000
            r.stop(); val ts = now(); while (now() - ts < 9000 && r.running) Thread.sleep(200)
            if (ok) pass("SIGKILL sonrası $took sn içinde yeniden hazır") else fail("40 sn içinde yeniden başlamadı (durum ${r.state})")
        }
        check("günlüklerde parola sızıntısı") {
            val leaks = Catalog.all.filter { Catalog.hasCredentials(it.id) }.mapNotNull { d ->
                val pw = Catalog.credentials(ctx, d.id)?.second ?: return@mapNotNull null
                val logs = Host.runners[d.id]?.log?.snapshot()?.joinToString("\n") ?: ""
                if (logs.contains(pw) || Host.events.snapshot().any { it.contains(pw) }) d.id else null
            }
            if (leaks.isEmpty()) pass("servis ve olay günlüklerinde parola yok") else fail("parola günlükte görünüyor: ${leaks.joinToString()}")
        }
    }

    // ---------- rapor ----------

    private fun buildReport(ctx: Context): String {
        val snap = synchronized(items) { items.toList() }
        val pi = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0) } catch (_: Throwable) { null }
        val sb = StringBuilder()
        sb.appendLine("POCKETLAB TAM TEST RAPORU (biçim 1)")
        sb.appendLine("Sürüm: ${pi?.versionName ?: "?"} | Tarih: ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())} (${TimeZone.getDefault().id}) | Süre: ${(finishedAt - startedAt) / 1000} sn")
        val c = { s: String -> snap.count { it.status == s } }
        sb.appendLine("Özet: PASS ${c("PASS")} · FAIL ${c("FAIL")} · WARN ${c("WARN")} · INFO ${c("INFO")} · SKIP ${c("SKIP")}")
        sb.appendLine("Not: IP'ler maskelidir; parola/belirteç/seri no yoktur.")
        val bad = snap.filter { it.status == "FAIL" || it.status == "WARN" }
        sb.appendLine()
        sb.appendLine("== ÖNEMLİ BULGULAR (FAIL/WARN) ==")
        if (bad.isEmpty()) sb.appendLine("(yok)") else bad.forEach { sb.appendLine("[${it.status}] ${it.section} / ${it.name}: ${it.detail}") }
        var cur = ""
        snap.forEach {
            if (it.section != cur) { cur = it.section; sb.appendLine(); sb.appendLine("== ${cur.uppercase(Locale.ROOT)} ==") }
            sb.appendLine("[${it.status}] ${it.name}: ${it.detail}${if (it.ms > 0) " (${it.ms} ms)" else ""}")
        }
        sb.appendLine()
        sb.appendLine("== UYUMLULUK KONTROLLERİ ==")
        try {
            Compat.run(ctx, Host.panelUp, Host.anyRunning()).forEach { sb.appendLine("[${if (it.ok) "PASS" else "FAIL"}] ${it.name}: ${it.detail}") }
        } catch (_: Throwable) {}
        sb.appendLine()
        sb.appendLine("== OLAY GÜNLÜĞÜ (son 25) ==")
        Host.events.snapshot().takeLast(25).forEach { sb.appendLine(it.take(200)) }
        return sb.toString()
    }
}
