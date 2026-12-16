package net.pocketlab.spike

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.text.format.Formatter
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.Executors

/** Faz 0 durum ekranı: çalışma süresi, yeniden başlatma sayısı, HTTP yanıtı, günlük. Kasıtlı olarak sade. */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var logView: TextView
    private val ui = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var httpOk = false

    private val tick = object : Runnable {
        override fun run() {
            io.execute { httpOk = SpikeService.running && Probe.httpOk(SpikeService.PORT) }
            render()
            ui.postDelayed(this, 2000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32, 32, 32, 32) }
        status = TextView(this).apply { textSize = 15f; typeface = android.graphics.Typeface.MONOSPACE }
        logView = TextView(this).apply { textSize = 11f; typeface = android.graphics.Typeface.MONOSPACE }

        fun button(label: String, action: () -> Unit) = Button(this).apply {
            text = label; isAllCaps = false
            setOnClickListener { action() }
        }

        val row1 = LinearLayout(this).apply { gravity = Gravity.CENTER }
        row1.addView(button("Başlat") { startForegroundService(Intent(this, SpikeService::class.java)) })
        row1.addView(button("Durdur") { startService(Intent(this, SpikeService::class.java).setAction(SpikeService.ACTION_STOP)) })
        val row2 = LinearLayout(this).apply { gravity = Gravity.CENTER }
        row2.addView(button("Pil muafiyeti") { askBatteryExemption() })
        row2.addView(button("Raporu kopyala") { copyReport() })
        val row3 = LinearLayout(this).apply { gravity = Gravity.CENTER }
        row3.addView(button("Marka rehberi") { openUrl(Compat.oemGuideUrl()) })
        row3.addView(button("Raporu GitHub'da paylaş") { openUrl(Report.issueUri(currentReport())) })

        root.addView(status); root.addView(row1); root.addView(row2); root.addView(row3)
        root.addView(ScrollView(this).apply { addView(logView) })
        setContentView(root)
    }

    override fun onResume() { super.onResume(); ui.post(tick) }
    override fun onPause() { super.onPause(); ui.removeCallbacks(tick) }

    private fun ip(): String = try {
        @Suppress("DEPRECATION")
        val ipInt = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).connectionInfo.ipAddress
        if (ipInt == 0) "(Wi-Fi IP yok)" else Formatter.formatIpAddress(ipInt)
    } catch (_: Exception) { "?" }

    private fun batteryExempt(): Boolean =
        (getSystemService(POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(packageName)

    private fun uptimeText(): String {
        val start = SpikeService.prefs(this).getLong("sessionStart", 0)
        return if (start == 0L) "-" else formatDuration(System.currentTimeMillis() - start)
    }

    private fun checks() = Compat.run(this, httpOk, SpikeService.running)

    private fun currentReport(): String =
        Report.build(this, checks(), uptimeText(), SpikeService.prefs(this).getInt("starts", 0))

    private fun render() {
        val p = SpikeService.prefs(this)
        val cs = checks()
        status.text = buildString {
            appendLine("PocketLab Faz 0.5")
            appendLine("Cihaz: ${Build.MANUFACTURER} ${Build.MODEL}")
            appendLine("Sonuç: ${Compat.verdict(cs)}")
            cs.forEach { appendLine("${if (it.ok) "✓" else if (it.critical) "✗" else "!"} ${it.name}: ${it.detail}") }
            appendLine()
            appendLine("Servis: ${if (SpikeService.running) "ÇALIŞIYOR" else "kapalı"}   Süreç: ${if (SpikeService.childAlive) "canlı" else "yok"}")
            appendLine("Adres: http://${ip()}:${SpikeService.PORT}")
            appendLine("Toplam çalışma süresi: ${uptimeText()}")
            appendLine("Süreç başlatma sayısı: ${p.getInt("starts", 0)}  (1'den fazlaysa öldü demektir)")
            p.getString("lastError", null)?.let { appendLine("Son hata: $it") }
        }
        val f = SpikeService.logFile(this)
        logView.text = if (f.exists()) f.readLines().takeLast(40).joinToString("\n") else "(günlük boş)"
    }

    private fun formatDuration(ms: Long): String {
        val s = ms / 1000
        return "%dg %02ds %02ddk".format(s / 86400, (s % 86400) / 3600, (s % 3600) / 60)
    }

    private fun askBatteryExemption() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun copyReport() {
        val f = SpikeService.logFile(this)
        val text = currentReport() + "\n--- günlük ---\n" + (if (f.exists()) f.readText().takeLast(6000) else "")
        (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("pocketlab", text))
        Toast.makeText(this, "Rapor panoya kopyalandı", Toast.LENGTH_SHORT).show()
    }

    private fun openUrl(uri: Uri) {
        try { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        catch (_: Exception) { Toast.makeText(this, "Tarayıcı açılamadı", Toast.LENGTH_SHORT).show() }
    }
}
