# AnCamOBS — Aplikasi Android (Watermark-Free)

Aplikasi kamera Android pendamping untuk plugin **AnCamOBS** di OBS Studio (`AnCamOBS-plugin`).
Mengirim video langsung dari sensor kamera (Camera2 → Hardware MediaCodec Surface) ke OBS Studio **tanpa watermark** dengan latensi sangat rendah.

## Fitur
- **100% Tanpa Watermark** — Pipeline langsung Camera2 → MediaCodec Surface (H.264/HEVC) atau YUV→JPEG (MJPEG).
- **Dukungan Penuh Protokol AnCamOBS-plugin**:
  - Video: `AVC/H.264`, `HEVC/H.265`, dan `MJPEG` (hingga 4K 3840×2160 tergantung kemampuan kamera HP)
  - Audio: `AAC-LC` 48kHz dari mikrofon HP
  - Auto-Discovery Wi-Fi via mDNS (`_ancamobs._tcp.`)
  - Koneksi USB via ADB (`adb forward`)
  - **Tally Light** (`ON AIR` merah / `PREVIEW` hijau / `STANDBY` abu-abu)
  - Status baterai (`/battery`)
- **Kontrol Kamera**: Flip kamera depan/belakang, Flash/Torch, Mute mikrofon, Mode Redupkan Layar (hemat baterai), Pengaturan Port/Bitrate/FPS.

## Cara Build APK
1. Buka folder `AnCamOBS-android` di **Android Studio** (Ladybug / terbaru, JDK 17+).
2. Tunggu Gradle Sync selesai.
3. Klik **Build → Build Bundle(s) / APK(s) → Build APK(s)** (atau jalankan langsung ke HP Android via USB Debugging).
4. Install APK di HP Android (Android 7.0 / API 24 ke atas).

## Cara Menghubungkan ke OBS Studio
1. Buka **AnCamOBS** di HP Android dan berikan izin Kamera & Mikrofon.
2. Catat **WiFi IP** dan **Port** (default `4747`) yang tampil di layar, atau hubungkan kabel USB dengan USB Debugging aktif.
3. Di OBS Studio, tambahkan source **AnCamOBS**, klik **Refresh Device List** (atau pilih **Use WiFi IP**), pilih resolusi & codec, lalu klik **Activate**.
