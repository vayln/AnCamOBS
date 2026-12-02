#define UNICODE
#define _UNICODE
#define WIN32_LEAN_AND_MEAN

#include <windows.h>
#include <commctrl.h>
#include <shlobj.h>
#include <tlhelp32.h>
#include <shellapi.h>
#include <string>
#include <vector>
#include <filesystem>
#include <fstream>
#include "resource.h"

#pragma comment(lib, "comctl32.lib")
#pragma comment(lib, "shell32.lib")
#pragma comment(lib, "ole32.lib")
#pragma comment(lib, "advapi32.lib")

namespace fs = std::filesystem;

static const wchar_t* APP_TITLE = L"AnCamOBS — Installer Plugin OBS Studio (v1.0.0)";
static const wchar_t* UNINSTALL_REG_KEY = L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\AnCamOBS";

enum ControlIds {
    IDC_EDIT_PATH = 1001,
    IDC_BTN_BROWSE = 1002,
    IDC_BTN_INSTALL = 1003,
    IDC_BTN_UNINSTALL = 1004,
    IDC_BTN_CLOSE = 1005,
    IDC_STATUS_LABEL = 1006,
    IDC_PROGRESS = 1007,
};

static HWND g_hWnd = nullptr;
static HWND g_hEditPath = nullptr;
static HWND g_hStatus = nullptr;
static HWND g_hProgress = nullptr;
static HWND g_hBtnInstall = nullptr;
static HWND g_hBtnUninstall = nullptr;
static HFONT g_hFontNormal = nullptr;
static HFONT g_hFontBold = nullptr;
static HFONT g_hFontTitle = nullptr;

static std::wstring DetectObsPath() {
    HKEY hKey = nullptr;
    const wchar_t* regPaths[] = {
        L"SOFTWARE\\OBS Studio",
        L"SOFTWARE\\WOW6432Node\\OBS Studio"
    };
    for (const auto* rp : regPaths) {
        if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, rp, 0, KEY_READ, &hKey) == ERROR_SUCCESS) {
            wchar_t buf[MAX_PATH] = {};
            DWORD size = sizeof(buf);
            DWORD type = 0;
            if (RegQueryValueExW(hKey, nullptr, nullptr, &type, (LPBYTE)buf, &size) == ERROR_SUCCESS && buf[0] != 0) {
                RegCloseKey(hKey);
                if (fs::exists(buf)) return buf;
            }
            RegCloseKey(hKey);
        }
    }

    const wchar_t* fallbacks[] = {
        L"C:\\Program Files\\obs-studio",
        L"C:\\Program Files (x86)\\obs-studio",
        L"D:\\Program Files\\obs-studio"
    };
    for (const auto* fb : fallbacks) {
        if (fs::exists(fb)) return fb;
    }
    return L"C:\\Program Files\\obs-studio";
}

