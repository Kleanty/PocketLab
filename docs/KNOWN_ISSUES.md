# Bilinen sorunlar ve doğrulanmamış noktalar

- Hiçbir sürüm gerçek bir telefonda sınanmadı. İkililerin çalışması, ntfy/Navidrome/Dufs ilk kurulumu, Cloudflare tüneli ve HTTPS doğrulanmadı.
- Panel LAN üzerinde varsayılan olarak düz HTTP; token `localStorage` içinde. Güvenilmeyen ağda "Yalnızca bu telefon" modunu kullan.
- CORS `*`: çoklu telefon özelliği panelden başka telefonların API'sine istek attığı için gerekli. Kimlik doğrulama çerez değil `x-token` başlığıyla olduğundan tarayıcıdan CSRF riski düşüktür; yine de kısıtlama için telefon eşleştirme listesi gerekir.
- Sağlık denetimi TCP düzeyinde; port açık ama servis içten bozuksa "çalışıyor" görünebilir.
- Debug imzalı sürümler, imzalı sürümün üzerine güncellenemez.
- Android 12+ "phantom process killer" servisleri öldürebilir (README'deki geliştirici seçeneği notuna bak).
- Otomatik test yok.
