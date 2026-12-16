package net.pocketlab.app

import android.content.Context
import fi.iki.elonen.NanoHTTPD
import fi.iki.elonen.NanoHTTPD.IHTTPSession
import fi.iki.elonen.NanoHTTPD.Response
import org.json.JSONArray
import org.json.JSONObject

/**
 * Panelin yerel HTTP sunucusu: statik arayüz (assets/www) + JSON API.
 * Güvenlik: ilk parola yalnızca telefonun kendisinden (loopback) belirlenebilir; tüm /api/* uçları
 * (auth uçları hariç) oturum belirteci ister; yanlış parola denemeleri sınırlanır.
 */
class Api(private val ctx: Context, port: Int) : NanoHTTPD(port) {

    private val failures = ArrayDeque<Long>()

    override fun serve(s: IHTTPSession): Response = try {
        if (s.uri.startsWith("/api/")) api(s) else asset(s.uri)
    } catch (e: Exception) {
        json(500, JSONObject().put("error", e.message ?: e.javaClass.simpleName))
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

    private fun body(s: IHTTPSession): JSONObject {
        val files = HashMap<String, String>()
        s.parseBody(files)
        val raw = files["postData"] ?: return JSONObject()
        return try { JSONObject(raw) } catch (_: Exception) { JSONObject() }
    }

    private fun authed(s: IHTTPSession) = Store.validToken(s.headers["x-token"])

    private fun tooManyFailures(): Boolean = synchronized(failures) {
        val now = System.currentTimeMillis()
        while (failures.isNotEmpty() && now - failures.first() > 60_000) failures.removeFirst()
        failures.size >= 5
    }

    private fun recordFailure() = synchronized(failures) { failures.addLast(System.currentTimeMillis()) }

    // ---------- API ----------

    private fun api(s: IHTTPSession): Response {
        val path = s.uri
        val post = s.method == NanoHTTPD.Method.POST

        // Kimlik doğrulama uçları
        when (path) {
            "/api/auth/status" -> return json(200, JSONObject()
                .put("setup", Store.isSetup(ctx))
                .put("authed", authed(s))
                .put("local", isLoopback(s))
                .put("minPassword", Store.MIN_PASSWORD))
            "/api/auth/setup" -> {
                if (!post) return json(400, JSONObject().put("error", "POST gerekli"))
                if (Store.isSetup(ctx)) return json(403, JSONObject().put("error", "zaten kurulu"))
                if (!isLoopback(s)) return json(403, JSONObject().put("error", "ilk kurulum yalnızca telefondaki uygulamadan yapılabilir"))
                val pw = body(s).optString("password")
                if (pw.length < Store.MIN_PASSWORD) return json(400, JSONObject().put("error", "parola en az ${Store.MIN_PASSWORD} karakter olmalı"))
                Store.setPassword(ctx, pw)
                Catalog.onPasswordSet(ctx, pw) { Host.events.add(it) }
                return json(200, JSONObject().put("token", Store.newToken()))
            }
            "/api/auth/login" -> {
                if (!post) return json(400, JSONObject().put("error", "POST gerekli"))
                if (tooManyFailures()) return json(403, JSONObject().put("error", "çok fazla hatalı deneme, 1 dakika bekle"))
                val pw = body(s).optString("password")
                return if (Store.isSetup(ctx) && Store.verify(ctx, pw)) {
                    json(200, JSONObject().put("token", Store.newToken()))
                } else {
                    recordFailure()
                    json(401, JSONObject().put("error", "parola yanlış"))
                }
            }
        }

        if (!authed(s)) return json(401, JSONObject().put("error", "oturum gerekli"))

        when {
            path == "/api/state" -> return json(200, Stats.state(ctx))

            path == "/api/compat" -> {
                val cs = Compat.run(ctx, Host.panelUp, Host.anyRunning())
                val arr = JSONArray()
                cs.forEach { arr.put(JSONObject().put("name", it.name).put("ok", it.ok).put("detail", it.detail).put("critical", it.critical)) }
                return json(200, JSONObject()
                    .put("verdict", Compat.verdict(cs))
                    .put("checks", arr)
                    .put("oemGuide", Compat.oemGuideUrl().toString()))
            }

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
                return json(200, JSONObject().put("ok", true))
            }

            path == "/api/auth/password" && post -> {
                val pw = body(s).optString("password")
                if (pw.length < Store.MIN_PASSWORD) return json(400, JSONObject().put("error", "parola en az ${Store.MIN_PASSWORD} karakter olmalı"))
                val fb = Host.runners["filebrowser"]
                val wasRunning = fb?.wanted == true
                fb?.stop()
                Thread.sleep(1500)
                Store.setPassword(ctx, pw)
                Catalog.onPasswordSet(ctx, pw) { Host.events.add(it) }
                if (wasRunning) fb?.start()
                return json(200, JSONObject().put("token", Store.newToken()))
            }

            path.startsWith("/api/service/") -> {
                val parts = path.removePrefix("/api/service/").split('/')
                val r = Host.runners[parts.getOrNull(0) ?: ""] ?: return json(404, JSONObject().put("error", "servis yok"))
                when (parts.getOrNull(1)) {
                    "start" -> if (post) { Store.setEnabled(ctx, r.def.id, true); r.start() }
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
