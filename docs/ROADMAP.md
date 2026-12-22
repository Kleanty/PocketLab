# Yol haritası (öncelik sırasıyla)

1. Gerçek cihaz testleri ve düzeltmeleri (en büyük bilinmeyen).
2. Servis denetimi: uygulama düzeyinde sağlık, otomatik yeniden başlatma + geri çekilme, tek seferde tek yaşam döngüsü işlemi.
3. Güvenlik: CORS kısıtlama, token'ı bellekten/çerezden yönetme, birim testleri.
4. Otomatik testler (yedek, yetki, yol geçişi) ve CI'da çalıştırma.
5. Linux ortamı (proot, Alpine/Debian) — cihaz doğrulamasından sonra.
6. SAF/SD depolama, Rclone/Restic, Tailscale (userspace), imzalı servis paketleri.
7. Uzun süreli (24 saat+) dayanıklılık testleri.
