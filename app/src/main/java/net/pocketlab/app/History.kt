package net.pocketlab.app

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject

/** Son ~1 saatin (15 sn aralıkla) RAM, pil sıcaklığı ve servis CPU geçmişi; panelde mini grafik olarak çizilir. */
object History {
    private const val CAP = 240
    private class Pt(val t: Long, val ram: Int, val temp: Double, val cpu: Double, val bat: Int)
    private val pts = ArrayDeque<Pt>()

    @Synchronized fun sample(ctx: Context) {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val ram = if (mi.totalMem > 0) (100 - mi.availMem * 100 / mi.totalMem).toInt() else 0
        val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val temp = (bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1) / 10.0
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val cpu = Host.runners.values.sumOf { it.cpuPct }
        if (pts.size >= CAP) pts.removeFirst()
        pts.addLast(Pt(System.currentTimeMillis(), ram, temp, Math.round(cpu * 10) / 10.0, level))
    }

    @Synchronized fun toJson(): JSONObject {
        val ram = JSONArray(); val temp = JSONArray(); val cpu = JSONArray(); val bat = JSONArray()
        pts.forEach { ram.put(it.ram); temp.put(it.temp); cpu.put(it.cpu); bat.put(it.bat) }
        return JSONObject().put("intervalSec", 15).put("ram", ram).put("temp", temp).put("cpu", cpu).put("battery", bat)
    }
}
