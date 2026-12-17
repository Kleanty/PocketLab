package net.pocketlab.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Cihaz öz testi: her servis ikilisini sürüm argümanıyla gerçekten çalıştırır. Böylece Android'in çalıştırma
 * kısıtları (W^X, SELinux, uyumsuz mimari) kullanıcı servisi açmadan önce, kanıtlı biçimde görünür.
 */
object SelfTest {
    class Result(val id: String, val ok: Boolean, val detail: String)

    fun run(ctx: Context): List<Result> = Catalog.all.map { d ->
        val bin = Catalog.bin(ctx, d)
        when {
            !bin.exists() -> Result(d.id, false, "ikili yok (bu mimari için pakette değil)")
            !bin.canExecute() -> Result(d.id, false, "çalıştırma izni yok")
            else -> try {
                val pb = ProcessBuilder(listOf(bin.absolutePath) + d.versionArgs).directory(Catalog.dataDir(ctx, d)).redirectErrorStream(true)
                pb.environment().putAll(Catalog.env(ctx, d))
                val p = pb.start()
                try { p.outputStream.close() } catch (_: Exception) {}
                val done = p.waitFor(8, TimeUnit.SECONDS)
                if (!done) { p.destroyForcibly(); Result(d.id, false, "8 sn içinde yanıt vermedi") }
                else {
                    val out = p.inputStream.bufferedReader().readText().lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                    if (p.exitValue() == 0) Result(d.id, true, out.take(80).ifEmpty { "çalıştı" })
                    else Result(d.id, false, "çıkış kodu ${p.exitValue()}: ${out.take(80)}")
                }
            } catch (e: Exception) {
                Result(d.id, false, "başlatılamadı: ${e.javaClass.simpleName}: ${(e.message ?: "").take(80)}")
            }
        }
    }

    fun toJson(r: List<Result>): JSONArray {
        val a = JSONArray(); r.forEach { a.put(JSONObject().put("id", it.id).put("ok", it.ok).put("detail", it.detail)) }; return a
    }
}
