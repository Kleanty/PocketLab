package net.pocketlab.app

import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import android.os.StatFs
import java.io.File
import java.util.Locale

/** Bir uyumluluk kontrolünün sonucu. [critical] true ise başarısızlık sunucu olmayı engeller. */
data class Check(val name: String, val ok: Boolean, val detail: String, val critical: Boolean = true)

object Compat {
    const val MIN_SDK = 28
    const val MIN_RAM_MB = 1800L          // "2 GB" telefonlar genelde ~1,8 GB raporlar
    const val MIN_FREE_MB = 1024L
    val SUPPORTED_ABIS = setOf("arm64-v8a", "armeabi-v7a")

    fun totalRamMb(ctx: Context): Long {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.totalMem / (1024 * 1024)
    }

    fun freeStorageMb(ctx: Context): Long = try {
        StatFs(ctx.filesDir.absolutePath).availableBytes / (1024 * 1024)
    } catch (_: Exception) { -1 }

    fun wifiIp(ctx: Context): String? = try {
        @Suppress("DEPRECATION")
        val ip = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo.ipAddress
        if (ip == 0) null else "%d.%d.%d.%d".format(ip and 0xff, (ip shr 8) and 0xff, (ip shr 16) and 0xff, (ip shr 24) and 0xff)
    } catch (_: Exception) { null }

    fun run(ctx: Context, panelUp: Boolean, anyServiceUp: Boolean): List<Check> {
        val ram = totalRamMb(ctx)
        val free = freeStorageMb(ctx)
        val abi = Build.SUPPORTED_ABIS.firstOrNull { it in SUPPORTED_ABIS }
        val missing = Catalog.all.filter { !Catalog.bin(ctx, it).let { b -> b.exists() && b.canExecute() } }.map { it.name }
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ip = wifiIp(ctx)
        return listOf(
            Check("Android sürümü", Build.VERSION.SDK_INT >= MIN_SDK,
                "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), en az 9 (API $MIN_SDK) gerekir"),
            Check("İşlemci mimarisi", abi != null,
                "Cihaz: ${Build.SUPPORTED_ABIS.joinToString()}; desteklenen: arm64-v8a, armeabi-v7a"),
            Check("RAM", ram >= MIN_RAM_MB, "$ram MB (en az 2 GB önerilir)", critical = false),
            Check("Boş alan", free < 0 || free >= MIN_FREE_MB, "${if (free < 0) "?" else "$free MB"} (en az 1 GB önerilir)", critical = false),
            Check("Servis ikilileri", missing.isEmpty(),
                if (missing.isEmpty()) "${Catalog.all.size} servisin ikilisi var ve çalıştırılabilir" else "Eksik veya çalıştırılamaz: ${missing.joinToString()}"),
            Check("Pil muafiyeti", pm.isIgnoringBatteryOptimizations(ctx.packageName),
                "Verilmezse Android servisi uyku sırasında kapatır"),
            Check("Bildirim izni", nm.areNotificationsEnabled(),
                "Ön plan servisinin bildirimi görünmezse bazı sürümlerde servis susturulur", critical = false),
            // Not: ayrıntıya IP adresi yazılmaz; bu metin paylaşılan rapora girer.
            Check("Wi-Fi bağlantısı", ip != null, if (ip != null) "bağlı" else "Wi-Fi IP yok; sunucuya yerel ağdan erişilemez", critical = false),
            Check("Panel sunucusu", panelUp, if (panelUp) "çalışıyor" else "başlatılamadı (8765 portu dolu olabilir)"),
            Check("Servisler", anyServiceUp, if (anyServiceUp) "en az bir servis çalışıyor" else "çalışan servis yok", critical = false)
        )
    }

    /** Genel sonuç: kritik kontrollerin hepsi geçtiyse uygun. */
    fun verdict(checks: List<Check>): String = when {
        checks.any { it.critical && !it.ok } -> "UYGUN DEĞİL / EKSİK AYAR VAR"
        checks.any { !it.ok } -> "UYGUN (bazı öneriler var)"
        else -> "UYGUN"
    }

    // --- Üretici (OEM) ipuçları: dontkillmyapp.com sayfalarına yönlendirir ---

    private val OEM_SLUGS = mapOf(
        "xiaomi" to "xiaomi", "redmi" to "xiaomi", "poco" to "xiaomi",
        "huawei" to "huawei", "honor" to "huawei",
        "oppo" to "oppo", "realme" to "realme", "vivo" to "vivo",
        "oneplus" to "oneplus", "samsung" to "samsung",
        "asus" to "asus", "lenovo" to "lenovo", "motorola" to "motorola",
        "nokia" to "nokia", "hmd global" to "nokia", "sony" to "sony",
        "tecno" to "tecno", "infinix" to "tecno", "itel" to "tecno",
        "meizu" to "meizu", "google" to "google"
    )

    fun oemSlug(): String? {
        val m = Build.MANUFACTURER.lowercase(Locale.ROOT)
        return OEM_SLUGS.entries.firstOrNull { m.contains(it.key) }?.value
    }

    fun oemGuideUrl(): Uri = Uri.parse("https://dontkillmyapp.com/" + (oemSlug() ?: ""))
}
