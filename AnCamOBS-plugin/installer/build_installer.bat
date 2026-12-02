@echo off
call "C:\Program Files\Microsoft Visual Studio\2022\Community\VC\Auxiliary\Build\vcvars64.bat" >nul
cd /d "D:\App PC\AI\CamOBS\AnCamOBS-plugin\installer"
rc /nologo /fo installer.res installer.rc
if errorlevel 1 exit /b 1
cl /nologo /std:c++17 /O2 /MT /EHsc /DUNICODE /D_UNICODE installer.cpp installer.res /Fe:"D:\App PC\AI\CamOBS\AnCamOBS-OBS-Installer.exe" /link /SUBSYSTEM:WINDOWS /MANIFEST:EMBED /MANIFESTUAC:"level='requireAdministrator' uiAccess='false'" user32.lib gdi32.lib comctl32.lib shell32.lib ole32.lib advapi32.lib
if errorlevel 1 exit /b 1
echo === DEPENDENTS ===
dumpbin /DEPENDENTS "D:\App PC\AI\CamOBS\AnCamOBS-OBS-Installer.exe"
