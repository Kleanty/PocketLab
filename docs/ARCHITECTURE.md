# Mimari

PocketLab tek bir Android APK'dır; sunucu telefonun kendisidir. Kök (root) gerekmez.

## Bileşenler
- **HostService** (ön plan servisi, wake/Wi-Fi kilidi) + **BootReceiver**: açılışta servisleri geri getirir.
- **Runner** (`Host.kt`): her servis için süreç başlatır/durdurur; durum `starting / running / failed / stopped`. Sağlık denetimi `127.0.0.1:<port>` TCP yoklamasıdır; hazır olduktan sonra 15 sn'lik bekçi donmuş süreci öldürür. Çöken servis 2→60 sn üstel beklemeyle yeniden başlatılır, 8 ardışık hızlı çöküşte vazgeçilir.
- **Catalog** (`Catalog.kt` + `assets/services.json`): servis bildirimi, port çakışması ve bağımlılık denetimi, argüman/ortam/ilk kurulum.
- **Api** (`Api.kt`, NanoHTTPD, 8765; isteğe bağlı HTTPS 8766): JSON API, oturum ve rol denetimi. Panel `assets/www/index.html` (tek dosya, bağımlılıksız).
- **Store**: ayarlar, parola özeti (PBKDF2), oturumlar, `localKey`.
- **Backup / BackupSchedule**: `.plbk` yedekleri. **History**: 30 günlük kalıcı grafik verisi. **Network / NetWatch**, **Tls**, **SelfTest**, **Alerts**, **Updates**, **Compat**, **Report**.

## İkililer
Servisler `lib<ad>.so` olarak APK'ya gömülür ve `nativeLibraryDir` içinden çalıştırılır (Android'in yazılabilir dizinden çalıştırma yasağını aşmak için, `useLegacyPackaging = true`). Sürümler ve SHA-256 değerleri `scripts/binaries.lock` ile sabitlenir.

## Yerel erişim modeli
Terminal ve ilk parola kurulumu yalnızca loopback **ve** süreç başına rastgele `localKey` başlığı ile çalışır; anahtarı yalnızca uygulamanın WebView köprüsü verir.

## Henüz yok
Linux ortamı (proot), uygulama düzeyinde (HTTP) sağlık denetimi, harici depolama (SAF/SD) yöneticisi, imzalı servis paketleri. Bkz. `ROADMAP.md`.
