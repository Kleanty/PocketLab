package net.pocketlab.app

import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.util.concurrent.TimeUnit

/** Kataloğdaki bir servis. [lib] APK içinde lib<ad>.so olarak gelen statik ikilinin adıdır. */
data class ServiceDef(
    val id: String,
    val name: String,
    val desc: String,
    val lib: String,
    val port: Int,
    val experimental: Boolean = false,
    /** false ise servis yalnızca telefonun kendisinden (127.0.0.1) erişilebilir; kendi kimlik doğrulaması olmayanlar için. */
    val lan: Boolean = true,
    val profile: String = "native",
    val license: String = "",
    val category: String = "",
    val source: String = "",
    val minRamMb: Int = 0,
    val recommendedRamMb: Int = 0,
    val diskMb: Int = 0,
    val dependencies: List<String> = emptyList(),
    val conflicts: List<String> = emptyList(),
    /** Kendini sınamak için: ikiliyi bu argümanlarla çalıştırınca sürüm yazmalı (cihaz öz testi). */
    val versionArgs: List<String> = listOf("--version")
)

object Catalog {
    /** Servis tanımları assets/services.json manifestinden yüklenir (bkz. [load]). */
    @Volatile var all: List<ServiceDef> = emptyList()
        private set

    @Synchronized fun load(ctx: Context) {
        if (all.isNotEmpty()) return
        val root = org.json.JSONObject(ctx.assets.open("services.json").bufferedReader().use { it.readText() })
        val arr = root.getJSONArray("services")
        fun list(o: org.json.JSONObject, k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
        all = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            ServiceDef(o.getString("id"), o.getString("name"), o.optString("desc"), o.getString("lib"), o.getInt("port"),
                o.optBoolean("experimental"), o.optBoolean("lan", true), o.optString("profile", "native"), o.optString("license"),
                o.optString("category"), o.optString("source"), o.optInt("minRamMb"), o.optInt("recommendedRamMb"), o.optInt("diskMb"),
                list(o, "dependencies"), list(o, "conflicts"), list(o, "versionArgs").ifEmpty { listOf("--version") })
        }
    }

    /** Başlatmadan önce kontrol: port çakışması ve çakışan servis. Sorun yoksa null. */
    fun preflight(d: ServiceDef): String? {
        val clash = d.conflicts.firstOrNull { Host.runners[it]?.running == true }
        if (clash != null) return "${byId(clash)?.name ?: clash} çalışırken başlatılamaz (çakışma)"
        val self = Host.runners[d.id]
        if (self?.running != true) {
            try { java.net.ServerSocket(d.port).close() }
            catch (_: Exception) { return "port ${d.port} başka bir uygulama tarafından kullanılıyor" }
        }
        return null
    }

    fun byId(id: String) = all.firstOrNull { it.id == id }

    /** "Tüm dosyalar" erişimi Android 11+ (API 30) gerektirir; eski sürümlerde yalnızca uygulamanın kendi klasörü kullanılır. */
    fun sharedSupported() = Build.VERSION.SDK_INT >= 30
    fun sharedGranted() = Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()

    /** File Browser'ın kök klasörü: izin verildiyse ve açıldıysa telefonun ortak deposu, yoksa uygulamanın share klasörü. */
    fun fileRoot(ctx: Context): File =
        if (Store.getBool(ctx, "fb_shared", false) && sharedGranted()) Environment.getExternalStorageDirectory() else shareDir(ctx)

    fun bin(ctx: Context, d: ServiceDef) = File(ctx.applicationInfo.nativeLibraryDir, d.lib)
    fun dataDir(ctx: Context, d: ServiceDef) = File(ctx.filesDir, "svc/${d.id}").apply { mkdirs() }
    fun shareDir(ctx: Context) = File(ctx.filesDir, "share").apply { mkdirs() }
    fun wwwDir(ctx: Context) = File(shareDir(ctx), "www").apply { mkdirs() }

