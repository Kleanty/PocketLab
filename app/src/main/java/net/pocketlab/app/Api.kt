package net.pocketlab.app

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * Panelin yerel HTTP sunucusu: statik arayüz (assets/www) + JSON API.
 * Güvenlik: ilk parola yalnızca telefonun kendisinden (loopback) belirlenebilir; auth uçları dışındaki
 * tüm API uçları oturum belirteci ister; yanlış parola denemeleri sınırlanır.
 */
class Api(private val ctx: Context, host: String?, port: Int, secure: Boolean = false) : NanoHTTPD(host, port) {

    init { if (secure) makeSecure(Tls.factory(), null) }

    /** IP başına hatalı giriş zamanları: bir istemci diğerlerini kilitleyemesin. */
    private val failures = HashMap<String, ArrayDeque<Long>>()

    override fun serve(s: IHTTPSession): Response {
        // CORS: panel başka bir telefonun API'sine (çoklu telefon izleme) tarayıcıdan bağlanabilsin.
        // Her uç yine oturum belirteci ister; belirteç çerezle değil başlıkla gönderildiği için CSRF riski yoktur.
        if (s.method == NanoHTTPD.Method.OPTIONS) return cors(newFixedLengthResponse(Response.Status.OK, "text/plain", ""))
        val r = try {
            if (s.uri.startsWith("/api/")) api(s) else asset(s.uri)
        } catch (e: Exception) {
            json(500, JSONObject().put("error", e.message ?: e.javaClass.simpleName))
        }
        return if (s.uri.startsWith("/api/")) cors(r) else r
    }

    private fun cors(r: Response): Response {
        r.addHeader("Access-Control-Allow-Origin", "*")
        r.addHeader("Access-Control-Allow-Headers", "content-type, x-token, x-local")
        r.addHeader("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        return r
    }

    /**
     * Tek seferlik komut çalıştırıcı (etkileşimsiz sh). Uzaktan kabuk büyük risk olduğundan YALNIZCA
     * telefondaki uygulamadan (loopback) ve oturum açıkken çalışır; ağdan gelen istekler reddedilir.
     */
    private fun term(s: IHTTPSession): Response {
        if (!isLocal(s)) return json(403, JSONObject().put("error", "terminal yalnızca telefondaki uygulamadan kullanılabilir"))
        val b = body(s)
        val cmd = b.optString("cmd").trim()
        if (cmd.isEmpty()) return json(400, JSONObject().put("error", "komut boş"))
        var cwd = java.io.File(b.optString("cwd", ""))
        if (!cwd.isDirectory) cwd = Catalog.shareDir(ctx)

        val marker = "__PL_CWD__"
        val script = "$cmd\n__rc=\$?\necho \"$marker\$(pwd)\"\nexit \$__rc"
        val pb = ProcessBuilder("/system/bin/sh", "-c", script).directory(cwd).redirectErrorStream(true)
        val env = pb.environment()
        env["HOME"] = ctx.filesDir.absolutePath
        env["TMPDIR"] = ctx.cacheDir.absolutePath
        // Servis ikililerini (libfilebrowser.so vb.) tam yol yazmadan çağırabilmek için PATH'e ekle.
        env["PATH"] = ctx.applicationInfo.nativeLibraryDir + ":" + (System.getenv("PATH") ?: "/system/bin")

        val p = pb.start()
        try { p.outputStream.close() } catch (_: Exception) {}
        val sb = StringBuilder()
        val reader = Thread {
            try {
                p.inputStream.bufferedReader().use { r ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        synchronized(sb) { if (sb.length < 65536) sb.append(buf, 0, n) }
                    }
                }
            } catch (_: Exception) {}
        }.also { it.isDaemon = true; it.start() }

        val finished = p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)
        if (!finished) { p.destroyForcibly(); p.waitFor(2, java.util.concurrent.TimeUnit.SECONDS) }
        reader.join(1000)

