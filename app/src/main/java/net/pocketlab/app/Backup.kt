package net.pocketlab.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Yedekleme (.plbk). İçerik: share klasörü + servis veri klasörleri, her dosyanın SHA-256'sı manifest.json'da.
 * Şifreli biçim: "PLBK1" + tuz(16) + iv(16) + AES-256-CTR(zip) + HMAC-SHA256(32). Anahtarlar parolada PBKDF2 ile türetilir.
 * Geri yüklemeden önce HMAC ve tüm SHA-256'lar doğrulanır; mevcut veri silinmez, restore-undo/ altına taşınır.
 * File Browser veritabanı (parola özeti içerir) ve Syncthing dizin veritabanı (yeniden üretilebilir) yedeğe girmez.
 */
object Backup {
    private const val MAGIC = "PLBK1"
    private const val HEADER = 5 + 16 + 16
    private val rng = SecureRandom()

    class Info(val name: String, val file: File, val encrypted: Boolean, val where: String)

    private val statusLock = Any()
    @Volatile private var status = JSONObject().put("state", "idle")

    fun dir(ctx: Context) = File(ctx.filesDir, "backups").apply { mkdirs() }

    private fun isEncrypted(f: File): Boolean = try {
        FileInputStream(f).use { val b = ByteArray(5); it.read(b) == 5 && String(b) == MAGIC }
    } catch (_: Exception) { false }

