# PocketLab

**Eski Android telefonunu ev sunucusuna çevir. / Turn an old Android phone into a home server.**

Tek APK, kök (root) yok, terminal bilgisi gerekmez. Kur, parolanı belirle, kurulum sihirbazını izle.
One APK, no root, no terminal. Install, set a password, follow the wizard.

> ⚠️ **Durum / Status: ön sürüm (0.1.x).** Derleme ve APK içeriği CI'da otomatik doğrulanıyor, ancak servislerin
> gerçek telefonlarda ne kadar ayakta kaldığı henüz topluluk testlerine bağlı. Telefonunda denersen
> [Cihaz raporu](../../issues/new?template=device-report.yml) paylaş.
> Builds are verified in CI; real-device stability still depends on community testing. Please share a device report.

## Özellikler / Features

- **Panel**: yana kaydırmalı sayfalar — cihaz durumu (RAM, depolama, pil, sıcaklık, ağ), servisler (aç/kapat, CPU/RAM, günlük), diğer telefonlar, ayarlar.
- **Servisler**: File Browser (dosyalar), Caddy (web sitesi), Syncthing (eşitleme, *deneysel*). Her biri tek dokunuşla açılır.
- **Sıfır uğraş kurulum**: ilk açılışta parola + sihirbaz (pil muafiyeti, bildirim izni, üretici ayarları, otomatik başlatma).
- **Uyarılar**: aşırı ısınınca servisleri otomatik durdurur, soğuyunca geri başlatır; düşük pil ve çöken servis uyarısı; isteğe bağlı [ntfy](https://ntfy.sh) bildirimi.
- **Yedek**: `share` klasörünü ZIP olarak indir.
- **Terminal**: panelde komut çalıştır (tek seferlik). Güvenlik için yalnızca telefondaki uygulamadan; ağdan erişilemez.
- **Grafikler**: son bir saatin RAM, sıcaklık ve servis CPU geçmişi.
- **Dosya erişimi**: File Browser'ı telefonun tüm deposuna (fotoğraflar, indirilenler) açabilirsin (Android 11+, «tüm dosyalara erişim» izni).
- **Güncelleme bildirimi**: yeni sürüm çıkınca panelde görünür (kapatılabilir).
- **Çoklu telefon**: aynı ağdaki diğer PocketLab telefonlarını tek panelden izle.
- **Uyumluluk testi** ve raporu (IP/seri no içermez).
- TR / EN arayüz.

## Kurulum / Install

1. [Releases](../../releases) sayfasından APK'yı indir:
   `arm64-v8a` (çoğu telefon), `armeabi-v7a` (eski 32 bit), emin değilsen `universal`.
2. "Bilinmeyen kaynaklardan yükleme" iznini ver ve kur. Android 9 veya üzeri gerekir.
3. Uygulamayı aç, **en az 12 karakterlik** parolanı belirle, sihirbazdaki adımları tamamla.
4. Servisler sayfasından istediğin servisi aç. Başka cihazdan erişmek için Ana sayfadaki adresi kullan.

Android 14+ cihazlarda, Geliştirici seçeneklerinde **"Disable child process restrictions"** açıksa servisler daha kararlı çalışır.

## Güvenlik / Security

- İlk parola **yalnızca telefonun kendisinden** belirlenebilir; ağdaki başkası kurulumu ele geçiremez.
- Parola PBKDF2-SHA256 ile özetlenir; düz metin saklanmaz. Yanlış deneme sınırı vardır (dakikada 5).
- Kendi kimlik doğrulaması olmayan servisler (Syncthing arayüzü) yalnızca telefondan erişilebilir.
- Telemetri yok. Router'da port açma; dışarıdan erişim için Tailscale gibi bir VPN kullan.
- File Browser kullanıcısı: `admin`, parolası panel parolanla aynıdır.

## Bilinen sınırlar / Known limits

- Docker, sanal makine, Home Assistant OS gibi ağır servisler root'suz Android'de çalışmaz.
- 1024 altı portlar (53, 80, 445) kullanılamaz.
- Android üreticileri arka plan servislerini farklı ağırlıkta öldürür; sihirbaz ve [dontkillmyapp.com](https://dontkillmyapp.com) rehberi bu yüzden var.
- Syncthing'in DNS gerektiren özellikleri Android'de sınırlı olabilir.
- Android 8 ve altı, x86 cihazlar desteklenmez.
- Terminal etkileşimsizdir (`top`, `vi` gibi tam ekran programlar çalışmaz); SSH ve Tailscale henüz yok.
- Telefon deposunu paylaşmak (Android 11+) bu proje Play Store dışı dağıtıldığı için mümkün; Play Store sürümü olmayacak.

## Geliştirme / Build

```bash
bash scripts/fetch-binaries.sh      # servis ikililerini indirir (jniLibs içine)
gradle :app:assembleDebug           # JDK 17 + Android SDK gerekir
```

GitHub Actions: `build` her push'ta, `release` `v*` etiketinde çalışır.
Kararlı güncellemeler için repo secret'ları: `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`
(yoksa release workflow'u debug imzalı ön sürüm üretir).

Lisans: MIT. Gömülü servislerin lisansları için `THIRD-PARTY-NOTICES.md`.
