# Install AnCamOBS plugin into OBS Studio (Windows x64)
# Jalankan sebagai Administrator jika menyalin ke Program Files,
# atau gunakan mode -UserOnly untuk install ke %ProgramData%\obs-studio\plugins\ancam-obs

param(
    [string]$ObsDir = "C:\Program Files\obs-studio"
)

$ErrorActionPreference = "Stop"
$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$dllSrc = Join-Path $scriptDir "build\Release\ancam-obs.dll"
$dataSrc = Join-Path $scriptDir "data"

if (-not (Test-Path $dllSrc)) {
    throw "File $dllSrc tidak ditemukan. Build plugin terlebih dahulu."
}

$pluginBinDst = Join-Path $ObsDir "obs-plugins\64bit"
$pluginDataDst = Join-Path $ObsDir "data\obs-plugins\ancam-obs"

New-Item -ItemType Directory -Force -Path $pluginBinDst | Out-Null
New-Item -ItemType Directory -Force -Path $pluginDataDst | Out-Null

Copy-Item -Force $dllSrc (Join-Path $pluginBinDst "ancam-obs.dll")
Copy-Item -Recurse -Force "$dataSrc\*" $pluginDataDst

Write-Host "Berhasil menginstall AnCamOBS ke:" -ForegroundColor Green
Write-Host "  DLL : $pluginBinDst\ancam-obs.dll"
Write-Host "  Data: $pluginDataDst"
Write-Host "Silakan buka/restart OBS Studio dan tambahkan source 'AnCamOBS'." -ForegroundColor Cyan
