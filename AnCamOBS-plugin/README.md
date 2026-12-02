# AnCamOBS — OBS Studio Plugin (Watermark-Free)

**AnCamOBS** adalah plugin sumber kamera untuk **OBS Studio** yang bekerja bersama aplikasi Android **AnCamOBS** (`AnCamOBS-android`) untuk mengirim video dan audio dari HP Android ke OBS Studio **tanpa watermark**, dengan semua resolusi (hingga 4K UHD) terbuka secara default.

> Berbasis kode sumber terbuka `droidcam-obs-plugin` (GPLv2).

## Fitur
- **Tanpa Watermark** — Feed kamera langsung dari aplikasi Android AnCamOBS.
- **Semua Resolusi Terbuka** — 640×480, 1024×768, 1280×720, 1920×1080, 1920×1440, 2560×1440, hingga 3840×2160 (4K).
- **Codec Modern** — Mendukung H.264 (AVC), H.265 (HEVC), dan MJPEG + akselerasi hardware (D3D11VA / CUDA / VAAPI / VideoToolbox).
- **Audio AAC** — Dukungan streaming mikrofon HP secara opsional.
- **Koneksi Fleksibel**:
  - **Wi-Fi Auto-Discovery (mDNS)**: `_ancamobs._tcp.local.`
  - **Wi-Fi IP Manual** (default port `4747`)
  - **USB (ADB)** tanpa lag Wi-Fi
- **Tally Light** — Mengirim status `LIVE (Program)` / `PREVIEW` / `IDLE` dari OBS ke layar HP Android.

## Cara Build

### Windows (CMake + Visual Studio)
Prasyarat:
- Visual Studio (C++ Desktop Development)
- CMake 3.16+
- OBS Studio SDK (`libobs` headers & `obs.lib`), FFmpeg dev libs (`avcodec`, `avutil`), dan `libjpeg-turbo` (`turbojpeg`)

```powershell
cmake -B build -G "Visual Studio 17 2022" -A x64 `
  -DOBS_INCLUDE_DIR="C:/obs-deps/include" `
  -DOBS_LIB_DIR="C:/obs-deps/lib" `
  -DFFMPEG_INCLUDE_DIR="C:/ffmpeg/include" `
  -DFFMPEG_LIB_DIR="C:/ffmpeg/lib" `
  -DTURBOJPEG_INCLUDE_DIR="C:/libjpeg-turbo64/include" `
  -DTURBOJPEG_LIB_DIR="C:/libjpeg-turbo64/lib"

cmake --build build --config Release
```

Salin hasil build ke folder plugin OBS Studio:
- `build\Release\ancam-obs.dll` → `C:\Program Files\obs-studio\obs-plugins\64bit\`
- Folder `data\` → `C:\Program Files\obs-studio\data\obs-plugins\ancam-obs\`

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

## Cara Pakai di OBS Studio
1. Buka aplikasi **AnCamOBS** di HP Android.
2. Di OBS Studio, klik `+` pada panel **Sources** → pilih **AnCamOBS**.
3. Pilih perangkat Anda dari daftar (klik **Refresh Device List** untuk mDNS/USB) atau pilih **Use WiFi IP** lalu masukkan IP dan Port (`4747`) yang tampil di HP.
4. Pilih resolusi & format (`AVC/H.264` direkomendasikan) lalu klik **Activate**.