static bool IsObsRunning() {
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return false;
    PROCESSENTRY32W pe = {};
    pe.dwSize = sizeof(pe);
    bool found = false;
    if (Process32FirstW(snap, &pe)) {
        do {
            if (_wcsicmp(pe.szExeFile, L"obs64.exe") == 0 || _wcsicmp(pe.szExeFile, L"obs32.exe") == 0) {
                found = true;
                break;
            }
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
    return found;
}

static bool RunCommandHidden(const std::wstring& cmdLine) {
    STARTUPINFOW si = {};
    si.cb = sizeof(si);
    si.dwFlags = STARTF_USESHOWWINDOW;
    si.wShowWindow = SW_HIDE;
    PROCESS_INFORMATION pi = {};

    std::vector<wchar_t> cmdBuf(cmdLine.begin(), cmdLine.end());
    cmdBuf.push_back(L'\0');

    if (!CreateProcessW(nullptr, cmdBuf.data(), nullptr, nullptr, FALSE,
                        CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
        return false;
    }
    WaitForSingleObject(pi.hProcess, 60000);
    DWORD exitCode = 1;
    GetExitCodeProcess(pi.hProcess, &exitCode);
    CloseHandle(pi.hProcess);
    CloseHandle(pi.hThread);
    return exitCode == 0;
}

static void SetStatus(const std::wstring& text, int progress = -1) {
    if (g_hStatus) SetWindowTextW(g_hStatus, text.c_str());
    if (g_hProgress && progress >= 0) SendMessageW(g_hProgress, PBM_SETPOS, progress, 0);
}

static bool RegisterUninstaller(const std::wstring& obsDir, const std::wstring& uninstallerPath) {
    HKEY hKey = nullptr;
    if (RegCreateKeyExW(HKEY_LOCAL_MACHINE, UNINSTALL_REG_KEY, 0, nullptr, 0,
                        KEY_WRITE, nullptr, &hKey, nullptr) != ERROR_SUCCESS) {
        return false;
    }

    auto setStr = [&](const wchar_t* name, const std::wstring& val) {
        RegSetValueExW(hKey, name, 0, REG_SZ, (const BYTE*)val.c_str(),
                       (DWORD)((val.size() + 1) * sizeof(wchar_t)));
    };
    auto setDword = [&](const wchar_t* name, DWORD val) {
        RegSetValueExW(hKey, name, 0, REG_DWORD, (const BYTE*)&val, sizeof(DWORD));
    };

    setStr(L"DisplayName", L"AnCamOBS Plugin for OBS Studio");
    setStr(L"DisplayVersion", L"1.0.0");
    setStr(L"Publisher", L"AnCamOBS");
    setStr(L"InstallLocation", obsDir);
    setStr(L"UninstallString", L"\"" + uninstallerPath + L"\" --uninstall");
    setDword(L"NoModify", 1);
    setDword(L"NoRepair", 1);
    setDword(L"EstimatedSize", 500);

    RegCloseKey(hKey);
    return true;
}

static bool DoInstall(const std::wstring& obsDir, bool silent) {
    if (obsDir.empty() || !fs::exists(obsDir)) {
        if (!silent) {
            MessageBoxW(g_hWnd,
                L"Folder OBS Studio tidak ditemukan.\nPastikan path mengarah ke folder instalasi OBS Studio (misal: C:\\Program Files\\obs-studio).",
                APP_TITLE, MB_ICONERROR | MB_OK);
        }
        return false;
    }

    if (IsObsRunning()) {
        if (!silent) {
            int res = MessageBoxW(g_hWnd,
                L"OBS Studio sedang berjalan.\nTutup OBS Studio terlebih dahulu agar file plugin dapat disalin.\n\nKlik OK jika sudah ditutup, atau Cancel untuk membatalkan.",
                APP_TITLE, MB_ICONWARNING | MB_OKCANCEL);
            if (res != IDOK) return false;
            if (IsObsRunning()) {
                MessageBoxW(g_hWnd, L"OBS Studio masih berjalan. Instalasi dibatalkan.", APP_TITLE, MB_ICONERROR | MB_OK);
                return false;
            }
        }
    }

    SetStatus(L"Mengekstrak paket plugin AnCamOBS...", 25);

    HRSRC hRes = FindResourceW(nullptr, MAKEINTRESOURCEW(IDR_PAYLOAD_ZIP), RT_RCDATA);
    if (!hRes) {
        if (!silent) MessageBoxW(g_hWnd, L"Resource payload tidak ditemukan di installer.", APP_TITLE, MB_ICONERROR);
        return false;
    }
    HGLOBAL hMem = LoadResource(nullptr, hRes);
    DWORD resSize = SizeofResource(nullptr, hRes);
    const void* resData = LockResource(hMem);
    if (!resData || resSize == 0) return false;

    wchar_t tempDirBuf[MAX_PATH] = {};
    GetTempPathW(MAX_PATH, tempDirBuf);
    fs::path tempZip = fs::path(tempDirBuf) / L"ancamobs_payload.zip";

    {
        std::ofstream out(tempZip, std::ios::binary | std::ios::trunc);
        out.write(reinterpret_cast<const char*>(resData), resSize);
        if (!out.good()) {
            if (!silent) MessageBoxW(g_hWnd, L"Gagal menulis file sementara.", APP_TITLE, MB_ICONERROR);
            return false;
        }
    }

    SetStatus(L"Menyalin ancam-obs.dll dan file data ke OBS Studio...", 60);

    // Ensure destination folders exist
    std::error_code ec;
    fs::create_directories(fs::path(obsDir) / L"obs-plugins" / L"64bit", ec);
    fs::create_directories(fs::path(obsDir) / L"data" / L"obs-plugins" / L"ancam-obs", ec);

    std::wstring tarCmd = L"tar.exe -xf \"" + tempZip.wstring() + L"\" -C \"" + obsDir + L"\"";
    bool ok = RunCommandHidden(tarCmd);
    fs::remove(tempZip, ec);

    if (!ok || !fs::exists(fs::path(obsDir) / L"obs-plugins" / L"64bit" / L"ancam-obs.dll")) {
        SetStatus(L"Gagal menyalin file plugin!", 0);
        if (!silent) {
            MessageBoxW(g_hWnd,
                L"Gagal mengekstrak plugin ke folder OBS Studio.\nPastikan OBS Studio sudah ditutup dan Anda memiliki izin Administrator.",
                APP_TITLE, MB_ICONERROR | MB_OK);
        }
        return false;
    }

    SetStatus(L"Mendaftarkan uninstaller...", 85);

    wchar_t selfPath[MAX_PATH] = {};
    GetModuleFileNameW(nullptr, selfPath, MAX_PATH);
    fs::path uninstDst = fs::path(obsDir) / L"data" / L"obs-plugins" / L"ancam-obs" / L"AnCamOBS-Uninstaller.exe";
    fs::copy_file(selfPath, uninstDst, fs::copy_options::overwrite_existing, ec);
    RegisterUninstaller(obsDir, uninstDst.wstring());

    SetStatus(L"Instalasi AnCamOBS selesai! Silakan buka OBS Studio.", 100);
    if (!silent) {
        MessageBoxW(g_hWnd,
            L"Plugin AnCamOBS berhasil diinstall ke OBS Studio!\n\nLangkah selanjutnya:\n1. Buka OBS Studio\n2. Klik '+' di panel Sources -> pilih 'AnCamOBS'\n3. Hubungkan dengan aplikasi Android AnCamOBS (Tanpa Watermark).",
            APP_TITLE, MB_ICONINFORMATION | MB_OK);
    }
    return true;
}

static bool DoUninstall(const std::wstring& obsDir, bool silent) {
    if (IsObsRunning()) {
        if (!silent) {
            MessageBoxW(g_hWnd, L"Harap tutup OBS Studio terlebih dahulu sebelum uninstall.", APP_TITLE, MB_ICONWARNING | MB_OK);
        }
        return false;
    }

    SetStatus(L"Menghapus plugin AnCamOBS...", 50);

    std::error_code ec;
    fs::path dllPath = fs::path(obsDir) / L"obs-plugins" / L"64bit" / L"ancam-obs.dll";
    fs::path dataDir = fs::path(obsDir) / L"data" / L"obs-plugins" / L"ancam-obs";

    fs::remove(dllPath, ec);
    fs::remove_all(dataDir, ec);
    RegDeleteKeyW(HKEY_LOCAL_MACHINE, UNINSTALL_REG_KEY);

    SetStatus(L"Plugin AnCamOBS berhasil dihapus.", 100);
    if (!silent) {
        MessageBoxW(g_hWnd, L"Plugin AnCamOBS telah dihapus dari OBS Studio.", APP_TITLE, MB_ICONINFORMATION | MB_OK);
    }
    return true;
}

static void BrowseForObsFolder(HWND hWnd) {
    BROWSEINFOW bi = {};
    bi.hwndOwner = hWnd;
    bi.lpszTitle = L"Pilih folder instalasi OBS Studio (contoh: C:\\Program Files\\obs-studio)";
    bi.ulFlags = BIF_RETURNONLYFSDIRS | BIF_NEWDIALOGSTYLE;
    PIDLIST_ABSOLUTE pidl = SHBrowseForFolderW(&bi);
    if (pidl) {
        wchar_t path[MAX_PATH] = {};
        if (SHGetPathFromIDListW(pidl, path)) {
            SetWindowTextW(g_hEditPath, path);
        }
        CoTaskMemFree(pidl);
    }
}

static LRESULT CALLBACK WndProc(HWND hWnd, UINT msg, WPARAM wParam, LPARAM lParam) {
    switch (msg) {
        case WM_CREATE: {
            g_hFontTitle = CreateFontW(22, 0, 0, 0, FW_BOLD, FALSE, FALSE, FALSE,
                DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                DEFAULT_PITCH | FF_SWISS, L"Segoe UI");
            g_hFontBold = CreateFontW(15, 0, 0, 0, FW_SEMIBOLD, FALSE, FALSE, FALSE,
                DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                DEFAULT_PITCH | FF_SWISS, L"Segoe UI");
            g_hFontNormal = CreateFontW(15, 0, 0, 0, FW_NORMAL, FALSE, FALSE, FALSE,
                DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY,
                DEFAULT_PITCH | FF_SWISS, L"Segoe UI");

            HWND hTitle = CreateWindowW(L"STATIC", L"AnCamOBS — OBS Studio Plugin Installer",
                WS_CHILD | WS_VISIBLE, 20, 16, 480, 28, hWnd, nullptr, nullptr, nullptr);
            SendMessageW(hTitle, WM_SETFONT, (WPARAM)g_hFontTitle, TRUE);

            HWND hSub = CreateWindowW(L"STATIC",
                L"Plugin kamera Android untuk OBS Studio (Tanpa Watermark, H.264/HEVC/MJPEG, hingga 4K)",
                WS_CHILD | WS_VISIBLE, 20, 48, 490, 20, hWnd, nullptr, nullptr, nullptr);
            SendMessageW(hSub, WM_SETFONT, (WPARAM)g_hFontNormal, TRUE);

            HWND hLblPath = CreateWindowW(L"STATIC", L"Folder Instalasi OBS Studio:",
                WS_CHILD | WS_VISIBLE, 20, 86, 300, 20, hWnd, nullptr, nullptr, nullptr);
            SendMessageW(hLblPath, WM_SETFONT, (WPARAM)g_hFontBold, TRUE);

            std::wstring obsPath = DetectObsPath();
            g_hEditPath = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT", obsPath.c_str(),
                WS_CHILD | WS_VISIBLE | ES_AUTOHSCROLL, 20, 110, 390, 26,
                hWnd, (HMENU)IDC_EDIT_PATH, nullptr, nullptr);
            SendMessageW(g_hEditPath, WM_SETFONT, (WPARAM)g_hFontNormal, TRUE);

            HWND hBtnBrowse = CreateWindowW(L"BUTTON", L"Browse...",
                WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON, 420, 109, 90, 28,
                hWnd, (HMENU)IDC_BTN_BROWSE, nullptr, nullptr);
            SendMessageW(hBtnBrowse, WM_SETFONT, (WPARAM)g_hFontNormal, TRUE);

            g_hProgress = CreateWindowExW(0, PROGRESS_CLASSW, nullptr,
                WS_CHILD | WS_VISIBLE, 20, 154, 490, 18,
                hWnd, (HMENU)IDC_PROGRESS, nullptr, nullptr);
            SendMessageW(g_hProgress, PBM_SETRANGE, 0, MAKELPARAM(0, 100));

            g_hStatus = CreateWindowW(L"STATIC", L"Siap menginstall plugin AnCamOBS ke OBS Studio.",
                WS_CHILD | WS_VISIBLE, 20, 180, 490, 20,
                hWnd, (HMENU)IDC_STATUS_LABEL, nullptr, nullptr);
            SendMessageW(g_hStatus, WM_SETFONT, (WPARAM)g_hFontNormal, TRUE);

            g_hBtnInstall = CreateWindowW(L"BUTTON", L"Install Plugin",
                WS_CHILD | WS_VISIBLE | BS_DEFPUSHBUTTON, 20, 218, 150, 34,
                hWnd, (HMENU)IDC_BTN_INSTALL, nullptr, nullptr);
            SendMessageW(g_hBtnInstall, WM_SETFONT, (WPARAM)g_hFontBold, TRUE);

            g_hBtnUninstall = CreateWindowW(L"BUTTON", L"Uninstall",
                WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON, 182, 218, 110, 34,
                hWnd, (HMENU)IDC_BTN_UNINSTALL, nullptr, nullptr);
            SendMessageW(g_hBtnUninstall, WM_SETFONT, (WPARAM)g_hFontNormal, TRUE);

            HWND hBtnClose = CreateWindowW(L"BUTTON", L"Tutup",
                WS_CHILD | WS_VISIBLE | BS_PUSHBUTTON, 420, 218, 90, 34,
                hWnd, (HMENU)IDC_BTN_CLOSE, nullptr, nullptr);
            SendMessageW(hBtnClose, WM_SETFONT, (WPARAM)g_hFontNormal, TRUE);
            return 0;
        }
        case WM_COMMAND: {
            int id = LOWORD(wParam);
            if (id == IDC_BTN_BROWSE) {
                BrowseForObsFolder(hWnd);
            } else if (id == IDC_BTN_INSTALL) {
                wchar_t buf[MAX_PATH] = {};
                GetWindowTextW(g_hEditPath, buf, MAX_PATH);
                DoInstall(buf, false);
            } else if (id == IDC_BTN_UNINSTALL) {
                wchar_t buf[MAX_PATH] = {};
                GetWindowTextW(g_hEditPath, buf, MAX_PATH);
                if (MessageBoxW(hWnd, L"Hapus plugin AnCamOBS dari OBS Studio?", APP_TITLE, MB_YESNO | MB_ICONQUESTION) == IDYES) {
                    DoUninstall(buf, false);
                }
            } else if (id == IDC_BTN_CLOSE) {
                PostQuitMessage(0);
            }
            return 0;
        }
        case WM_CTLCOLORSTATIC: {
            HDC hdc = (HDC)wParam;
            SetBkMode(hdc, TRANSPARENT);
            return (LRESULT)GetSysColorBrush(COLOR_WINDOW);
        }
        case WM_DESTROY:
            if (g_hFontNormal) DeleteObject(g_hFontNormal);
            if (g_hFontBold) DeleteObject(g_hFontBold);
            if (g_hFontTitle) DeleteObject(g_hFontTitle);
            PostQuitMessage(0);
            return 0;
    }
    return DefWindowProcW(hWnd, msg, wParam, lParam);
}

int WINAPI wWinMain(HINSTANCE hInstance, HINSTANCE, PWSTR lpCmdLine, int nCmdShow) {
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);

    INITCOMMONCONTROLSEX icc = { sizeof(icc), ICC_PROGRESS_CLASS };
    InitCommonControlsEx(&icc);

    std::wstring cmd = lpCmdLine ? lpCmdLine : L"";
    if (cmd.find(L"/S") != std::wstring::npos || cmd.find(L"--silent") != std::wstring::npos) {
        bool ok = DoInstall(DetectObsPath(), true);
        CoUninitialize();
        return ok ? 0 : 1;
    }
    if (cmd.find(L"--uninstall") != std::wstring::npos) {
        if (MessageBoxW(nullptr, L"Hapus plugin AnCamOBS dari OBS Studio?", APP_TITLE, MB_YESNO | MB_ICONQUESTION) == IDYES) {
            DoUninstall(DetectObsPath(), false);
        }
        CoUninitialize();
        return 0;
    }

    WNDCLASSW wc = {};
    wc.lpfnWndProc = WndProc;
    wc.hInstance = hInstance;
    wc.hbrBackground = (HBRUSH)(COLOR_WINDOW + 1);
    wc.hCursor = LoadCursorW(nullptr, IDC_ARROW);
    wc.lpszClassName = L"AnCamOBSInstallerWnd";
    RegisterClassW(&wc);

    int width = 545;
    int height = 305;
    int sx = (GetSystemMetrics(SM_CXSCREEN) - width) / 2;
    int sy = (GetSystemMetrics(SM_CYSCREEN) - height) / 2;

    g_hWnd = CreateWindowExW(
        0, wc.lpszClassName, APP_TITLE,
        WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX,
        sx, sy, width, height,
        nullptr, nullptr, hInstance, nullptr
    );

    ShowWindow(g_hWnd, nCmdShow);
    UpdateWindow(g_hWnd);

    MSG msg;
    while (GetMessageW(&msg, nullptr, 0, 0)) {
        TranslateMessage(&msg);
        DispatchMessageW(&msg);
    }

    CoUninitialize();
    return 0;
}
