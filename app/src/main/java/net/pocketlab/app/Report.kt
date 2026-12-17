package net.pocketlab.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.Uri
import android.os.Build

/** Cihaz uyumluluk raporu: topluluk listesine eklenebilecek sabit biçimde, kişisel veri içermeden. */
object Report {
    const val REPO = "Kleanty/PocketLab"

    fun exitReasons(ctx: Context): List<String> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        return try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5).map {
                "${reasonName(it.reason)} @ ${java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(it.timestamp))}"
            }
        } catch (_: Exception) { emptyList() }
    }

    private fun reasonName(r: Int) = when (r) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        else -> "KOD_$r"
    }

    /** Sabit anahtarlı, makine tarafından da okunabilir rapor. IP adresi ve cihaz seri numarası YOKTUR. */
    fun build(ctx: Context, checks: List<Check>, uptime: String, starts: Int): String = buildString {
        appendLine("pocketlab-report: 1")
        appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("abi: ${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("ram_mb: ${Compat.totalRamMb(ctx)}")
        appendLine("free_mb: ${Compat.freeStorageMb(ctx)}")
        appendLine("oem_slug: ${Compat.oemSlug() ?: "-"}")
        appendLine("uptime: $uptime")
        appendLine("process_starts: $starts")
        appendLine("verdict: ${Compat.verdict(checks)}")
        appendLine("checks:")
        checks.forEach { appendLine("  - ${if (it.ok) "OK  " else "FAIL"} ${it.name}: ${it.detail}") }
        appendLine("selftest:")
        SelfTest.run(ctx).forEach { appendLine("  - ${if (it.ok) "OK  " else "FAIL"} ${it.id}: ${it.detail}") }
        val exits = exitReasons(ctx)
        appendLine("recent_exit_reasons: ${if (exits.isEmpty()) "-" else exits.joinToString("; ")}")
    }

    /** Önceden doldurulmuş GitHub issue bağlantısı (URL uzunluğu sınırı için rapor kırpılır). */
    fun issueUri(report: String): Uri = Uri.parse("https://github.com/$REPO/issues/new").buildUpon()
        .appendQueryParameter("template", "device-report.yml")
        .appendQueryParameter("title", "[Cihaz] ${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE}")
        .appendQueryParameter("report", report.take(3500))
        .build()
}
