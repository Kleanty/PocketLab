package net.pocketlab.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject

/** Panelin gösterdiği cihaz ve servis durumu. */
object Stats {

    fun device(ctx: Context): JSONObject {
        val bat = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = bat?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = bat?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val temp = (bat?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1) / 10.0
        val status = bat?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val total = StatFs(ctx.filesDir.absolutePath)
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val mi = android.app.ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }

        return JSONObject()
            .put("model", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "?")
            .put("ramTotalMb", mi.totalMem / (1024 * 1024))
            .put("ramFreeMb", mi.availMem / (1024 * 1024))
            .put("storageTotalMb", total.totalBytes / (1024 * 1024))
            .put("storageFreeMb", total.availableBytes / (1024 * 1024))
            .put("batteryPct", if (level >= 0 && scale > 0) level * 100 / scale else -1)
            .put("batteryTemp", temp)
            .put("charging", charging)
            .put("rxMb", TrafficStats.getTotalRxBytes() / (1024 * 1024))
            .put("txMb", TrafficStats.getTotalTxBytes() / (1024 * 1024))
            .put("uptimeSec", (System.currentTimeMillis() - Host.startedAt) / 1000)
            .put("ip", Compat.wifiIp(ctx) ?: JSONObject.NULL)
    }

    fun services(ctx: Context): JSONArray {
        val arr = JSONArray()
        Host.runners.values.forEach { r ->
            val d = r.def
            arr.put(JSONObject()
                .put("id", d.id).put("name", d.name).put("desc", d.desc).put("port", d.port)
                .put("profile", d.profile).put("license", d.license).put("minRamMb", d.minRamMb)
                .put("recommendedRamMb", d.recommendedRamMb).put("diskMb", d.diskMb)
                .put("dependencies", JSONArray(d.dependencies)).put("conflicts", JSONArray(d.conflicts))
                .put("creds", Catalog.hasCredentials(d.id))
                .put("publicUrl", if (d.id == "cloudflared") (r.log.snapshot().asReversed().firstNotNullOfOrNull { Regex("https://[a-z0-9-]+\\.trycloudflare\\.com").find(it)?.value } ?: JSONObject.NULL) else JSONObject.NULL)
                .put("experimental", d.experimental).put("lan", d.lan)
                .put("available", Catalog.bin(ctx, d).exists())
                .put("enabled", Store.enabled(ctx, d.id))
                .put("running", r.running)
                .put("healthy", r.healthy)
                .put("state", r.state)
                .put("starts", r.starts)
                .put("pid", r.pid)
                .put("rssMb", r.rssMb)
                .put("cpuPct", Math.round(r.cpuPct * 10) / 10.0)
                .put("startedAt", r.startedAt)
                .put("lastExit", r.lastExit))
        }
        return arr
    }

    fun state(ctx: Context): JSONObject = JSONObject()
        .put("device", device(ctx))
        .put("services", services(ctx))
        .put("autostart", Store.autostart(ctx))
        .put("wizardDone", Store.wizardDone(ctx))
        .put("panelPort", Host.PANEL_PORT)
        .put("update", JSONObject()
            .put("enabled", Updates.enabled(ctx))
            .put("available", Updates.available(ctx))
            .put("current", Updates.currentVersion(ctx))
            .put("version", Updates.latest ?: JSONObject.NULL)
            .put("url", Updates.url ?: JSONObject.NULL))
        .put("files", JSONObject()
            .put("sharedSupported", Catalog.sharedSupported())
            .put("sharedGranted", Catalog.sharedGranted())
            .put("sharedOn", Store.getBool(ctx, "fb_shared", false))
            .put("root", Catalog.fileRoot(ctx).absolutePath))
}
