package net.pocketlab.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * RAM, pil sıcaklığı, servis CPU ve pil geçmişi.
 * - Son ~1 saat: 15 sn aralıklı ham örnekler (bellekte).
 * - Son 30 gün: 5 dakikalık ortalamalar, filesDir/history.csv içinde kalıcı (en çok ~8640 satır, yaklaşık 300 KB).
 *   Böylece uygulama yeniden başlasa da 24 saat / 7 gün / 30 gün grafikleri korunur.
 */
object History {
    private const val CAP = 240
    private const val PER_BUCKET = 20            // 20 x 15 sn = 5 dk
    private const val LONG_CAP = 8640            // 30 gün
    private const val DAY_MS = 24L * 3600 * 1000
    private class Pt(val t: Long, val ram: Int, val temp: Double, val cpu: Double, val bat: Int)
    private val pts = ArrayDeque<Pt>()
    private val long = ArrayDeque<Pt>()
    private val bucket = ArrayList<Pt>()
    private var loaded = false
    private var fileLines = 0

    private fun file(ctx: Context) = java.io.File(ctx.filesDir, "history.csv")

    private fun load(ctx: Context) {
        loaded = true
        try {
            val cutoff = System.currentTimeMillis() - 30 * DAY_MS
            file(ctx).forEachLine { l ->
                val f = l.split(',')
                if (f.size == 5) {
                    val p = Pt(f[0].toLong(), f[1].toInt(), f[2].toDouble(), f[3].toDouble(), f[4].toInt())
                    if (p.t >= cutoff) long.addLast(p)
                }
            }
            while (long.size > LONG_CAP) long.removeFirst()
            fileLines = long.size
        } catch (_: Exception) {}
    }

    private fun persist(ctx: Context, p: Pt) {
        try {
            long.addLast(p); if (long.size > LONG_CAP) long.removeFirst()
            if (fileLines >= LONG_CAP + 500) {      // dosya şişmesin: bellekteki son 30 günle yeniden yaz
                file(ctx).writeText(long.joinToString("") { line(it) }); fileLines = long.size
            } else { file(ctx).appendText(line(p)); fileLines++ }
        } catch (_: Exception) {}
    }

    private fun line(p: Pt) = "${p.t},${p.ram},${p.temp},${p.cpu},${p.bat}\n"

    @Synchronized fun sample(ctx: Context) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val ram = if (mi.totalMem > 0) (100 - mi.availMem * 100 / mi.totalMem).toInt() else 0
        val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1) / 10.0
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val cpu = Host.runners.values.sumOf { it.cpuPct }
        if (pts.size >= CAP) pts.removeFirst()
        val pt = Pt(System.currentTimeMillis(), ram, temp, Math.round(cpu * 10) / 10.0, level)
        pts.addLast(pt)
        if (!loaded) load(ctx)
        bucket.add(pt)
        if (bucket.size >= PER_BUCKET) { persist(ctx, avg(bucket)); bucket.clear() }
    }

    private fun avg(l: List<Pt>) = Pt(l.last().t, l.map { it.ram }.average().toInt(),
        Math.round(l.map { it.temp }.average() * 10) / 10.0, Math.round(l.map { it.cpu }.average() * 10) / 10.0,
        l.map { it.bat }.average().toInt())

    /** range: "1h" (varsayılan, 15 sn ham), "24h", "7d", "30d" (5 dk ortalamalar, en çok ~288 noktaya indirgenir). */
    @Synchronized fun toJson(range: String = "1h"): JSONObject {
        val ram = JSONArray(); val temp = JSONArray(); val cpu = JSONArray(); val bat = JSONArray()
        val windowMs = when (range) { "24h" -> DAY_MS; "7d" -> 7 * DAY_MS; "30d" -> 30 * DAY_MS; else -> 0L }
        if (windowMs == 0L) {
            pts.forEach { ram.put(it.ram); temp.put(it.temp); cpu.put(it.cpu); bat.put(it.bat) }
            return JSONObject().put("range", "1h").put("intervalSec", 15).put("ram", ram).put("temp", temp).put("cpu", cpu).put("battery", bat)
        }
        val from = System.currentTimeMillis() - windowMs
        val src = long.filter { it.t >= from }
        val group = maxOf(1, Math.ceil(src.size / 288.0).toInt())
        src.chunked(group).map { avg(it) }.forEach { ram.put(it.ram); temp.put(it.temp); cpu.put(it.cpu); bat.put(it.bat) }
        return JSONObject().put("range", range).put("intervalSec", 300 * group).put("ram", ram).put("temp", temp).put("cpu", cpu).put("battery", bat)
    }
}
