package net.pocketlab.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** GitHub Releases'te daha yeni bir sürüm var mı diye bakar (ön sürümler dahil). Kapatılabilir; başka veri göndermez. */
object Updates {
    @Volatile var latest: String? = null
    @Volatile var url: String? = null
    @Volatile var checkedAt = 0L
    private var thread: Thread? = null

    fun enabled(ctx: Context) = Store.getBool(ctx, "upd_check", true)

    fun currentVersion(ctx: Context): String = try {
        ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "0"
    } catch (_: Exception) { "0" }

    /** "v0.2.1-beta" -> [0,2,1]. Sayısal olmayan parçalar 0 sayılır. */
    fun parse(v: String): List<Int> =
        v.trim().removePrefix("v").substringBefore('-').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }

    fun isNewer(candidate: String, current: String): Boolean {
        val a = parse(candidate); val b = parse(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    fun available(ctx: Context): Boolean {
        val l = latest ?: return false
        return enabled(ctx) && isNewer(l, currentVersion(ctx))
    }

    fun start(ctx: Context) {
        if (thread != null) return
        val app = ctx.applicationContext
        thread = Thread {
            while (true) {
                if (enabled(app)) checkNow()
                try { Thread.sleep(12 * 3600_000L) } catch (_: InterruptedException) { break }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    fun stop() { thread?.interrupt(); thread = null }

    private fun checkNow() {
        try {
            val c = URL("https://api.github.com/repos/${Report.REPO}/releases?per_page=1").openConnection() as HttpURLConnection
            c.connectTimeout = 10_000; c.readTimeout = 10_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            if (c.responseCode == 200) {
                val arr = JSONArray(c.inputStream.bufferedReader().readText())
                if (arr.length() > 0) {
                    val o: JSONObject = arr.getJSONObject(0)
                    latest = o.optString("tag_name").ifEmpty { null }
                    url = o.optString("html_url").ifEmpty { null }
                }
            }
            checkedAt = System.currentTimeMillis()
            c.disconnect()
        } catch (_: Exception) {
            // Ağ yoksa sessizce geç; 12 saat sonra tekrar denenir.
        }
    }
}
