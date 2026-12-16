# PocketLab — Faz 0 deneyi

Eski Android telefonu ev sunucusuna çeviren tek APK projesi. **Bu klasör henüz ürün değil, bir deney:**
statik bir servis ikilisi (File Browser) APK içinden `targetSdk 35`'te çalışıyor mu ve telefonda ne kadar ayakta kalıyor?

- Alt sınır: Android 9 (API 28). Mimariler: arm64-v8a, armeabi-v7a.
- Paket: `net.pocketlab.spike`

## Derleme

GitHub'da: **Actions > build-spike > Run workflow**, sonra `pocketlab-spike-apk` dosyasını indir.

Yerelde (Android SDK + JDK 17 + Gradle 8.10 gerekir):

```bash
bash scripts/fetch-binaries.sh
gradle :app:assembleDebug
```

## Deney protokolü

1. APK'yı kur ("bilinmeyen kaynaklardan yükleme" izni gerekir).
2. **Pil muafiyeti** düğmesine bas, izni ver.
3. **Başlat**'a bas. Bildirim izni sorarsa ver.
4. Aynı Wi-Fi'deki başka cihazdan `http://<telefon-ip>:8080` aç (ilk girişte kullanıcı: `admin`, parola File Browser'ın günlüğünde; ekrandaki günlük satırlarına bak).
5. Telefonu prize tak, ekranı kapat, **24 saat** bırak. Arada bir uygulamayı açıp bak.
6. **Raporu kopyala** ile çıktıyı bana yapıştır.

Android 14+ cihazda ayrıca: Geliştirici seçenekleri > "Disable child process restrictions" açık olsun (ikinci bir tur olarak kapalıyken de dene; fark bizim için veridir).

## Neye bakıyoruz

| Soru | Nereden görülür |
|---|---|
| İkili çalıştı mı? | "süreç başladı" günlüğü, ekranda "HTTP yanıt: EVET" |
| Ne zaman öldü ve neden? | "süreç bitti, çıkış kodu" ve "önceki çıkış: …" satırları (Android 11+) |
| Kaç kez yeniden başladı? | "Süreç başlatma sayısı" |
| Başka cihazdan erişim? | Wi-Fi adresine tarayıcıdan bağlanma |

## Bilinen kısıtlar (deney için kabul)

- İkili APK içine `libfilebrowser.so` adıyla gömülür; `useLegacyPackaging = true` ile kurulumda diske çıkarılır. Bu yöntem Play Store dışı dağıtım için uygundur.
- Servis yalnızca ön plan servisidir; açılışta otomatik başlama Faz 1'de.
- Sabit ABI listesi dışındaki (x86) cihazlar desteklenmez.
