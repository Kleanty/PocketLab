package net.pocketlab.app

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Zamanlanmış yedek (günlük/haftalık), saklama sınırı ve isteğe bağlı uzak WebDAV hedefi
 * (başka bir PocketLab telefonundaki Dufs, Nextcloud vb.). Parolalar API'ye asla geri verilmez.
 * Zamanlanmış yedeğin şifre parolası, otomatik çalışabilmesi için uygulamaya özel alanda saklanır.
 */
object BackupSchedule {
    private const val HOUR = 3600_000L

    private fun str(ctx: Context, k: String) = Store.getStr(ctx, k, "")

    fun configJson(ctx: Context): JSONObject = JSONObject()
        .put("schedule", Store.getStr(ctx, "backup_sched", "off"))
        .put("keep", Store.getInt(ctx, "backup_keep", 5))
        .put("hasPassword", str(ctx, "backup_pw").isNotEmpty())
        .put("davUrl", str(ctx, "backup_dav_url"))
        .put("davUser", str(ctx, "backup_dav_user"))
        .put("hasDavPassword", str(ctx, "backup_dav_pw").isNotEmpty())
        .put("last", str(ctx, "backup_last").toLongOrNull() ?: 0L)

    /** Hata varsa açıklamasını, yoksa null döndürür. */
    fun setConfig(ctx: Context, b: JSONObject): String? {
        if (b.has("schedule") && b.getString("schedule") !in setOf("off", "daily", "weekly")) return "geçersiz zamanlama"
        if (b.has("keep") && b.getInt("keep") !in 1..50) return "saklanacak yedek sayısı 1-50 olmalı"
        if (b.has("password") && b.getString("password").isNotEmpty() && b.getString("password").length < 8) return "yedek parolası en az 8 karakter olmalı"
        if (b.has("davUrl")) {
            val u = b.getString("davUrl").trim()
            if (u.isNotEmpty() && !allowedDavUrl(u)) return "WebDAV adresi https:// olmalı (http:// yalnızca yerel ağ adresleri için)"
        }
        if (b.has("schedule")) Store.putStr(ctx, "backup_sched", b.getString("schedule"))
        if (b.has("keep")) Store.putInt(ctx, "backup_keep", b.getInt("keep"))
        if (b.has("password")) Store.putStr(ctx, "backup_pw", b.getString("password"))
        if (b.has("davUrl")) Store.putStr(ctx, "backup_dav_url", b.getString("davUrl").trim())
        if (b.has("davUser")) Store.putStr(ctx, "backup_dav_user", b.getString("davUser"))
        if (b.has("davPassword")) Store.putStr(ctx, "backup_dav_pw", b.getString("davPassword"))
        return null
    }

    /** Basic kimlik doğrulama düz HTTP'de dinlenebilir: http yalnızca yerel ağ/localhost adreslerine izinli. */
    private fun allowedDavUrl(u: String): Boolean {
        val url = try { URL(u) } catch (_: Exception) { return false }
        if (url.protocol == "https") return true
        if (url.protocol != "http") return false
        val h = url.host
        return h == "localhost" || h.endsWith(".local") || Regex("^(10\\.|192\\.168\\.|127\\.|172\\.(1[6-9]|2\\d|3[01])\\.)").containsMatchIn(h)
    }

    fun davConfigured(ctx: Context) = str(ctx, "backup_dav_url").isNotEmpty()

    fun upload(ctx: Context, info: Backup.Info): String {
        val base = str(ctx, "backup_dav_url").trimEnd('/')
        val c = URL("$base/${info.name}").openConnection() as HttpURLConnection
        try {
            c.requestMethod = "PUT"; c.doOutput = true
            c.connectTimeout = 15_000; c.readTimeout = 120_000
            c.setFixedLengthStreamingMode(info.file.length())
            val user = str(ctx, "backup_dav_user")
            if (user.isNotEmpty()) c.setRequestProperty("Authorization", "Basic " +
                Base64.encodeToString("$user:${str(ctx, "backup_dav_pw")}".toByteArray(), Base64.NO_WRAP))
            info.file.inputStream().use { ins -> c.outputStream.use { ins.copyTo(it) } }
            val code = c.responseCode
            if (code !in 200..299) throw IOException("uzak sunucu yanıtı: $code")
            return "${info.name} uzak hedefe yüklendi"
        } finally { c.disconnect() }
    }

    private fun retention(ctx: Context) {
        val keep = Store.getInt(ctx, "backup_keep", 5)
        Backup.dir(ctx).listFiles { f -> f.isFile && f.name.startsWith("pocketlab-") && f.name.endsWith(".plbk") }
            ?.sortedByDescending { it.lastModified() }?.drop(keep)?.forEach { it.delete() }
    }

    /** Dakikada bir çağrılır: zamanı gelmişse yedek alır, saklama sınırını uygular, varsa uzak hedefe yükler. */
    fun tick(ctx: Context) {
        val every = when (Store.getStr(ctx, "backup_sched", "off")) { "daily" -> 24 * HOUR; "weekly" -> 7 * 24 * HOUR; else -> return }
        if (!Store.isSetup(ctx)) return
        val now = System.currentTimeMillis()
        if (now - (str(ctx, "backup_last").toLongOrNull() ?: 0L) < every) return
        if (now - (str(ctx, "backup_try").toLongOrNull() ?: 0L) < HOUR) return    // başarısızsa en geç saatte bir yeniden dene
        Store.putStr(ctx, "backup_try", now.toString())
        Backup.launch("zamanlanmış") {
            val name = Backup.create(ctx, str(ctx, "backup_pw").ifEmpty { null })
            retention(ctx)
            var msg = name
            if (davConfigured(ctx)) Backup.find(ctx, name)?.let { msg += "; " + upload(ctx, it) }
            Store.putStr(ctx, "backup_last", System.currentTimeMillis().toString())
            msg
        }
    }
}
