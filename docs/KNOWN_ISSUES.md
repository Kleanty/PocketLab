# Bilinen sorunlar ve doğrulanmamış noktalar

- Hiçbir sürüm gerçek bir telefonda sınanmadı. İkililerin çalışması, ntfy/Navidrome/Dufs ilk kurulumu, Cloudflare tüneli ve HTTPS doğrulanmadı.
- Panel LAN üzerinde varsayılan olarak düz HTTP; token `localStorage` içinde. Güvenilmeyen ağda "Yalnızca bu telefon" modunu kullan.
- CORS `*` (kimlik doğrulama başlığı gerektirir ama kısıtlanmalı).
- Sağlık denetimi yalnızca TCP; port açık ama servis bozuksa "çalışıyor" görünebilir.
- Servis çökünce otomatik yeniden başlatma yok.
- Debug imzalı sürümler, imzalı sürümün üzerine güncellenemez.
- Android 12+ "phantom process killer" servisleri öldürebilir (README'deki geliştirici seçeneği notuna bak).
- Otomatik test yok.
