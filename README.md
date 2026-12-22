# PocketLab

**Eski Android telefonunu ev sunucusuna çevir. / Turn an old Android phone into a home server.**

Tek APK, kök (root) yok, terminal bilgisi gerekmez. Sunucu telefonun kendisidir; bilgisayar gerekmez.
One APK, no root, no terminal. The phone itself is the server; no PC needed.

> ⚠️ **Durum / Status: ön sürüm (0.2.x).** Derleme ve APK içeriği CI'da otomatik doğrulanıyor, ancak servislerin
> gerçek telefonlarda ne kadar ayakta kaldığı henüz topluluk testlerine bağlı. Telefonunda denersen
> [Cihaz raporu](../../issues/new?template=device-report.yml) paylaş (Ayarlar → Uyumluluk → Cihaz öz testi → GitHub'da paylaş).
> Builds are verified in CI; real-device stability still depends on community testing. Please share a device report.

## Ekran görüntüleri / Screenshots

<p>
<img src="docs/screenshots/01-ana.jpg" width="19%" alt="Ana">
<img src="docs/screenshots/02-servisler.jpg" width="19%" alt="Servisler">
<img src="docs/screenshots/05-terminal.jpg" width="19%" alt="Terminal">
<img src="docs/screenshots/09-ayar-yedek.jpg" width="19%" alt="Yedekler">
<img src="docs/screenshots/08-ayar-guvenlik.jpg" width="19%" alt="Güvenlik">
</p>
<p>
<img src="docs/screenshots/10-ayar-ag.jpg" width="19%" alt="Ağ">
<img src="docs/screenshots/07-ayar-uyumluluk-ozte.jpg" width="19%" alt="Öz test">
<img src="docs/screenshots/13-ana-acik-tema.jpg" width="19%" alt="Açık tema">
<img src="docs/screenshots/11-sihirbaz.jpg" width="19%" alt="Sihirbaz">
<img src="docs/screenshots/15-normal-kullanici.jpg" width="19%" alt="Normal kullanıcı">
</p>

> Görüntüler gerçek panel arayüzünün örnek verilerle çizilmiş halidir (cihazdan alınmış ekran görüntüsü değildir).
> Screenshots render the real panel UI with sample data, not captures from a device.

## Özellikler / Features

- **Panel**: 5 sekme: Ana (RAM, depolama, pil, sıcaklık, adres, grafik), Servisler, Telefonlar, Terminal, Ayarlar. Açık/koyu tema, TR/EN.
- **Servisler**: File Browser, Caddy, Dufs (WebDAV), Syncthing, ntfy, Navidrome, Cloudflare Tunnel. Gerçek sağlık kontrolü (başlıyor / çalışıyor / hata), port çakışması ve bağımlılık denetimi, RAM/disk ihtiyacı bilgisi.
- **Servis parolaları**: Her servise rastgele, panelden bağımsız parola; anahtar düğmesinden görülür.
- **Uzaktan erişim**: hesap gerektirmeyen Cloudflare hızlı tüneli; hangi servisin açılacağını sen seçersin. *(deneysel)*
- **Oturumlar ve roller**: açık oturumları listele, tek tek kapat; isteğe bağlı salt izleme yapan "normal kullanıcı".
- **Yedekler**: doğrulanabilir (SHA-256) `.plbk` yedekleri, parola ile AES-256 şifreleme, zamanlama ve saklama sayısı, uzak WebDAV hedefine yükleme, geri yükleme (mevcut veri `restore-undo/` içine taşınır, silinmez).
- **Geçmiş**: RAM, sıcaklık, CPU grafikleri 1 saat / 24 saat / 7 gün / 30 gün (telefonda kalıcı).
- **Ağ**: bağlantı türü, ağ geçidi, DNS, IP'ler, dinlenen portlar ve çakışmalar; ağ değişimleri olay günlüğüne yazılır.
- **HTTPS paneli** *(deneysel)*: kendinden imzalı sertifika, parmak izi Ayarlar'da gösterilir.
- **Yalnızca bu telefon** modu: panel ağdan hiç görünmez.
- **Cihaz öz testi**: her servis ikilisi gerçekten çalıştırılıp sürümü okunur; rapora eklenir.
- **Sıfır uğraş kurulum**: parola + sihirbaz (pil muafiyeti, bildirim izni, otomatik başlatma).
- **Uyarılar**: aşırı ısınınca servisleri durdurur, soğuyunca başlatır; düşük pil ve çöken servis uyarısı; isteğe bağlı [ntfy](https://ntfy.sh) bildirimi.
- **Çoklu telefon**: aynı ağdaki diğer PocketLab telefonlarını tek panelden izle.
- **Terminal**: tek seferlik komut. Yalnızca telefondaki uygulamadan; ağdan erişilemez.

## Kurulum / Install

1. [Releases](../../releases) sayfasından APK'yı indir:
   `arm64-v8a` (çoğu telefon), `armeabi-v7a` (eski 32 bit), emin değilsen `universal`.
2. "Bilinmeyen kaynaklardan yükleme" iznini ver ve kur. Android 9 veya üzeri gerekir.
3. Uygulamayı aç, **en az 12 karakterlik** parolanı belirle, sihirbazdaki adımları tamamla.
4. Servisler sayfasından istediğin servisi aç. Başka cihazdan erişmek için Ana sayfadaki adresi kullan.

Android 14+ cihazlarda, Geliştirici seçeneklerinde **"Disable child process restrictions"** açıksa servisler daha kararlı çalışır.

## Güvenlik / Security

- İlk parola ve terminal **yalnızca telefondaki uygulamadan** kullanılabilir (loopback + kuruluma özel anahtar); ağdaki başkası ele geçiremez.
- Parola PBKDF2-SHA256 ile özetlenir. Yanlış deneme sınırı IP başına dakikada 5.
- Servis parolaları panel parolasından bağımsızdır, rastgele üretilir.
- LAN üzerindeki panel varsayılan olarak düz HTTP'dir; güvenmediğin ağda "Yalnızca bu telefon" modunu aç veya HTTPS'i etkinleştir (kendinden imzalı, tarayıcı uyarı gösterir; parmak izini doğrula).
- Yedekler şifrelenebilir (AES-256-CTR + HMAC-SHA256, PBKDF2 100k). Parolayı kaybedersen yedek açılamaz.
- İkililer `scripts/binaries.lock` ile sürüm ve SHA-256 olarak sabitlenir; CI doğrular.
- Telemetri yok. Router'da port açma; dışarıdan erişim için Cloudflare Tunnel veya bir VPN kullan.
- Güvenlik açığı bulursan herkese açık issue yerine GitHub'daki "Report a vulnerability" bağlantısını kullan.

## Bilinen sınırlar / Known limits

- Docker, sanal makine, Home Assistant OS gibi ağır servisler root'suz Android'de çalışmaz.
- 1024 altı portlar (53, 80, 445) kullanılamaz; bu yüzden DNS tabanlı servisler (AdGuard Home gibi) desteklenmez.
- Android üreticileri arka plan servislerini farklı ağırlıkta öldürür; sihirbaz ve [dontkillmyapp.com](https://dontkillmyapp.com) rehberi bu yüzden var.
- Syncthing, ntfy, Navidrome ve Cloudflare Tunnel **deneysel**: Android DNS davranışı ve ilk çalıştırma ayarları gerçek cihazlarda henüz yeterince sınanmadı.
- Linux ortamı (proot) henüz yok.
- Android 8 ve altı, x86 cihazlar desteklenmez.
- Terminal etkileşimsizdir (`top`, `vi` çalışmaz).
- Play Store sürümü olmayacak (tüm dosyalara erişim izni vb. nedeniyle).

## Servis eklemek / Adding a service

Servisler `app/src/main/assets/services.json` içinde bildirilir (id, ad, açıklama, port, lisans, RAM/disk, bağımlılık, çakışma, `versionArgs`).

1. `scripts/fetch-binaries.sh` içine indirme ve çıkarma adımını ekle (arm64 ve armv7 için `lib<ad>.so` üretmeli, statik ve Android'de çalışır olmalı).
2. İlk indirmeden sonra CI günlüğünde basılan satırları `scripts/binaries.lock` dosyasına ekle (sürüm + SHA-256).
3. Gerekirse `Catalog.kt` içinde `args()`, `env()`, `prepare()` düzenle.
4. `THIRD-PARTY-NOTICES.md` dosyasına lisansı yaz.
5. Cihazda **öz test** ve gerçek çalıştırma sonucunu PR açıklamasına ekle. Test edilmemiş servisi `"experimental": true` işaretle.

Kural: çalışmayan bir şeyi çalışıyormuş gibi gösterme.

## Geliştirme / Build

```bash
bash scripts/fetch-binaries.sh      # servis ikililerini indirir (jniLibs içine)
gradle :app:assembleDebug           # JDK 17 + Android SDK gerekir
```

GitHub Actions: `build` her push'ta; `release` elle çalıştırılır (Actions → release → Run workflow, `tag` gir, örn. `v0.2.0`).
Kararlı güncellemeler için repo secret'ları: `KEYSTORE_B64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`
(yoksa release workflow'u debug imzalı ön sürüm üretir; imzalı sürümlerle aynı uygulama olarak güncellenemez).

Lisans: MIT. Gömülü servislerin lisansları için `THIRD-PARTY-NOTICES.md`.