    fun args(ctx: Context, d: ServiceDef): List<String> = when (d.id) {
        "filebrowser" -> listOf(
            "-a", "0.0.0.0", "-p", d.port.toString(),
            "-r", fileRoot(ctx).absolutePath,
            "-d", File(dataDir(ctx, d), "filebrowser.db").absolutePath
        )
        "caddy" -> listOf("file-server", "--listen", ":${d.port}", "--root", wwwDir(ctx).absolutePath)
        // Syncthing v2'de --no-restart/--no-upgrade bayrakları yok; ayarlar ortam değişkenleriyle verilir (bkz. env).
        "syncthing" -> listOf("serve")
        "dufs" -> listOf("-b", "0.0.0.0", "-p", d.port.toString(), "-A", "-a", "admin:${credentials(ctx, "dufs")!!.second}@/:rw", fileRoot(ctx).absolutePath)
        "cloudflared" -> listOf("tunnel", "--no-autoupdate", "--metrics", "127.0.0.1:${d.port}", "--url", "http://127.0.0.1:${tunnelPort()}")
        "ntfy" -> listOf("serve", "--config", File(dataDir(ctx, d), "server.yml").absolutePath)
        else -> emptyList()
    }

    /** Go ikilileri Android'de HOME / XDG dizinlerine ihtiyaç duyar. */
    fun env(ctx: Context, d: ServiceDef): Map<String, String> {
        val dir = dataDir(ctx, d).absolutePath
        val base = mapOf(
            "HOME" to dir,
            "XDG_DATA_HOME" to "$dir/data",
            "XDG_CONFIG_HOME" to "$dir/config",
            "TMPDIR" to ctx.cacheDir.absolutePath
        )
        return when (d.id) {
            "syncthing" -> base + mapOf(
                "STHOMEDIR" to dir,
                "STGUIADDRESS" to "127.0.0.1:${d.port}",
                "STNOBROWSER" to "1",
                "STNORESTART" to "1",
                "STNOUPGRADE" to "1"
            )
            // İlk yönetici kullanıcı servis parolasıyla hazır gelir; ilk gelenin yönetici olması (LAN'da yarış) engellenir.
            "navidrome" -> base + mapOf(
                "ND_MUSICFOLDER" to File(shareDir(ctx), "music").apply { mkdirs() }.absolutePath,
                "ND_DATAFOLDER" to dir,
                "ND_PORT" to d.port.toString(),
                "ND_ADDRESS" to "0.0.0.0",
                "ND_DEVAUTOCREATEADMINPASSWORD" to (credentials(ctx, "navidrome")?.second ?: "")
            )
            else -> base
        }
    }

    /** Başlatmadan hemen önce çalışır (ilk kurulum işleri). */
    fun prepare(ctx: Context, d: ServiceDef) {
        if (d.id == "filebrowser" && (!Store.getStr(ctx, "svc_pw_filebrowser", "").isNotEmpty() ||
                !File(dataDir(ctx, d), "filebrowser.db").exists())) {
            provisionFileBrowser(ctx) { Host.events.add(it) }
        }
        if (d.id == "ntfy") prepareNtfy(ctx, d)
        if (d.id == "caddy") {
            val index = File(wwwDir(ctx), "index.html")
            if (!index.exists()) {
                index.writeText("<!doctype html><meta charset=utf-8><title>PocketLab</title>" +
                    "<h1>PocketLab çalışıyor</h1><p>Bu sayfayı değiştirmek için share/www/index.html dosyasını düzenle.</p>")
            }
        }
    }

    /** Servis parolaları panel parolasından bağımsızdır: her servis kendi rastgele parolasını alır. */
    /** Tünelin açacağı servisler: yalnızca kendi kimlik doğrulaması olanlar (ya da herkese açık site olan Caddy). */
    val tunnelTargets = listOf("caddy", "filebrowser", "dufs", "navidrome")

    fun tunnelTarget(ctx: Context): String = Store.getStr(ctx, "tunnel_target", "caddy").takeIf { it in tunnelTargets } ?: "caddy"

