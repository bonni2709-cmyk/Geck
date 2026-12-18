/* Geck Remote - minimal file logger (UTF-8, append). */
#include "file_log.h"
#include <windows.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>

static HANDLE g_log = INVALID_HANDLE_VALUE;
static CRITICAL_SECTION g_log_cs;
static int g_log_ready = 0;

void flog_open(const wchar_t *dir) {
    if (!g_log_ready) {
        InitializeCriticalSection(&g_log_cs);
        g_log_ready = 1;
    }
    wchar_t path[1024];
    _snwprintf(path, 1023, L"%ls\\geck.log", dir);
    path[1023] = 0;
    g_log = CreateFileW(path, FILE_APPEND_DATA, FILE_SHARE_READ | FILE_SHARE_WRITE, NULL,
                        OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL);
}

void flog_write(const char *fmt, ...) {
    if (g_log == INVALID_HANDLE_VALUE) return;
    SYSTEMTIME st;
    GetLocalTime(&st);
    char line[2048];
    int n = snprintf(line, sizeof(line), "%04d-%02d-%02d %02d:%02d:%02d.%03d ",
                     st.wYear, st.wMonth, st.wDay, st.wHour, st.wMinute, st.wSecond, st.wMilliseconds);
    va_list ap;
    va_start(ap, fmt);
    int m = vsnprintf(line + n, sizeof(line) - (size_t)n - 2, fmt, ap);
    va_end(ap);
    if (m < 0) m = 0;
    n += m;
    if (n > (int)sizeof(line) - 2) n = (int)sizeof(line) - 2;
    line[n++] = '\n';
    DWORD written = 0;
    EnterCriticalSection(&g_log_cs);
    WriteFile(g_log, line, (DWORD)n, &written, NULL);
    LeaveCriticalSection(&g_log_cs);
}

void flog_close(void) {
    if (g_log != INVALID_HANDLE_VALUE) {
        CloseHandle(g_log);
        g_log = INVALID_HANDLE_VALUE;
    }
}
