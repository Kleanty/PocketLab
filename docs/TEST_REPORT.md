# Test raporu

| Alan | Durum | Kanıt |
|---|---|---|
| Derleme (debug APK, arm64/armv7/universal) | TESTED | GitHub Actions `build` |
| APK'da tüm `lib*.so` ve panel var | TESTED | CI doğrulama adımı |
| İkili sürüm + SHA-256 | TESTED | `fetch-binaries.sh` verify modu |
| Panel JS söz dizimi | TESTED | `node --check` |
| Panel görünümü (örnek veriyle) | PARTIALLY TESTED | Playwright, 390x844; gerçek cihaz değil |
| İkililerin telefonda çalışması | NOT TESTED | |
| Servis ilk kurulumları | NOT TESTED | |
| Yedek/geri yükleme çalışma zamanı | NOT TESTED | |
| Yetki/oturum/yol geçişi | NOT TESTED | |
| Dayanıklılık (24 saat) | NOT TESTED | |