    private fun tunnelPort(): Int = byId(tunnelTarget(Host.appContext()))?.port ?: 8081

    /** Parolası olan servisler: her biri kendi rastgele parolasını kullanır (panel parolasından bağımsız). */
    private val credServices = setOf("filebrowser", "dufs", "ntfy", "navidrome")

    fun hasCredentials(id: String) = id in credServices

    fun credentials(ctx: Context, id: String): Pair<String, String>? {
        if (id !in credServices) return null
        val key = "svc_pw_$id"
        var pw = Store.getStr(ctx, key, "")
        if (pw.isEmpty()) { pw = Store.randomPassword(); Store.putStr(ctx, key, pw) }
        return "admin" to pw
    }

    /** ntfy: erişimi varsayılan kapat (deny-all), yönetici kullanıcıyı servis parolasıyla oluştur. */
    private fun prepareNtfy(ctx: Context, d: ServiceDef) {
        val dir = dataDir(ctx, d)
        val yml = File(dir, "server.yml")
        yml.writeText(
            "listen-http: \":${d.port}\"\n" +
                "cache-file: \"${File(dir, "cache.db").absolutePath}\"\n" +
                "auth-file: \"${File(dir, "auth.db").absolutePath}\"\n" +
                "auth-default-access: \"deny-all\"\n"
        )
        if (!File(dir, "auth.db").exists()) {
            val pw = credentials(ctx, "ntfy")!!.second
            val env = env(ctx, d) + ("NTFY_PASSWORD" to pw)
            val ok = runOnce(listOf(bin(ctx, d).absolutePath, "user", "add", "--config", yml.absolutePath, "--role=admin", "admin"), dir, env) { Host.events.add(it) }
            Host.events.add("ntfy yönetici kullanıcısı: " + if (ok) "hazır (kullanıcı: admin; parola panelde)" else "OLUŞTURULAMADI (deneysel)")
        }
    }

    /** File Browser veritabanını (yeniden) oluşturur ve admin kullanıcısını servis parolasıyla ekler. */
    fun provisionFileBrowser(ctx: Context, log: (String) -> Unit) {
        val fb = byId("filebrowser") ?: return
        val bin = bin(ctx, fb)
        if (!bin.exists()) { log("File Browser ikilisi yok, kullanıcı oluşturulamadı"); return }
        val (user, pw) = credentials(ctx, "filebrowser")!!
        val dir = dataDir(ctx, fb)
        val db = File(dir, "filebrowser.db")
        db.delete()
        val env = env(ctx, fb)
        val ok1 = runOnce(listOf(bin.absolutePath, "config", "init", "-d", db.absolutePath), dir, env, log)
        val ok2 = runOnce(listOf(bin.absolutePath, "users", "add", user, pw, "--perm.admin", "-d", db.absolutePath), dir, env, log)
        log("File Browser kullanıcısı: ${if (ok1 && ok2) "hazır (kullanıcı: $user; parola panelde, Servisler > File Browser > Parola)" else "OLUŞTURULAMADI"}")
    }

    private fun runOnce(cmd: List<String>, dir: File, env: Map<String, String>, log: (String) -> Unit): Boolean = try {
        val pb = ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
        pb.environment().putAll(env)
        val p = pb.start()
        val out = p.inputStream.bufferedReader().readText()
        val done = p.waitFor(20, TimeUnit.SECONDS)
        if (!done) p.destroyForcibly()
        val ok = done && p.exitValue() == 0
        // Parolayı günlüğe yazmamak için komut satırını değil yalnızca çıktıyı (parolasız) kaydet.
        if (!ok) log("komut başarısız: ${cmd.getOrNull(1)} ${cmd.getOrNull(2)}: ${out.take(200)}")
        ok
    } catch (e: Exception) {
        log("komut çalıştırılamadı: ${e.javaClass.simpleName}: ${e.message}")
        false
    }
}