        var out = synchronized(sb) { sb.toString() }
        var newCwd = cwd.absolutePath
        val i = out.lastIndexOf(marker)
        if (i >= 0) {
            newCwd = out.substring(i + marker.length).lineSequence().firstOrNull()?.trim().orEmpty().ifEmpty { newCwd }
            out = out.substring(0, i)
        }
        return json(200, JSONObject()
            .put("output", out)
            .put("cwd", newCwd)
            .put("code", if (finished) p.exitValue() else -1)
            .put("timedOut", !finished))
    }

    /** share klasörünü ZIP olarak akıtır (belleğe yüklemeden). */
    private fun zipShare(): Response {
        val dir = Catalog.shareDir(ctx)
        val pin = java.io.PipedInputStream(64 * 1024)
        val pout = java.io.PipedOutputStream(pin)
        Thread {
            try {
                java.util.zip.ZipOutputStream(pout).use { z ->
                    dir.walkTopDown().filter { it.isFile }.forEach { f ->
                        z.putNextEntry(java.util.zip.ZipEntry(f.relativeTo(dir).path))
                        f.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                    }
                }
            } catch (_: Exception) {
                try { pout.close() } catch (_: Exception) {}
            }
        }.also { it.isDaemon = true }.start()
        val name = "pocketlab-share-" + java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date()) + ".zip"
        return newChunkedResponse(Response.Status.OK, "application/zip", pin).also {
            it.addHeader("Content-Disposition", "attachment; filename=\"$name\"")
        }
    }

    // ---------- yardımcılar ----------

    private fun json(code: Int, o: JSONObject): Response = jsonRaw(code, o.toString())

    private fun jsonRaw(code: Int, body: String): Response {
        val st = when (code) {
            200 -> Response.Status.OK
            400 -> Response.Status.BAD_REQUEST
            401 -> Response.Status.UNAUTHORIZED
            403 -> Response.Status.FORBIDDEN
            404 -> Response.Status.NOT_FOUND
            409 -> Response.Status.CONFLICT
            else -> Response.Status.INTERNAL_ERROR
        }
        return newFixedLengthResponse(st, "application/json; charset=utf-8", body).also {
            it.addHeader("Cache-Control", "no-store")
        }
    }

    private fun isLoopback(s: IHTTPSession): Boolean {
        val ip = s.remoteIpAddress ?: return false
        return ip.startsWith("127.") || ip == "::1" || ip == "0:0:0:0:0:0:0:1"
    }

    /**
     * "Telefonun kendisi" = loopback VE uygulamaya özel anahtar. Loopback tek başına yetmez: telefondaki başka
     * bir uygulama da 127.0.0.1'e bağlanabilir. Anahtarı yalnızca uygulamanın WebView köprüsü verir.
     */
    private fun isLocal(s: IHTTPSession): Boolean {
        if (!isLoopback(s)) return false
        val k = s.headers["x-local"] ?: return false
        return java.security.MessageDigest.isEqual(k.toByteArray(), Store.localKey.toByteArray())
    }

    private fun body(s: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        s.parseBody(files)
        val raw = files["postData"] ?: return JSONObject()
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    private fun sess(s: IHTTPSession) = Store.session(s.headers["x-token"])
    private fun authed(s: IHTTPSession) = sess(s) != null

    private fun label(s: IHTTPSession): String =
        if (isLocal(s)) "Bu telefon (uygulama)" else (s.headers["user-agent"] ?: "bilinmeyen tarayıcı")

    /** Normal kullanıcı: izleme ve servis aç/kapat; terminal, yedek, ayar, parola, oturum yönetimi ve servis parolaları yok. */
    private fun userAllowed(path: String, post: Boolean): Boolean =
        path in setOf("/api/state", "/api/history", "/api/network", "/api/events", "/api/compat") ||
            (path == "/api/alerts" && !post) ||
            (path.startsWith("/api/service/") && !path.contains("credentials"))

    private fun tooManyFailures(ip: String): Boolean = synchronized(failures) {
        val now = System.currentTimeMillis()
        failures.values.forEach { q -> while (q.isNotEmpty() && now - q.first() > 60_000) q.removeFirst() }
        failures.entries.removeAll { it.value.isEmpty() }
        (failures[ip]?.size ?: 0) >= 5
    }

    private fun recordFailure(ip: String) = synchronized(failures) {
        failures.getOrPut(ip) { ArrayDeque() }.addLast(System.currentTimeMillis())
    }

    // ---------- API ----------

    private fun api(s: IHTTPSession): Response {
        val path = s.uri
        val post = s.method == NanoHTTPD.Method.POST

        // Kimlik doğrulama uçları
        when (path) {
            "/api/auth/status" -> return json(200, JSONObject()
                .put("setup", Store.isSetup(ctx))
                .put("authed", authed(s))
                .put("role", sess(s)?.role ?: JSONObject.NULL)
                .put("userEnabled", Store.userEnabled(ctx))
                .put("local", isLocal(s))
                .put("minPassword", Store.MIN_PASSWORD))
            "/api/auth/setup" -> {
                if (!post) return json(400, JSONObject().put("error", "POST gerekli"))
                if (Store.isSetup(ctx)) return json(403, JSONObject().put("error", "zaten kurulu"))
                if (!isLocal(s)) return json(403, JSONObject().put("error", "ilk kurulum yalnızca telefondaki uygulamadan yapılabilir"))
                val pw = body(s).optString("password")
                if (pw.length < Store.MIN_PASSWORD) return json(400, JSONObject().put("error", "parola en az ${Store.MIN_PASSWORD} karakter olmalı"))
                Store.setPassword(ctx, pw)
                return json(200, JSONObject().put("token", Store.newSession("admin", label(s), s.remoteIpAddress ?: "?")).put("role", "admin"))
            }
            "/api/auth/login" -> {
                if (!post) return json(400, JSONObject().put("error", "POST gerekli"))
                if (tooManyFailures(s.remoteIpAddress ?: "?")) return json(403, JSONObject().put("error", "çok fazla hatalı deneme, 1 dakika bekle"))
                val pw = body(s).optString("password")
                val role = if (Store.isSetup(ctx)) Store.verifyRole(ctx, pw) else null
                return if (role != null) {
                    json(200, JSONObject().put("token", Store.newSession(role, label(s), s.remoteIpAddress ?: "?")).put("role", role))
                } else {
                    recordFailure(s.remoteIpAddress ?: "?")
                    json(401, JSONObject().put("error", "parola yanlış"))
                }
            }
        }

        // Yedek indirme: tarayıcı bağlantısı başlık gönderemez; kısa ömürlü tek kullanımlık bilet kullanılır.
        if (path == "/api/backup/share.zip") {
            return if (Store.useTicket(s.parameters["ticket"]?.firstOrNull())) zipShare()
            else json(401, JSONObject().put("error", "bilet geçersiz veya süresi dolmuş"))
        }

        // Yedek dosyası indirme: aynı tek kullanımlık bilet düzeni.
        if (path == "/api/backups/download") {
            if (!Store.useTicket(s.parameters["ticket"]?.firstOrNull())) return json(401, JSONObject().put("error", "bilet geçersiz veya süresi dolmuş"))
            val info = Backup.find(ctx, s.parameters["name"]?.firstOrNull() ?: "") ?: return json(404, JSONObject().put("error", "yedek yok"))
            return newFixedLengthResponse(Response.Status.OK, "application/octet-stream", java.io.FileInputStream(info.file), info.file.length())
                .also { it.addHeader("Content-Disposition", "attachment; filename=\"${info.name}\"") }
        }

        val me = sess(s) ?: return json(401, JSONObject().put("error", "oturum gerekli"))
        if (me.role != "admin" && !userAllowed(path, post)) return json(403, JSONObject().put("error", "bu işlem için yönetici yetkisi gerekli"))

        when {
            path == "/api/alerts" && !post -> return json(200, JSONObject()
                .put("config", Alerts.config(ctx)).put("history", Alerts.history()))

            path == "/api/alerts/config" && post -> {
                val err = try { Alerts.setConfig(ctx, body(s)) } catch (e: Exception) { "geçersiz değer" }
                return if (err != null) json(400, JSONObject().put("error", err)) else json(200, JSONObject().put("ok", true))
            }

            path == "/api/alerts/test" && post -> {
                Alerts.send(ctx, "Test uyarısı: PocketLab uyarıları çalışıyor.")
                return json(200, JSONObject().put("ok", true))
            }

            path == "/api/backups" && !post -> return json(200, Backup.listJson(ctx))

            path == "/api/backups/create" && post -> {
                val pw = body(s).optString("password")
                if (pw.isNotEmpty() && pw.length < 8) return json(400, JSONObject().put("error", "yedek parolası en az 8 karakter olmalı"))
                return if (Backup.launch("oluştur") { Backup.create(ctx, pw.ifEmpty { null }) }) json(200, JSONObject().put("ok", true))
                else json(409, JSONObject().put("error", "başka bir yedek işlemi sürüyor"))
            }

            (path == "/api/backups/verify" || path == "/api/backups/restore") && post -> {
                val b = body(s)
                val info = Backup.find(ctx, b.optString("name")) ?: return json(404, JSONObject().put("error", "yedek yok"))
                val pw = b.optString("password").ifEmpty { null }
                val restore = path.endsWith("restore")
                return if (Backup.launch(if (restore) "geri yükle" else "doğrula") { if (restore) Backup.restore(ctx, info, pw) else Backup.verify(ctx, info, pw) })
                    json(200, JSONObject().put("ok", true))
                else json(409, JSONObject().put("error", "başka bir yedek işlemi sürüyor"))
            }

            path == "/api/backups/delete" && post -> {
                val info = Backup.find(ctx, body(s).optString("name")) ?: return json(404, JSONObject().put("error", "yedek yok"))
                return if (Backup.delete(info)) json(200, JSONObject().put("ok", true)) else json(403, JSONObject().put("error", "yalnızca PocketLab yedek klasöründeki dosya silinebilir"))
            }

            path == "/api/backup/ticket" && post -> return json(200, JSONObject().put("ticket", Store.newTicket()))

            path == "/api/devtest/start" && post ->
                return if (DevTest.start(ctx)) json(200, JSONObject().put("ok", true)) else json(409, JSONObject().put("error", "test zaten çalışıyor"))
            path == "/api/devtest/status" -> return json(200, DevTest.statusJson())
            path == "/api/devtest/report" -> return json(200, JSONObject().put("report", DevTest.reportText()))

            path == "/api/state" -> return json(200, Stats.state(ctx).put("local", isLocal(s)).put("role", me.role).put("panelLan", Store.getBool(ctx, "panel_lan", true))
                .put("httpsPanel", Store.getBool(ctx, "panel_https", false)).put("httpsUp", Host.tlsUp).put("httpsPort", Host.TLS_PORT)
                .put("devMode", Store.getBool(ctx, "dev_mode", false)).put("tunnelTarget", Catalog.tunnelTarget(ctx)).put("tunnelTargets", JSONArray(Catalog.tunnelTargets)))

            path == "/api/compat" -> {
                val cs = Compat.run(ctx, Host.panelUp, Host.anyRunning())
                val arr = JSONArray()
                cs.forEach { arr.put(JSONObject().put("name", it.name).put("ok", it.ok).put("detail", it.detail).put("critical", it.critical)) }
                return json(200, JSONObject()
                    .put("verdict", Compat.verdict(cs))
                    .put("checks", arr)
                    .put("oemGuide", Compat.oemGuideUrl().toString()))
            }

            path == "/api/tls" -> return json(200, JSONObject().put("enabled", Store.getBool(ctx, "panel_https", false))
                .put("up", Host.tlsUp).put("port", Host.TLS_PORT).put("fingerprint", if (Host.tlsUp) Tls.fingerprint() else JSONObject.NULL))

            path == "/api/network" -> return json(200, Network.info(ctx))

            path == "/api/selftest" -> return json(200, JSONObject().put("results", SelfTest.toJson(SelfTest.run(ctx))))

            path == "/api/report" -> {
                val cs = Compat.run(ctx, Host.panelUp, Host.anyRunning())
                val starts = Host.runners.values.sumOf { it.starts }
                val up = ((System.currentTimeMillis() - Host.startedAt) / 60000).toString() + " dk"
                val text = Report.build(ctx, cs, up, starts)
                return json(200, JSONObject().put("report", text).put("issueUrl", Report.issueUri(text).toString()))
            }

            path == "/api/settings" && post -> {
                val b = body(s)
                if (b.has("autostart")) Store.setAutostart(ctx, b.getBoolean("autostart"))
                if (b.has("wizardDone")) Store.setWizardDone(ctx, b.getBoolean("wizardDone"))
                if (b.has("updateCheck")) Store.putBool(ctx, "upd_check", b.getBoolean("updateCheck"))
                if (b.has("fbShared")) {
                    Store.putBool(ctx, "fb_shared", b.getBoolean("fbShared"))
                    // Kök klasör değiştiği için File Browser çalışıyorsa yeniden başlat.
                    val fb = Host.runners["filebrowser"]
                    if (fb?.wanted == true) { fb.stop(); Thread.sleep(1500); fb.start() }
                }
                if (b.has("devMode")) Store.putBool(ctx, "dev_mode", b.getBoolean("devMode"))
                if (b.has("panelLan")) {
                    Store.putBool(ctx, "panel_lan", b.getBoolean("panelLan"))
                    Host.restartPanelSoon(ctx)     // bağlantı kısa süre kesilir; panel kendini yeniden bağlar
                }
                if (b.has("httpsPanel")) {
                    Store.putBool(ctx, "panel_https", b.getBoolean("httpsPanel"))
                    Host.restartPanelSoon(ctx)
                }
                if (b.has("tunnelTarget")) {
                    val t = b.getString("tunnelTarget")
                    if (t !in Catalog.tunnelTargets) return json(400, JSONObject().put("error", "geçersiz tünel hedefi"))
                    Store.putStr(ctx, "tunnel_target", t)
                    Host.runners["cloudflared"]?.let { if (it.wanted) { it.stop(); Thread.sleep(1500); it.start() } }
                }
                return json(200, JSONObject().put("ok", true))
            }

            path == "/api/backups/config" && !post -> return json(200, BackupSchedule.configJson(ctx))

            path == "/api/backups/config" && post -> {
                BackupSchedule.setConfig(ctx, body(s))?.let { return json(400, JSONObject().put("error", it)) }
                return json(200, BackupSchedule.configJson(ctx))
            }

            path == "/api/backups/upload" && post -> {
                val info = Backup.find(ctx, body(s).optString("name")) ?: return json(404, JSONObject().put("error", "yedek yok"))
                if (!BackupSchedule.davConfigured(ctx)) return json(400, JSONObject().put("error", "uzak WebDAV hedefi ayarlı değil"))
                return if (Backup.launch("yükle") { BackupSchedule.upload(ctx, info) }) json(200, JSONObject().put("ok", true))
                else json(409, JSONObject().put("error", "başka bir yedek işlemi sürüyor"))
            }

            path == "/api/history" -> return json(200, History.toJson(s.parameters["range"]?.firstOrNull() ?: "1h"))

            path == "/api/term" && post -> return term(s)

            path == "/api/auth/password" && post -> {
                val pw = body(s).optString("password")
                if (pw.length < Store.MIN_PASSWORD) return json(400, JSONObject().put("error", "parola en az ${Store.MIN_PASSWORD} karakter olmalı"))
                if (Store.userEnabled(ctx) && Store.verifyRole(ctx, pw) == "user") return json(400, JSONObject().put("error", "yönetici parolası kullanıcı parolasından farklı olmalı"))
                Store.setPassword(ctx, pw)
                return json(200, JSONObject().put("token", Store.newSession("admin", label(s), s.remoteIpAddress ?: "?")).put("role", "admin"))
            }

            // Normal kullanıcı parolası: boş gönderilirse normal kullanıcı hesabı kapatılır (tüm oturumları düşer).
            path == "/api/auth/user-password" && post -> {
                val pw = body(s).optString("password")
                if (pw.isEmpty()) { Store.clearUserPassword(ctx); return json(200, JSONObject().put("userEnabled", false)) }
                if (pw.length < Store.MIN_PASSWORD) return json(400, JSONObject().put("error", "parola en az ${Store.MIN_PASSWORD} karakter olmalı"))
                if (Store.verify(ctx, pw)) return json(400, JSONObject().put("error", "kullanıcı parolası yönetici parolasından farklı olmalı"))
                Store.setUserPassword(ctx, pw)
                return json(200, JSONObject().put("userEnabled", true))
            }

            path == "/api/sessions" && !post -> {
                val arr = JSONArray()
                Store.listSessions().forEach {
                    arr.put(JSONObject().put("id", it.id).put("role", it.role).put("label", it.label).put("ip", it.ip)
                        .put("created", it.created).put("lastSeen", it.lastSeen).put("expires", it.expires)
                        .put("current", it.token == s.headers["x-token"]))
                }
                return json(200, JSONObject().put("sessions", arr))
            }

            path == "/api/sessions/revoke" && post ->
                return if (Store.revoke(body(s).optString("id"))) json(200, JSONObject().put("ok", true)) else json(404, JSONObject().put("error", "oturum yok"))

            path == "/api/sessions/revoke-others" && post ->
                return json(200, JSONObject().put("revoked", Store.revokeOthers(s.headers["x-token"])))

            path.startsWith("/api/service/") -> {
                val parts = path.removePrefix("/api/service/").split('/')
                val r = Host.runners[parts.getOrNull(0) ?: ""] ?: return json(404, JSONObject().put("error", "servis yok"))
                if (parts.getOrNull(1) == "credentials" && !post) {
                    val c = Catalog.credentials(ctx, r.def.id) ?: return json(404, JSONObject().put("error", "bu servisin parolası yok"))
                    return json(200, JSONObject().put("user", c.first).put("password", c.second))
                }
                when (parts.getOrNull(1)) {
                    "start" -> if (post) {
                        // Önce bağımlılıklar, sonra kendisi; çakışma/port sorunu varsa başlatma ve nedenini söyle.
                        val order = r.def.dependencies.mapNotNull { Host.runners[it] } + r
                        for (x in order) {
                            val err = Catalog.preflight(x.def)
                            if (err != null) return json(409, JSONObject().put("error", err))
                        }
                        order.forEach { Store.setEnabled(ctx, it.def.id, true); it.start() }
                    }
                    "stop" -> if (post) { Store.setEnabled(ctx, r.def.id, false); r.stop() }
                    "restart" -> if (post) {
                        r.stop()
                        Thread.sleep(1500)
                        Store.setEnabled(ctx, r.def.id, true)
                        r.start()
                    }
                    "log" -> return json(200, JSONObject().put("lines", JSONArray(r.log.snapshot())))
                    else -> return json(404, JSONObject().put("error", "bilinmeyen eylem"))
                }
                return json(200, JSONObject().put("ok", true))
            }

            path == "/api/events" -> return json(200, JSONObject().put("lines", JSONArray(Host.events.snapshot())))
        }
        return json(404, JSONObject().put("error", "bulunamadı"))
    }

    // ---------- statik dosyalar ----------

    private fun asset(uri: String): Response {
        val p = (if (uri == "/" || uri.isEmpty()) "index.html" else uri.trimStart('/'))
        if (p.contains("..")) return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "yasak")
        return try {
            val mime = when (p.substringAfterLast('.', "")) {
                "html" -> "text/html; charset=utf-8"
                "js" -> "application/javascript; charset=utf-8"
                "css" -> "text/css; charset=utf-8"
                "svg" -> "image/svg+xml"
                "png" -> "image/png"
                "json" -> "application/json"
                else -> "application/octet-stream"
            }
            newChunkedResponse(Response.Status.OK, mime, ctx.assets.open("www/$p"))
        } catch (_: Exception) {
            newFixedLengthResponse(Response.Status.NOT_FOUND, "text/plain", "bulunamadı")
        }
    }
}
