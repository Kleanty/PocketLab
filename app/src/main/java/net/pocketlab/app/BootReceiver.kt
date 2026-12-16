package net.pocketlab.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Telefon açılınca, kullanıcı izin verdiyse (ve kurulum tamamsa) sunucuyu otomatik başlatır. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        if (!Store.isSetup(ctx) || !Store.autostart(ctx)) return
        try {
            ctx.startForegroundService(Intent(ctx, HostService::class.java))
        } catch (_: Exception) {
            // Bazı üreticiler açılışta arka plandan başlatmayı engeller; kullanıcı uygulamayı elle açmalı.
        }
    }
}
