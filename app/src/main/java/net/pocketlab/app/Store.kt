package net.pocketlab.app

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/** Kalıcı ayarlar, parola özeti ve oturum belirteçleri. Parola asla düz metin saklanmaz. */
object Store {
    const val MIN_PASSWORD = 12
    private const val ITERATIONS = 100_000
    private const val TOKEN_TTL_MS = 7L * 24 * 3600 * 1000

    /** Açık oturum: herkese açık kısa kimlik (id) ile gizli belirteç (token) ayrıdır; listede yalnızca id görünür. */
    class Session(val id: String, val token: String, val role: String, val label: String, val ip: String,
                  val created: Long, @Volatile var lastSeen: Long, val expires: Long)

    private val sessions = ConcurrentHashMap<String, Session>()   // token -> oturum
    private val rng = SecureRandom()

    /** Her süreç başlangıcında yenilenen anahtar; yalnızca uygulamanın kendi WebView köprüsü bunu verir. */
    val localKey: String = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private fun p(ctx: Context): SharedPreferences = ctx.getSharedPreferences("pocketlab", Context.MODE_PRIVATE)

    fun isSetup(ctx: Context) = p(ctx).contains("pw_hash")

    private fun hash(pw: String, salt: ByteArray): ByteArray =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pw.toCharArray(), salt, ITERATIONS, 256)).encoded

    fun setPassword(ctx: Context, pw: String) {
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        p(ctx).edit()
            .putString("pw_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("pw_hash", Base64.encodeToString(hash(pw, salt), Base64.NO_WRAP))
            .apply()
        sessions.clear() // yönetici parolası değişince tüm oturumlar geçersiz
    }

    // ----- Normal kullanıcı (salt okunur + servis aç/kapat) parolası; isteğe bağlı -----
    fun userEnabled(ctx: Context) = p(ctx).contains("upw_hash")

    fun setUserPassword(ctx: Context, pw: String) {
        val salt = ByteArray(16).also { rng.nextBytes(it) }
        p(ctx).edit()
            .putString("upw_salt", Base64.encodeToString(salt, Base64.NO_WRAP))
            .putString("upw_hash", Base64.encodeToString(hash(pw, salt), Base64.NO_WRAP))
            .apply()
        sessions.values.filter { it.role == "user" }.forEach { sessions.remove(it.token) }
    }

    fun clearUserPassword(ctx: Context) {
        p(ctx).edit().remove("upw_salt").remove("upw_hash").apply()
        sessions.values.filter { it.role == "user" }.forEach { sessions.remove(it.token) }
    }

    private fun verifyUser(ctx: Context, pw: String): Boolean {
        val s = p(ctx).getString("upw_salt", null) ?: return false
        val h = p(ctx).getString("upw_hash", null) ?: return false
        return MessageDigest.isEqual(hash(pw, Base64.decode(s, Base64.NO_WRAP)), Base64.decode(h, Base64.NO_WRAP))
    }

    /** Parolaya karşılık gelen rol: "admin", "user" ya da null (yanlış). İki parola da denenir ki süre farkı rolü sızdırmasın. */
    fun verifyRole(ctx: Context, pw: String): String? {
        val a = verify(ctx, pw)
        val u = userEnabled(ctx) && verifyUser(ctx, pw)
        return if (a) "admin" else if (u) "user" else null
    }

    fun verify(ctx: Context, pw: String): Boolean {
        val s = p(ctx).getString("pw_salt", null) ?: return false
        val h = p(ctx).getString("pw_hash", null) ?: return false
        val calc = hash(pw, Base64.decode(s, Base64.NO_WRAP))
        return MessageDigest.isEqual(calc, Base64.decode(h, Base64.NO_WRAP))
    }

    /** Servislere verilen rastgele parola (okunabilir, belirsiz karakterler hariç). */
    fun randomPassword(len: Int = 16): String {
        val a = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"
        return (1..len).map { a[rng.nextInt(a.length)] }.joinToString("")
    }

    private fun hex(n: Int) = ByteArray(n).also { rng.nextBytes(it) }.joinToString("") { "%02x".format(it) }

    /** Yeni oturum açar; gizli belirteci döndürür. */
    fun newSession(role: String, label: String, ip: String): String {
        val now = System.currentTimeMillis()
        val t = hex(32)
        sessions[t] = Session(hex(4), t, role, label.take(60), ip, now, now, now + TOKEN_TTL_MS)
        return t
    }

    /** Geçerli oturumu döndürür (süresi dolmuşsa siler); son görülme zamanını günceller. */
    fun session(t: String?): Session? {
        if (t == null) return null
        val s = sessions[t] ?: return null
        val now = System.currentTimeMillis()
        if (s.expires < now) { sessions.remove(t); return null }
        s.lastSeen = now
        return s
    }

    fun listSessions(): List<Session> {
        val now = System.currentTimeMillis()
        sessions.values.filter { it.expires < now }.forEach { sessions.remove(it.token) }
        return sessions.values.sortedByDescending { it.lastSeen }
    }

    fun revoke(id: String): Boolean {
        val s = sessions.values.firstOrNull { it.id == id } ?: return false
        return sessions.remove(s.token) != null
    }

    fun revokeOthers(keepToken: String?): Int {
        val others = sessions.values.filter { it.token != keepToken }
        others.forEach { sessions.remove(it.token) }
        return others.size
    }

    fun autostart(ctx: Context) = p(ctx).getBoolean("autostart", true)
    fun setAutostart(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("autostart", v).apply()

    fun wizardDone(ctx: Context) = p(ctx).getBoolean("wizard_done", false)
    fun setWizardDone(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean("wizard_done", v).apply()

    fun enabled(ctx: Context, id: String) = p(ctx).getBoolean("enabled_$id", false)
    fun setEnabled(ctx: Context, id: String, v: Boolean) = p(ctx).edit().putBoolean("enabled_$id", v).apply()

    // Genel amaçlı ayar erişimi (uyarı ayarları vb.)
    fun getInt(ctx: Context, k: String, def: Int) = p(ctx).getInt(k, def)
    fun putInt(ctx: Context, k: String, v: Int) = p(ctx).edit().putInt(k, v).apply()
    fun getBool(ctx: Context, k: String, def: Boolean) = p(ctx).getBoolean(k, def)
    fun putBool(ctx: Context, k: String, v: Boolean) = p(ctx).edit().putBoolean(k, v).apply()
    fun getStr(ctx: Context, k: String, def: String) = p(ctx).getString(k, def) ?: def
    fun putStr(ctx: Context, k: String, v: String) = p(ctx).edit().putString(k, v).apply()

    // Tek kullanımlık, kısa ömürlü indirme biletleri (tarayıcı bağlantısı başlık gönderemediği için)
    private val tickets = ConcurrentHashMap<String, Long>()

    fun newTicket(): String {
        val b = ByteArray(16).also { rng.nextBytes(it) }
        val t = b.joinToString("") { "%02x".format(it) }
        tickets[t] = System.currentTimeMillis() + 60_000
        return t
    }

    /** Bileti doğrular ve tüketir. */
    fun useTicket(t: String?): Boolean {
        if (t == null) return false
        val exp = tickets.remove(t) ?: return false
        return exp >= System.currentTimeMillis()
    }

    fun savedPid(ctx: Context, id: String) = p(ctx).getInt("pid_$id", -1)
    fun setSavedPid(ctx: Context, id: String, pid: Int) = p(ctx).edit().putInt("pid_$id", pid).apply()
}
