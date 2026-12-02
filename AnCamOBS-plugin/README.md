# AnCamOBS — OBS Studio Plugin (Watermark-Free)

**AnCamOBS** is an OBS Studio camera source plugin designed to pair with the **AnCamOBS** Android app (`AnCamOBS-android`) to stream clean, **watermark-free** video and audio from your Android phone to OBS Studio, with all resolutions up to 4K UHD unlocked by default.

> Derived from the open-source `droidcam-obs-plugin` (GPLv2).

## Features
- **Watermark-Free** — Direct camera feed from the AnCamOBS Android app.
- **All Resolutions Unlocked** — `640×480`, `1024×768`, `1280×720`, `1920×1080`, `1920×1440`, `2560×1440`, up to `3840×2160` (4K).
- **Modern Codecs** — H.264 (AVC), H.265 (HEVC), and MJPEG with hardware decoding support (D3D11VA / CUDA / VAAPI / VideoToolbox).
- **AAC Audio** — Optional phone microphone streaming.
- **Flexible Connections**:
  - **USB (ADB)** — Auto-detects connected Android devices (supports bundled `data/adb/adb.exe`, `PATH`, or Android SDK).
  - **Wi-Fi Auto-Discovery (mDNS)** — `_ancamobs._tcp.local.`.
  - **Manual Wi-Fi IP** — Default port `4747`.
- **Tally Light** — Sends `program` (ON AIR), `preview`, and `idle` states from OBS to the phone UI.

## Building from Source

### Windows (CMake + Visual Studio 2022)
Prerequisites:
- Visual Studio 2022 (Desktop development with C++)
- CMake 3.16+
- OBS Studio `libobs` headers & import libs (`obs.lib`, `w32-pthreads.lib`), FFmpeg dev libs (`avcodec`, `avutil`), and `libjpeg-turbo` (`turbojpeg-static`)

```powershell
cmake -B build -G "Visual Studio 17 2022" -A x64 `
  -DOBS_INCLUDE_DIR="path/to/libobs" `
  -DOBS_GEN_INCLUDE_DIR="path/to/obsconfig" `
  -DOBS_PTHREADS_INCLUDE_DIR="path/to/w32-pthreads" `
  -DOBS_LIB_DIR="path/to/obs-libs" `
  -DFFMPEG_INCLUDE_DIR="path/to/ffmpeg/include" `
  -DFFMPEG_LIB_DIR="path/to/ffmpeg/lib" `
  -DTURBOJPEG_INCLUDE_DIR="path/to/libjpeg-turbo" `
  -DTURBOJPEG_LIB_DIR="path/to/libjpeg-turbo/Release"

cmake --build build --config Release
```

Install the built plugin into OBS Studio:
- Copy `build\Release\ancam-obs.dll` → `C:\Program Files\obs-studio\obs-plugins\64bit\`
- Copy `data\*` → `C:\Program Files\obs-studio\data\obs-plugins\ancam-obs\`
- *(Or run `install-obs.ps1` as Administrator, or build the standalone installer in `installer/`.)*

### Linux
```bash
mkdir -p build
make
./linux/install.sh
```

### macOS
```bash
mkdir -p build
make
```

## Usage in OBS Studio
1. Open the **AnCamOBS** app on your Android phone.
2. In OBS Studio, click **+** under **Sources** → select **AnCamOBS**.
3. Pick your device from the **Device** list (USB ADB / Wi-Fi mDNS) or choose **Use WiFi IP** and enter the IP & Port (`4747`) displayed on your phone.
4. Choose your resolution and format (`AVC/H.264` recommended) and click **Activate**.
