# Arayüz tasarım notları

Kaynaklar: CasaOS ve Umbrel (durum widget'ları, uygulama kutuları), Material 3 (alt gezinme çubuğu, 48 dp dokunma alanı, WCAG AA kontrast, azaltılmış hareket), Tailscale (tek tasarım sistemi: boşluk, renk, yazı).

Kararlar:
- **Renk anlamı ayrıldı:** mavi vurgu = dokunulabilir; yeşil/amber/kırmızı LED = yalnızca durum. Koyu tema sıcak grafit, açık tema kâğıt tonu.
- **Servisler raf şeridi gibi:** sol kenarda durum çizgisi, LED, port plakası, anahtar. Ayrıntı alt sayfada: bellek, CPU, port, eylemler, giriş bilgileri.
- **Ölçümler segmentli LED çubuk:** 20 dilim, eşik renkleri (RAM/depolama %75 amber, %90 kırmızı; pil %30/%15; sıcaklık 38/42 °C).
- **Ana sayfa ön panel:** tek bakışta sunucu durumu, adres plakası (dokununca kopyalar), "dikkat gerekenler" listesi (pil muafiyeti vb. düğmeyle düzeltilir).
- **Ayarlar gruplu liste:** her başlık tam ekran alt sayfa; Android geri tuşu sırayla kapatır.
- **Genişlik:** 840 px ve üstü ile yatay telefonda yan ray ve iki sütun; alt sayfa ortada pencere.
- **Erişilebilirlik:** görünür odak halkası, `aria-label`/`aria-current`/`role=meter`, 44 px minimum dokunma alanı, `prefers-reduced-motion`.
- Doğrulanmadı: gerçek cihazda TalkBack, çok eski WebView sürümleri (Chrome 84 altı).
