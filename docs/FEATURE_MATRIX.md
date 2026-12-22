# Özellik matrisi

Durumlar: **Uygulandı** (kod var, CI derliyor) · **Kısmi** · **Yok**.
Hiçbiri gerçek cihazda **doğrulanmış** değildir; bkz. `TEST_REPORT.md`.

| Özellik | Durum | Not |
|---|---|---|
| Servis aç/kapat/yeniden başlat, günlük | Uygulandı | |
| Sağlık denetimi | Kısmi | TCP yoklaması + 15 sn'de bir bekçi (3 başarısızlıkta yeniden başlatır); HTTP denetimi yok |
| Durum makinesi (HEALTH_CHECK, RESTARTING vb.) | Kısmi | 4 durum var |
| Üstel geri çekilme / otomatik yeniden başlatma | Uygulandı | 2→60 sn; 8 ardışık hızlı çöküşte vazgeçer (failed) |
| Port çakışması, bağımlılık/çakışma denetimi | Uygulandı | |
| Servis başına rastgele parola | Uygulandı | filebrowser, dufs, ntfy, navidrome |
| Oturumlar, iptal, admin/kullanıcı rolü | Uygulandı | |
| Yanlış giriş sınırı | Uygulandı | IP başına 5/dk |
| Şifreli, doğrulanabilir yedek, zamanlama, WebDAV | Uygulandı | Servis-başına yedek yok |
| Geri yükleme + geri alma kopyası | Uygulandı | Uçtan uca test edilmedi |
| "Tam PocketLab yedeği" (Linux ortamı dahil) | Yok | |
| 30 günlük geçmiş grafiği | Uygulandı | |
| Ağ yöneticisi, ağ değişim günlüğü | Uygulandı | |
| HTTPS paneli | Kısmi | Kendinden imzalı, deneysel |
| Uzaktan erişim (Cloudflare hızlı tüneli) | Kısmi | Android DNS davranışı doğrulanmadı |
| Linux ortamı (proot) | Yok | |
| Harici depolama (SAF/SD) | Yok | Yalnızca "tüm dosyalara erişim" izni |
| Tailscale, Rclone/Restic | Yok | |
| Birim/entegrasyon testleri | Yok | CI yalnızca derler ve APK içeriğini doğrular |
| Responsive (tablet/yatay) | Kısmi | Telefon dikey öncelikli |
