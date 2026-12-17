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

    private val tokens = ConcurrentHashMap<String, Long>()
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
        tokens.clear() // parola değişince eski oturumlar geçersiz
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

    fun newToken(): String {
        val b = ByteArray(32).also { rng.nextBytes(it) }
        val t = b.joinToString("") { "%02x".format(it) }
        tokens[t] = System.currentTimeMillis() + TOKEN_TTL_MS
        return t
    }

    fun validToken(t: String?): Boolean {
        if (t == null) return false
        val exp = tokens[t] ?: return false
        if (exp < System.currentTimeMillis()) { tokens.remove(t); return false }
        return true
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