    /** Yedek klasörü + share kökündeki .plbk dosyaları (başka telefondan File Browser ile atılanlar). */
    fun list(ctx: Context): List<Info> {
        val out = ArrayList<Info>()
        dir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".plbk") }?.forEach { out.add(Info(it.name, it, isEncrypted(it), "backups")) }
        Catalog.shareDir(ctx).listFiles { f -> f.isFile && f.name.endsWith(".plbk") }?.forEach { out.add(Info(it.name, it, isEncrypted(it), "share")) }
        return out.sortedByDescending { it.file.lastModified() }
    }

    fun find(ctx: Context, name: String): Info? = list(ctx).firstOrNull { it.name == name }

    fun listJson(ctx: Context): JSONObject {
        val arr = JSONArray()
        list(ctx).forEach {
            arr.put(JSONObject().put("name", it.name).put("size", it.file.length()).put("time", it.file.lastModified())
                .put("encrypted", it.encrypted).put("where", it.where))
        }
        return JSONObject().put("backups", arr).put("status", status)
    }

    /** Tek seferde bir işlem: arka plan iş parçacığında çalıştırır; sonucu status ile bildirir. */
    fun launch(op: String, block: () -> String): Boolean {
        synchronized(statusLock) {
            if (status.optString("state") == "running") return false
            status = JSONObject().put("state", "running").put("op", op)
        }
        Thread {
            val res = try {
                JSONObject().put("state", "done").put("op", op).put("message", block())
            } catch (e: Exception) {
                JSONObject().put("state", "error").put("op", op).put("message", e.message ?: e.javaClass.simpleName)
            }
            Host.events.add("yedek ($op): ${res.optString("state")} ${res.optString("message")}")
            synchronized(statusLock) { status = res }
        }.also { it.isDaemon = true; it.name = "backup-$op"; it.start() }
        return true
    }

    // ---------- oluşturma ----------

    private fun keys(pw: String, salt: ByteArray): Pair<ByteArray, ByteArray> {
        val k = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pw.toCharArray(), salt, 100_000, 512)).encoded
        return k.copyOfRange(0, 32) to k.copyOfRange(32, 64)
    }

    private class MacOut(val o: OutputStream, val mac: Mac) : OutputStream() {
        override fun write(b: Int) { mac.update(b.toByte()); o.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { mac.update(b, off, len); o.write(b, off, len) }
        override fun flush() = o.flush()
        override fun close() = o.flush()   // altta yatan dosyayı biz kapatırız (MAC sonda eklenecek)
    }

    private fun excluded(rel: String): Boolean =
        rel == "svc/filebrowser/filebrowser.db" || rel.endsWith(".plbk") ||
            (rel.startsWith("svc/syncthing/") && rel.split('/').any { it.startsWith("index") })

    private fun entries(ctx: Context): List<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        fun walk(root: File, prefix: String) {
            root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
                .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
                .forEach { f ->
                    val rel = prefix + "/" + f.relativeTo(root).path.replace(File.separatorChar, '/')
                    if (!excluded(rel)) out.add(rel to f)
                }
        }
        walk(Catalog.shareDir(ctx), "share")
        Catalog.all.forEach { walk(Catalog.dataDir(ctx, it), "svc/${it.id}") }
        return out
    }

    /** Yedek oluşturur; dosya adını döndürür. password boşsa şifresiz ZIP. */
    fun create(ctx: Context, password: String?): String {
        val stopped = Host.runners.values.filter { it.def.id == "syncthing" && it.wanted }   // tutarlı yapılandırma için kısa süre durdur
        stopped.forEach { it.stop() }
        if (stopped.isNotEmpty()) Thread.sleep(2500)
        val name = "pocketlab-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".plbk"
        val tmp = File(dir(ctx), "$name.tmp")
        val dest = File(dir(ctx), name)
        try {
            val raw = FileOutputStream(tmp)
            var mac: Mac? = null
            var sink: OutputStream = raw
            if (!password.isNullOrEmpty()) {
                val salt = ByteArray(16).also { rng.nextBytes(it) }
                val iv = ByteArray(16).also { rng.nextBytes(it) }
                val (encKey, macKey) = keys(password, salt)
                mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(macKey, "HmacSHA256")) }
                val header = MAGIC.toByteArray() + salt + iv
                raw.write(header); mac.update(header)
                val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(encKey, "AES"), IvParameterSpec(iv)) }
                sink = CipherOutputStream(MacOut(raw, mac), cipher)
            }
            val files = JSONObject()
            ZipOutputStream(BufferedOutputStream(sink)).use { z ->
                val buf = ByteArray(65536)
                for ((rel, f) in entries(ctx)) {
                    val md = MessageDigest.getInstance("SHA-256")
                    var n = 0L
                    z.putNextEntry(ZipEntry(rel))
                    f.inputStream().use { ins ->
                        while (true) {
                            val r = ins.read(buf)
                            if (r < 0) break
                            md.update(buf, 0, r); z.write(buf, 0, r); n += r
                        }
                    }
                    z.closeEntry()
                    files.put(rel, JSONObject().put("sha256", md.digest().joinToString("") { "%02x".format(it) }).put("size", n))
                }
                z.putNextEntry(ZipEntry("manifest.json"))
                z.write(JSONObject().put("format", 1).put("time", System.currentTimeMillis()).put("files", files).toString().toByteArray())
                z.closeEntry()
            }
            if (mac != null) raw.write(mac.doFinal())
            raw.close()
            if (!tmp.renameTo(dest)) throw IOException("yedek dosyası yazılamadı")
            return name
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            stopped.forEach { it.start() }
        }
    }

    // ---------- doğrulama ve geri yükleme ----------

    /** Şifreliyse çözüp geçici ZIP'e koyar; HMAC doğrulanmadan çıktı kullanılmaz. Şifresizse dosyanın kendisini döndürür. */
    private fun openPlain(ctx: Context, f: File, password: String?): File {
        if (!isEncrypted(f)) return f
        if (password.isNullOrEmpty()) throw SecurityException("bu yedek şifreli: parola gerekli")
        if (f.length() < HEADER + 32) throw IOException("yedek dosyası bozuk (çok kısa)")
        val tmp = File(ctx.cacheDir, "restore.zip")
        DataInputStream(BufferedInputStream(FileInputStream(f))).use { ins ->
            val header = ByteArray(HEADER); ins.readFully(header)
            val salt = header.copyOfRange(5, 21); val iv = header.copyOfRange(21, 37)
            val (encKey, macKey) = keys(password, salt)
            val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(macKey, "HmacSHA256")); update(header) }
            val cipher = Cipher.getInstance("AES/CTR/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(encKey, "AES"), IvParameterSpec(iv)) }
            var remaining = f.length() - HEADER - 32
            val buf = ByteArray(65536)
            FileOutputStream(tmp).use { out ->
                while (remaining > 0) {
                    val r = ins.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
                    if (r < 0) throw IOException("yedek dosyası kısa")
                    mac.update(buf, 0, r)
                    cipher.update(buf, 0, r)?.let { out.write(it) }
                    remaining -= r
                }
                out.write(cipher.doFinal())
            }
            val trailer = ByteArray(32); ins.readFully(trailer)
            if (!MessageDigest.isEqual(mac.doFinal(), trailer)) { tmp.delete(); throw SecurityException("parola yanlış veya yedek bozulmuş") }
        }
        return tmp
    }

    private fun safeName(n: String) = !n.startsWith("/") && !n.contains("..") && (n.startsWith("share/") || n.startsWith("svc/"))

    private fun verifyZip(zf: File): Int {
        ZipFile(zf).use { z ->
            val me = z.getEntry("manifest.json") ?: throw IOException("manifest.json yok: PocketLab yedeği değil")
            val files = JSONObject(z.getInputStream(me).bufferedReader().readText()).getJSONObject("files")
            var count = 0
            val buf = ByteArray(65536)
            for (e in z.entries()) {
                if (e.name == "manifest.json" || e.isDirectory) continue
                if (!safeName(e.name)) throw IOException("güvensiz yol: ${e.name}")
                val want = files.optJSONObject(e.name) ?: throw IOException("manifestte olmayan dosya: ${e.name}")
                val md = MessageDigest.getInstance("SHA-256")
                z.getInputStream(e).use { ins -> while (true) { val r = ins.read(buf); if (r < 0) break; md.update(buf, 0, r) } }
                if (md.digest().joinToString("") { "%02x".format(it) } != want.getString("sha256")) throw IOException("SHA-256 uyuşmuyor: ${e.name}")
                count++
            }
            if (count != files.length()) throw IOException("yedekte eksik dosya var (${files.length() - count})")
            return count
        }
    }

    fun verify(ctx: Context, info: Info, password: String?): String {
        val zf = openPlain(ctx, info.file, password)
        try { return "${verifyZip(zf)} dosya doğrulandı" } finally { if (zf != info.file) zf.delete() }
    }

    fun restore(ctx: Context, info: Info, password: String?): String {
        val zf = openPlain(ctx, info.file, password)
        val running = Host.runners.values.filter { it.wanted }
        try {
            val n = verifyZip(zf)                                  // hiçbir şeye dokunmadan önce tam doğrulama
            running.forEach { it.stop() }
            Thread.sleep(2500)
            val staging = File(ctx.filesDir, "restore-staging").apply { deleteRecursively(); mkdirs() }
            val root = staging.canonicalPath + File.separator
            ZipFile(zf).use { z ->
                for (e in z.entries()) {
                    if (e.name == "manifest.json" || e.isDirectory) continue
                    val out = File(staging, e.name)
                    if (!out.canonicalPath.startsWith(root)) throw IOException("güvensiz yol: ${e.name}")
                    out.parentFile?.mkdirs()
                    z.getInputStream(e).use { ins -> out.outputStream().use { ins.copyTo(it) } }
                }
            }
            val undo = File(ctx.filesDir, "restore-undo/" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())).apply { mkdirs() }
            for (part in listOf("share") + Catalog.all.map { "svc/${it.id}" }) {
                val src = File(staging, part)
                if (!src.isDirectory) continue
                val cur = File(ctx.filesDir, part)
                if (cur.exists()) {
                    File(undo, part).parentFile?.mkdirs()
                    if (!cur.renameTo(File(undo, part))) throw IOException("mevcut veri taşınamadı: $part")
                }
                cur.parentFile?.mkdirs()
                if (!src.renameTo(cur)) throw IOException("yedek yerine konamadı: $part")
            }
            staging.deleteRecursively()
            return "$n dosya geri yüklendi; önceki veri restore-undo/ altında saklandı"
        } finally {
            running.forEach { it.start() }
            if (zf != info.file) zf.delete()
        }
    }

    fun delete(info: Info): Boolean = info.where == "backups" && info.file.delete()
}
