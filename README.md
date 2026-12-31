# Video İndirici

Bağımsız Android video/ses indirici. Gömülü **yt-dlp + Python + ffmpeg** (youtubedl-android) sayesinde Termux, sunucu veya root gerekmez.

## Özellikler
- Video (1080p/720p/480p/En iyi) veya sadece ses (mp3) indirme
- Altyazı (tr/en) ve playlist desteği
- Arka planda indirme (bildirimli ön plan servisi)
- Birden fazla indirme kuyruğu, iptal, ilerleme/hız/ETA
- Dosyalar `İndirilenler/VideoIndirici` klasörüne kaydedilir; listeden dokununca açılır
- Uygulama içinden yt-dlp güncelleme

## APK indirme
[Releases](../../releases/latest) sayfasından:
- Çoğu telefon (64-bit): `app-arm64-v8a-release.apk`
- Eski 32-bit telefonlar: `app-armeabi-v7a-release.apk`

APK dosyasına dokunup "bilinmeyen kaynaklara izin ver" ile kurulur.

## Derleme (GitHub Actions)
`main` dalına her push'ta APK otomatik derlenir ve Releases'e yüklenir. Gerekli repo sırları (Settings → Secrets → Actions):
- `KEYSTORE_BASE64`: release keystore dosyasının base64 hali
- `KEYSTORE_PASSWORD`, `KEY_ALIAS`, `KEY_PASSWORD`

Sır yoksa imzasız APK üretilir (kurulamaz).

## Yerel derleme (opsiyonel)
Android SDK + JDK 17 ile: `gradle assembleRelease`

## Lisans
youtubedl-android (GPL-3.0) ve yt-dlp (Unlicense) kullanılır. Yalnızca hakkınız olan / izin verilen içerikleri indirin.
