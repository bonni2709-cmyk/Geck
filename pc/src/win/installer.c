/* Geck Remote - embedded ViGEmBus installer extraction + elevation helper. */
#include "installer.h"
#include "vigem.h"
#include <shellapi.h>
#include <shlobj.h>
#include <stdio.h>
#include <string.h>

#define GECK_RES_INSTALLER 301

int geck_is_elevated(void) {
    HANDLE tok = NULL;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &tok)) return 0;
    TOKEN_ELEVATION te;
    DWORD len = sizeof(te);
    int elevated = 0;
    if (GetTokenInformation(tok, TokenElevation, &te, len, &len)) elevated = te.TokenIsElevated ? 1 : 0;
    CloseHandle(tok);
    return elevated;
}

int geck_driver_installed(void) { return geck_vigem_driver_installed(); }

static int ensure_dir(const wchar_t *path) {
    DWORD attr = GetFileAttributesW(path);
    if (attr != INVALID_FILE_ATTRIBUTES && (attr & FILE_ATTRIBUTE_DIRECTORY)) return 0;
    wchar_t parent[1024];
    wcsncpy(parent, path, 1023);
    parent[1023] = 0;
    wchar_t *slash = wcsrchr(parent, L'\\');
    if (slash) {
        *slash = 0;
        if (parent[0] && parent[1] != 0) ensure_dir(parent);
    }
    return CreateDirectoryW(path, NULL) || GetLastError() == ERROR_ALREADY_EXISTS ? 0 : -1;
}

int geck_extract_driver_installer(char *out_path, int cap) {
    HRSRC res = FindResourceW(NULL, MAKEINTRESOURCEW(GECK_RES_INSTALLER), MAKEINTRESOURCEW(10) /* RT_RCDATA */);
    if (!res) return -1;
    DWORD size = SizeofResource(NULL, res);
    HGLOBAL h = LoadResource(NULL, res);
    if (!h || size == 0) return -1;
    const void *data = LockResource(h);
    if (!data) return -1;

    wchar_t local[1024];
    if (!GetEnvironmentVariableW(L"LOCALAPPDATA", local, 1024)) return -1;
    wchar_t dir[1200];
    swprintf(dir, 1199, L"%ls\\GeckRemote", local);
    ensure_dir(dir);

    wchar_t path[1300];
    swprintf(path, 1299, L"%ls\\ViGEmBus_Setup_1.22.0.exe", dir);
    HANDLE f = CreateFileW(path, GENERIC_WRITE, 0, NULL, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
    if (f == INVALID_HANDLE_VALUE) return -1;
    DWORD written = 0;
    BOOL ok = WriteFile(f, data, size, &written, NULL);
    CloseHandle(f);
    if (!ok || written != size) {
        DeleteFileW(path);
        return -1;
    }
    if (out_path && cap > 0) WideCharToMultiByte(CP_UTF8, 0, path, -1, out_path, cap, NULL, NULL);
    return 0;
}

int geck_shell_runas(const char *utf8_path, const char *utf8_params, DWORD *exit_code) {
    wchar_t wpath[1300], wparams[1024];
    MultiByteToWideChar(CP_UTF8, 0, utf8_path, -1, wpath, 1300);
    if (utf8_params) MultiByteToWideChar(CP_UTF8, 0, utf8_params, -1, wparams, 1024);
    else wparams[0] = 0;

    SHELLEXECUTEINFOW sei;
    memset(&sei, 0, sizeof(sei));
    sei.cbSize = sizeof(sei);
    sei.fMask = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_FLAG_NO_UI;
    sei.lpVerb = L"runas";
    sei.lpFile = wpath;
    sei.lpParameters = wparams[0] ? wparams : NULL;
    sei.nShow = SW_SHOWNORMAL;
    if (!ShellExecuteExW(&sei)) return -1;
    if (sei.hProcess) {
        WaitForSingleObject(sei.hProcess, 10 * 60 * 1000);
        DWORD code = 0;
        GetExitCodeProcess(sei.hProcess, &code);
        if (exit_code) *exit_code = code;
        CloseHandle(sei.hProcess);
    }
    return 0;
}
