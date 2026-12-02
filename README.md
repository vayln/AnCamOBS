# AnCamOBS

**AnCamOBS** is a complete Android-to-OBS Studio camera solution — **100% watermark-free**, ultra-low latency, and supporting all resolutions up to **4K UHD**.

## Repository Structure
- `AnCamOBS-plugin/` — **OBS Studio Source Plugin** (C++17 / CMake, derived from GPLv2 `droidcam-obs-plugin`), supporting Wi-Fi mDNS auto-discovery, manual Wi-Fi IP, and USB (ADB), plus a standalone Windows `.exe` installer.
- `AnCamOBS-android/` — **Android Camera App** (Kotlin, Camera2 + zero-copy OpenGL ES 2.0 + hardware `MediaCodec` H.264/HEVC/MJPEG + AAC-LC audio + Tally Light + Manual Zoom & Manual Focus).

## Key Features
- **Zero Watermark** — Direct hardware camera pipeline (`Camera2 → OpenGL ES → MediaCodec Surface`).
- **All Resolutions Unlocked** — `640×480`, `1024×768`, `1280×720`, `1920×1080`, `1920×1440`, `2560×1440`, and `3840×2160` (4K).
- **Flexible Connectivity**:
  - **USB (ADB)** for ultra-stable, zero-Wi-Fi-lag streaming (bundled `adb.exe` on Windows).
  - **Wi-Fi Auto-Discovery (mDNS)** via `_ancamobs._tcp.local.`.
  - **Manual Wi-Fi IP** (default port `4747`, configurable).
- **1:1 True Orientation** — Automatically streams native `1080×1920` (9:16) in portrait and `1920×1080` (16:9) in landscape, with normalized upright orientation across both front and back cameras.
- **On-Device Camera Controls**:
  - Manual **Zoom** slider + Pinch-to-Zoom + `1x` reset.
  - **Auto Focus (AF) / Manual Focus (MF)** slider with distance readout (`∞` to macro).
  - Front/Back camera flip, Torch/Flash toggle, Mic Mute, Battery-saving Dim overlay, and live **Tally Light** (`ON AIR` / `PREVIEW` / `STANDBY`).

## Quick Start
1. **Install the OBS Plugin** — Build `AnCamOBS-plugin/` (or run `AnCamOBS-OBS-Installer.exe` on Windows) and restart OBS Studio.
2. **Install the Android App** — Build `AnCamOBS-android/` in Android Studio (or install `AnCamOBS.apk` on Android 7.0+ / API 24+).
3. **Connect**:
   - Open **AnCamOBS** on your Android phone and grant Camera & Microphone permissions.
   - In OBS Studio, click **+** in **Sources** → choose **AnCamOBS**.
   - Select your USB (ADB) or Wi-Fi device (or choose **Use WiFi IP** and enter the IP & Port shown on your phone) → click **Activate**.

## License
`AnCamOBS-plugin` is licensed under the **GNU General Public License v2.0 (GPLv2)**, derived from `droidcam-obs-plugin`. See [AnCamOBS-plugin/LICENSE](AnCamOBS-plugin/LICENSE) for details.
