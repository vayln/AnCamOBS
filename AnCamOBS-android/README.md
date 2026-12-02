# AnCamOBS — Android Camera App (Watermark-Free)

Companion Android application for the **AnCamOBS** OBS Studio plugin (`AnCamOBS-plugin`).
Streams video directly from the device's camera sensor (`Camera2 → OpenGL ES 2.0 → Hardware MediaCodec Surface`) to OBS Studio with **zero watermark** and ultra-low latency.

## Features
- **100% Watermark-Free** — Direct GPU-accelerated camera-to-encoder pipeline.
- **Full AnCamOBS Protocol Support**:
  - Video: `AVC/H.264`, `HEVC/H.265`, and `MJPEG` (up to 4K `3840×2160` depending on device hardware).
  - Audio: `AAC-LC` 48 kHz microphone streaming (`/v2/audio`).
  - Wi-Fi auto-discovery via mDNS (`_ancamobs._tcp.`).
  - USB streaming via ADB (`adb forward`).
  - **Tally Light** (`ON AIR` red / `PREVIEW` green / `STANDBY` gray).
  - Battery level reporting (`/battery`).
- **True 1:1 Aspect Ratio & Normalized Orientation** — Automatically matches portrait (`1080×1920`) and landscape (`1920×1080`) without stretching, keeping both front and back cameras upright when flipping.
- **Camera Controls**:
  - Manual **Zoom** slider + Pinch-to-Zoom + `1x` reset.
  - **AF / MF (Manual Focus)** toggle and smooth focus distance slider (`∞` to macro).
  - Front/Back camera switch, Torch/Flash toggle, Mic Mute, Battery-saving Dim mode, and Port/Bitrate/FPS settings.

## Building the APK
1. Open the `AnCamOBS-android` folder in **Android Studio** (JDK 17+ / Android SDK API 34+).
2. Wait for Gradle Sync to finish.
3. Run **Build → Build Bundle(s) / APK(s) → Build APK(s)** (or run `./gradlew assembleDebug`).
4. Install the APK on your Android device (Android 7.0 / API 24 or higher).

## Connecting to OBS Studio
1. Launch **AnCamOBS** on your Android phone and allow Camera & Microphone permissions.
2. Connect via USB (with USB Debugging enabled) or note the **WiFi IP** and **Port** (`4747`) shown at the top of the screen.
3. In OBS Studio, add an **AnCamOBS** source, select your device (or **Use WiFi IP**), choose resolution & codec, and click **Activate**.
