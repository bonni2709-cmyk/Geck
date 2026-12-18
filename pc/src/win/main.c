/* Geck Remote - Windows GUI application (Win32).
 * Turns an Android phone into a wireless remote for ProTanki / mouse / gamepad.
 */
#define WIN32_LEAN_AND_MEAN
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <windowsx.h>
#include <commctrl.h>
#include <shellapi.h>
#include <objbase.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "core/connection.h"
#include "core/keys.h"
#include "core/motion.h"
#include "core/crypto.h"
#include "net.h"
#include "netinfo.h"
#include "input_inject.h"
#include "installer.h"
#include "vigem.h"
#include "file_log.h"
#include "qrcodegen.h"

#define ID_TIMER_POLL 1
#define ID_TIMER_QR   2

#define IDC_ADAPTER_COMBO 1001
#define IDC_BTN_NEWCODE   1002
#define IDC_BTN_DRIVER    1003
#define IDC_BTN_FIREWALL  1004
#define IDC_BTN_COPY      1005
#define IDC_CHK_WASD      1006
#define IDC_CHK_MOUSEACC  1007
#define IDC_LOG_EDIT      1008
#define IDC_STATIC_DRV    1009
#define IDC_STATIC_INFO   1010
#define IDC_STATIC_ADDR   1011
#define IDC_BTN_QRBACK    1012

#define WM_APP_NET (WM_APP + 1)

static HINSTANCE g_inst;
static HWND g_hwnd;
static HFONT g_font, g_font_big, g_font_code, g_font_bold;
static HBRUSH g_bg_brush;

static geck_net g_net;
static geck_adapter g_adapters[16];
static int g_adapter_count = 0;
static int g_adapter_selected = 0;
static unsigned short g_port = GECK_DEFAULT_PORT;
static char g_qr_text[256];
static uint8_t g_qr[qrcodegen_BUFFER_LEN_MAX];
static int g_qr_size = 0;
static int g_qr_ready = 0;

static geck_input_state g_input;
static geck_vigem *g_vigem = NULL;
static int g_vigem_state = 0; /* 0 = off, 1 = active, -1 = error */
static char g_vigem_err[64];

static geck_client *g_active_client = NULL;
static int g_active_mode = GECK_MODE_PROTANKI;
static int g_use_wasd = 1;

static int g_driver_installed = 0;
static int g_last_ready_count = -1;
static int g_last_client_count = -1;

static RECT g_qr_rect;
static RECT g_status_rect;

static void add_log(const char *utf8);
static void update_ui_state(void);


/* ---------------- net callbacks ---------------- */

static void net_log(void *user, const char *utf8) { (void)user; add_log(utf8); }

static void net_changed(void *user) {
    (void)user;
    PostMessageW(g_hwnd, WM_APP_NET, 0, 0);
}

static void net_input(void *user, geck_client *c, const geck_input_frame *f) {
    (void)user;
    if (c != g_active_client) g_active_client = c;

    if (c->conn.keymap_set && c->conn.state == GECK_ST_READY) {
        /* Only copy when keymap actually changed: compare */
        static uint8_t last_map[GECK_ACTION_COUNT];
        static int have_last = 0;
        if (!have_last || memcmp(last_map, c->conn.keymap, GECK_ACTION_COUNT) != 0) {
            geck_input_release_all(&g_input);
            memcpy(g_input.action_keycode, c->conn.keymap, GECK_ACTION_COUNT);
            memcpy(last_map, c->conn.keymap, GECK_ACTION_COUNT);
            have_last = 1;
            add_log("Раскладка клавиш обновлена с телефона");
        }
    }
    if (!g_use_wasd) {
        /* arrow layout: swap W/S/A/D action mappings for motion only if user picked arrows */
        static unsigned char arrows[GECK_ACTION_COUNT];
        static int arrows_ready = 0;
        if (!arrows_ready) { geck_arrow_keymap(arrows); arrows_ready = 1; }
        /* We keep remap from phone authoritative; the checkbox only affects
           default actions not remapped: handled via g_input default map at save time. */
        (void)arrows;
    }

    switch (g_active_mode) {
        case GECK_MODE_PROTANKI:
            geck_apply_protanki(&g_input, f);
            break;
        case GECK_MODE_MOUSE:
            geck_apply_mouse(&g_input, f);
            break;
        case GECK_MODE_GAMEPAD: {
            if (g_vigem_state == 1 && g_vigem) {
                geck_apply_gamepad(&g_input, f, NULL, NULL);
                int rc = geck_vigem_submit(g_vigem, g_input.pad_buttons, g_input.trig_l, g_input.trig_r,
                                           g_input.lx, g_input.ly, g_input.rx, g_input.ry);
                if (rc != 0) {
                    static int reported = 0;
                    if (reported < 3) {
                        reported++;
                        add_log("Геймпад: Windows не принял отчёт виртуального контроллера (повтор при следующем кадре)");
                    }
                }
            }
            break;
        }
        default:
            break;
    }
}

static void net_mode(void *user, geck_client *c, int mode) {
    (void)user;
    if (mode < 0 || mode > 2) return;
    g_active_mode = mode;
    geck_input_release_all(&g_input);
    const char *name = mode == GECK_MODE_PROTANKI ? "ProTanki (клавиши)" : (mode == GECK_MODE_MOUSE ? "Мышь" : "Виртуальный геймпад");
    char m[128];
    snprintf(m, sizeof(m), "Режим переключён: %s", name);
    add_log(m);

    if (mode == GECK_MODE_GAMEPAD) {
        /* driver may have been installed since the last periodic check */
        g_driver_installed = geck_driver_installed();
        if (!g_driver_installed) {
            g_vigem_state = -1;
            strcpy(g_vigem_err, "no_driver");
            add_log("Геймпад: драйвер ViGEmBus не установлен — нажмите «Установить драйвер ViGEmBus»");
            geck_net_send_status(&g_net, c, "\x01Геймпад недоступен: на ПК не установлен драйвер ViGEmBus. Установите его кнопкой в окне Geck Remote.");
            update_ui_state();
            PostMessageW(g_hwnd, WM_APP_NET, 0, 0);
        } else if (!g_vigem) {
            const char *err = NULL;
            g_vigem = geck_vigem_create(&err);
            if (g_vigem) {
                g_vigem_state = 1;
                char okmsg[128];
                snprintf(okmsg, sizeof(okmsg), "Геймпад: виртуальный Xbox 360 подключён (ViGEmBus, слот %d)", geck_vigem_serial(g_vigem));
                add_log(okmsg);
                geck_net_send_status(&g_net, c, "Геймпад: виртуальный Xbox 360 готов к работе.");
            } else {
                g_vigem_state = -1;
                snprintf(g_vigem_err, sizeof(g_vigem_err), "%s", err ? err : "error");
                char emsg[256];
                snprintf(emsg, sizeof(emsg), "Геймпад: не удалось создать виртуальный контроллер (ViGEmBus, код: %s). Попробуйте переустановить драйвер и перезагрузить ПК.", g_vigem_err);
                add_log(emsg);
                geck_net_send_status(&g_net, c, "\x01Не удалось создать виртуальный геймпад (ViGEmBus). Проверьте драйвер в окне ПК.");
            }
        } else {
            g_vigem_state = 1;
        }
    } else {
        if (g_vigem) {
            geck_vigem_destroy(g_vigem);
            g_vigem = NULL;
        }
        g_vigem_state = 0;
    }
    PostMessageW(g_hwnd, WM_APP_NET, 0, 0);
}

static void net_keymap(void *user, geck_client *c) {
    (void)user; (void)c;
    PostMessageW(g_hwnd, WM_APP_NET, 0, 0);
}

static void net_message(void *user, geck_client *c, uint8_t type, const uint8_t *payload, size_t len) {
    (void)user; (void)c;
    if (type == GECK_MSG_STATUS && len > 1) {
        char msg[512];
        size_t n = len - 1;
        if (n > sizeof(msg) - 1) n = sizeof(msg) - 1;
        memcpy(msg, payload + 1, n);
        msg[n] = 0;
        if (msg[0]) add_log(msg);
    }
}

/* ---------------- UI helpers ---------------- */

static void add_log(const char *utf8) {
    HWND edit = GetDlgItem(g_hwnd, IDC_LOG_EDIT);
    if (!edit) return;
    wchar_t w[1024];
    MultiByteToWideChar(CP_UTF8, 0, utf8, -1, w, 1024);
    int len = GetWindowTextLengthW(edit);
    if (len > 24000) {
        SendMessageW(edit, EM_SETSEL, 0, len - 16000);
        SendMessageW(edit, EM_REPLACESEL, FALSE, (LPARAM)L"");
    }
    SendMessageW(edit, EM_SETSEL, (WPARAM)-1, (LPARAM)-1);
    wchar_t line[1200];
    swprintf(line, 1199, L"%ls\r\n", w);
    SendMessageW(edit, EM_REPLACESEL, FALSE, (LPARAM)line);
    SendMessageW(edit, EM_SCROLLCARET, 0, 0);
    flog_write("%s", utf8);
}

static void rebuild_qr(void) {
    const char *ip = g_adapter_count > 0 ? g_adapters[g_adapter_selected].ip : "127.0.0.1";
    snprintf(g_qr_text, sizeof(g_qr_text), "geck://%s:%u/%s", ip, (unsigned)g_port, g_net.code);
    uint8_t temp[qrcodegen_BUFFER_LEN_MAX];
    g_qr_ready = qrcodegen_encodeText(g_qr_text, temp, g_qr, qrcodegen_Ecc_MEDIUM,
                                      qrcodegen_VERSION_MIN, 10, qrcodegen_Mask_AUTO, true) ? 1 : 0;
    g_qr_size = g_qr_ready ? qrcodegen_getSize(g_qr) : 0;
    InvalidateRect(g_hwnd, &g_qr_rect, FALSE);
}

static void update_ui_state(void) {
    HWND combo = GetDlgItem(g_hwnd, IDC_ADAPTER_COMBO);
    if (combo && g_adapter_count > 0) {
        if (SendMessageW(combo, CB_GETCOUNT, 0, 0) != g_adapter_count) {
            SendMessageW(combo, CB_RESETCONTENT, 0, 0);
            for (int i = 0; i < g_adapter_count; i++) {
                wchar_t label[400];
                wchar_t wname[128], wip[64];
                MultiByteToWideChar(CP_UTF8, 0, g_adapters[i].name, -1, wname, 128);
                MultiByteToWideChar(CP_UTF8, 0, g_adapters[i].ip, -1, wip, 64);
                swprintf(label, 399, L"%ls — %ls%ls", wip, wname, g_adapters[i].is_virtual ? L" (виртуальный)" : L"");
                SendMessageW(combo, CB_ADDSTRING, 0, (LPARAM)label);
            }
            SendMessageW(combo, CB_SETCURSEL, g_adapter_selected, 0);
        }
    }

    /* address line */
    HWND addr = GetDlgItem(g_hwnd, IDC_STATIC_ADDR);
    if (addr) {
        wchar_t text[512];
        const char *ip = g_adapter_count > 0 ? g_adapters[g_adapter_selected].ip : "нет сети";
        wchar_t wip[64], wcode[32];
        MultiByteToWideChar(CP_UTF8, 0, ip, -1, wip, 64);
        MultiByteToWideChar(CP_UTF8, 0, g_net.code, -1, wcode, 32);
        swprintf(text, 511, L"Адрес для ручного ввода:  %ls : %u    Код:  %ls", wip, (unsigned)g_port, wcode);
        SetWindowTextW(addr, text);
    }

    /* driver button text */
    HWND drv = GetDlgItem(g_hwnd, IDC_BTN_DRIVER);
    if (drv) {
        if (g_driver_installed) SetWindowTextW(drv, L"Драйвер ViGEmBus установлен ✓");
        else SetWindowTextW(drv, L"Установить драйвер ViGEmBus (геймпад)");
        EnableWindow(drv, !g_driver_installed);
    }
    HWND fw = GetDlgItem(g_hwnd, IDC_BTN_FIREWALL);
    if (fw) SetWindowTextW(fw, L"Разрешить в брандмауэре Windows");

    HWND st = GetDlgItem(g_hwnd, IDC_STATIC_DRV);
    if (st) {
        wchar_t text[512];
        if (g_driver_installed && g_vigem_state == 1)
            swprintf(text, 511, L"ViGEmBus: установлен. Виртуальный геймпад активен (слот %d): он уже виден в Windows как Xbox 360 Controller.", geck_vigem_serial(g_vigem));
        else if (g_driver_installed)
            swprintf(text, 511, L"ViGEmBus: установлен. Виртуальный геймпад создаётся при включении режима «Геймпад» на телефоне.");
        else swprintf(text, 511, L"ViGEmBus: не установлен. Для режима «Геймпад» нужен драйвер (нажмите кнопку выше — Windows запросит подтверждение).");
        SetWindowTextW(st, text);
    }
    InvalidateRect(g_hwnd, &g_status_rect, FALSE);
    InvalidateRect(g_hwnd, &g_qr_rect, FALSE);
}

static void toggle_wasd_defaults(void) {
    geck_input_state tmp;
    geck_input_state *st = &g_input;
    (void)tmp;
    if (g_use_wasd) geck_default_keymap(st->action_keycode);
    else geck_arrow_keymap(st->action_keycode);
}

/* ---------------- painting ---------------- */

static void paint_ui(HDC hdc) {
    RECT rc;
    GetClientRect(g_hwnd, &rc);
    RECT card = {16, 16, rc.right - 16, 160};
    HBRUSH card_bg = CreateSolidBrush(RGB(34, 40, 46));
    HPEN card_pen = CreatePen(PS_SOLID, 1, RGB(58, 66, 74));
    HGDIOBJ old_b = SelectObject(hdc, card_bg);
    HGDIOBJ old_p = SelectObject(hdc, card_pen);
    RoundRect(hdc, card.left, card.top, card.right, card.bottom, 12, 12);
    SelectObject(hdc, old_b);
    SelectObject(hdc, old_p);
    DeleteObject(card_bg);
    DeleteObject(card_pen);

    geck_client *ready = geck_net_first_ready(&g_net);
    int total_clients = 0;
    for (geck_client *c = g_net.clients; c; c = c->next) total_clients++;

    COLORREF dot = RGB(120, 130, 140);
    static wchar_t status_line[320];
    if (ready) {
        dot = RGB(64, 220, 140);
        wchar_t wname[128];
        MultiByteToWideChar(CP_UTF8, 0, ready->conn.peer_name[0] ? ready->conn.peer_name : "Android", -1, wname, 128);
        const wchar_t *mname = g_active_mode == GECK_MODE_PROTANKI ? L"ProTanki (клавиши)" : (g_active_mode == GECK_MODE_MOUSE ? L"Мышь" : L"Геймпад");
        swprintf(status_line, 319, L"Подключено: %ls   •   режим: %ls   •   RTT: %u мс", wname, mname, (unsigned)ready->rtt_ms);
    } else if (total_clients > 0) {
        dot = RGB(240, 190, 60);
        swprintf(status_line, 319, L"Телефон подключается: проверка кода привязки…");
    } else {
        swprintf(status_line, 319, L"Ожидание подключения телефона…");
    }

    HBRUSH dotb = CreateSolidBrush(dot);
    HGDIOBJ ob2 = SelectObject(hdc, dotb);
    HPEN nopen = (HPEN)GetStockObject(NULL_PEN);
    HGDIOBJ op_old = SelectObject(hdc, nopen);
    Ellipse(hdc, 34, 36, 58, 60);
    SelectObject(hdc, ob2);
    SelectObject(hdc, op_old);
    DeleteObject(dotb);

    SelectObject(hdc, g_font_bold);
    SetTextColor(hdc, RGB(235, 240, 245));
    RECT tr = {70, 28, rc.right - 288, 62};
    DrawTextW(hdc, status_line, -1, &tr, DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS);

    SelectObject(hdc, g_font);
    SetTextColor(hdc, RGB(160, 172, 184));
    RECT tr2 = {70, 60, rc.right - 288, 84};
    const wchar_t *hint = L"Канал зашифрован: X25519 + ChaCha20-Poly1305 (ключ из кода привязки)";
    if (!ready && total_clients == 0) hint = L"Откройте Geck Remote на телефоне и отсканируйте QR-код справа";
    DrawTextW(hdc, hint, -1, &tr2, DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS);

    /* pairing code */
    SelectObject(hdc, g_font);
    SetTextColor(hdc, RGB(150, 162, 174));
    RECT crl = {24, 92, rc.right - 288, 114};
    DrawTextW(hdc, L"Код привязки (вводится автоматически из QR; действует, пока открыто окно)", -1, &crl, DT_LEFT | DT_VCENTER | DT_SINGLELINE | DT_END_ELLIPSIS);

    wchar_t wcode[32];
    MultiByteToWideChar(CP_UTF8, 0, g_net.code, -1, wcode, 32);
    SelectObject(hdc, g_font_code);
    SetTextColor(hdc, RGB(64, 220, 140));
    RECT cr = {24, 112, rc.right - 288, 156};
    DrawTextW(hdc, wcode, -1, &cr, DT_LEFT | DT_VCENTER | DT_SINGLELINE);

    /* QR panel on the right */
    RECT qrpanel = {rc.right - 276, 16, rc.right - 16, 16 + 250};
    HBRUSH qb = CreateSolidBrush(RGB(240, 243, 246));
    HGDIOBJ ob3 = SelectObject(hdc, qb);
    HPEN qp = CreatePen(PS_SOLID, 1, RGB(200, 206, 214));
    HGDIOBJ op3 = SelectObject(hdc, qp);
    RoundRect(hdc, qrpanel.left, qrpanel.top, qrpanel.right, qrpanel.bottom, 14, 14);
    SelectObject(hdc, ob3);
    SelectObject(hdc, op3);
    DeleteObject(qb);
    DeleteObject(qp);

    if (g_qr_ready) {
        int avail = qrpanel.right - qrpanel.left;
        int cell = (avail - 24) / (g_qr_size + 4);
        if (cell < 1) cell = 1;
        int total = cell * (g_qr_size + 4);
        int ox = qrpanel.left + (avail - total) / 2;
        int oy = qrpanel.top + ((qrpanel.bottom - qrpanel.top) - total) / 2;
        HBRUSH black = CreateSolidBrush(RGB(16, 20, 24));
        for (int y = 0; y < g_qr_size; y++) {
            for (int x = 0; x < g_qr_size; x++) {
                if (qrcodegen_getModule(g_qr, x, y)) {
                    RECT r = {ox + (x + 2) * cell, oy + (y + 2) * cell, ox + (x + 3) * cell, oy + (y + 3) * cell};
                    FillRect(hdc, &r, black);
                }
            }
        }
        DeleteObject(black);
    } else {
        SetTextColor(hdc, RGB(80, 90, 100));
        RECT r = {qrpanel.left, qrpanel.top + 100, qrpanel.right, qrpanel.top + 140};
        DrawTextW(hdc, L"QR-код недоступен", -1, &r, DT_CENTER | DT_VCENTER | DT_SINGLELINE);
    }
    SetTextColor(hdc, RGB(150, 162, 174));
    RECT qrl = {qrpanel.left - 40, qrpanel.bottom + 4, qrpanel.right, qrpanel.bottom + 26};
    DrawTextW(hdc, L"Сканируйте QR-код в приложении", -1, &qrl, DT_CENTER | DT_VCENTER | DT_SINGLELINE);

    /* separator line */
    HPEN sep = CreatePen(PS_SOLID, 1, RGB(48, 56, 64));
    HGDIOBJ os = SelectObject(hdc, sep);
    MoveToEx(hdc, 16, 180, NULL);
    LineTo(hdc, rc.right - 16, 180);
    SelectObject(hdc, os);
    DeleteObject(sep);

    SelectObject(hdc, g_font);
}

/* ---------------- window proc ---------------- */

static void do_new_code(void) {
    geck_client *c = g_net.clients;
    while (c) {
        geck_client *nx = c->next;
        if (c->sock != INVALID_SOCKET) geck_net_close_client(&g_net, c, "code_changed");
        c = nx;
    }
    geck_net_new_code(&g_net, g_net.code);
    rebuild_qr();
    update_ui_state();
    char m[128];
    snprintf(m, sizeof(m), "Код привязки изменён: %s (старые подключения закрыты)", g_net.code);
    add_log(m);
}

static void do_copy_address(void) {
    const char *ip = g_adapter_count > 0 ? g_adapters[g_adapter_selected].ip : "127.0.0.1";
    char text[128];
    snprintf(text, sizeof(text), "%s:%u код %s", ip, (unsigned)g_port, g_net.code);
    wchar_t w[160];
    MultiByteToWideChar(CP_UTF8, 0, text, -1, w, 160);
    if (OpenClipboard(g_hwnd)) {
        EmptyClipboard();
        size_t bytes = (wcslen(w) + 1) * sizeof(wchar_t);
        HGLOBAL h = GlobalAlloc(GMEM_MOVEABLE, bytes);
        if (h) {
            void *p = GlobalLock(h);
            memcpy(p, w, bytes);
            GlobalUnlock(h);
            SetClipboardData(CF_UNICODETEXT, h);
        }
        CloseClipboard();
        add_log("Адрес и код скопированы в буфер обмена");
    }
}

static void do_install_driver(void) {
    if (g_driver_installed) return;
    char path[1024];
    add_log("Извлечение установщика ViGEmBus...");
    if (geck_extract_driver_installer(path, sizeof(path)) != 0) {
        add_log("Не удалось извлечь установщик драйвера (ресурс недоступен)");
        MessageBoxW(g_hwnd, L"Не удалось извлечь встроенный установщик ViGEmBus.", L"Geck Remote", MB_OK | MB_ICONERROR);
        return;
    }
    int r = MessageBoxW(g_hwnd,
        L"Сейчас Windows запросит права администратора для установки драйвера ViGEmBus 1.22.0 "
        L"(от Nefarius Software Solutions, открытый исходный код).\n\n"
        L"Драйвер создаёт виртуальный геймпад Xbox 360. Он нужен только для режима «Геймпад»; "
        L"для ProTanki и режима мыши драйвер не требуется.\n\nПродолжить?",
        L"Установка ViGEmBus", MB_YESNO | MB_ICONQUESTION);
    if (r != IDYES) return;
    DWORD code = 0;
    add_log("Запуск установщика ViGEmBus (запрошено повышение прав)...");
    if (geck_shell_runas(path, "/quiet /norestart", &code) != 0) {
        add_log("Установка отменена или не запущена (UAC)");
        MessageBoxW(g_hwnd, L"Установка не запущена: запрос прав администратора отклонён.", L"Geck Remote", MB_OK | MB_ICONWARNING);
        return;
    }
    char m[128];
    snprintf(m, sizeof(m), "Установщик ViGEmBus завершён, код %lu", (unsigned long)code);
    add_log(m);
    g_driver_installed = geck_driver_installed();
    if (g_driver_installed) add_log("ViGEmBus установлен — можно включать режим «Геймпад»");
    else add_log("ViGEmBus пока не обнаружен. Иногда требуется перезагрузка или повторный запуск установщика.");
    update_ui_state();
}

static void do_firewall(void) {
    char cmd[512];
    snprintf(cmd, sizeof(cmd),
             "advfirewall firewall add rule name=\"Geck Remote TCP %u\" dir=in action=allow protocol=TCP localport=%u profile=private,domain",
             (unsigned)g_port, (unsigned)g_port);
    char exe[MAX_PATH];
    GetSystemDirectoryA(exe, MAX_PATH);
    strncat(exe, "\\netsh.exe", MAX_PATH - strlen(exe) - 1);
    DWORD code = 0;
    add_log("Добавление правила брандмауэра (запрошены права администратора)...");
    if (geck_shell_runas(exe, cmd, &code) != 0) {
        add_log("Правило брандмауэра не добавлено: запрос прав отклонён");
        MessageBoxW(g_hwnd, L"Правило брандмауэра не добавлено (запрос администратора отклонён).\n"
                            L"При первом запуске Windows уже мог показать окно «Разрешить доступ» — "
                            L"достаточно было нажать «Разрешить».", L"Geck Remote", MB_OK | MB_ICONWARNING);
        return;
    }
    char m[128];
    snprintf(m, sizeof(m), "Правило брандмауэра добавлено (код %lu)", (unsigned long)code);
    add_log(m);
    MessageBoxW(g_hwnd, L"Готово: входящие подключения на порт открыты для частных и доменных сетей.", L"Geck Remote", MB_OK | MB_ICONINFORMATION);
}

static void on_combo_change(void) {
    HWND combo = GetDlgItem(g_hwnd, IDC_ADAPTER_COMBO);
    int sel = (int)SendMessageW(combo, CB_GETCURSEL, 0, 0);
    if (sel >= 0 && sel < g_adapter_count) {
        g_adapter_selected = sel;
        rebuild_qr();
        update_ui_state();
        char m[200];
        snprintf(m, sizeof(m), "Выбран сетевой адаптер: %s (%s)", g_adapters[sel].name, g_adapters[sel].ip);
        add_log(m);
    }
}


static int g_controls_created = 0;

static HWND mk_ctl(const wchar_t *cls, const wchar_t *text, DWORD style, DWORD ex,
                   int x, int y, int w, int h, int id) {
    HWND c = CreateWindowExW(ex, cls, text, WS_CHILD | WS_VISIBLE | style, x, y, w, h, g_hwnd, (HMENU)(INT_PTR)id, g_inst, NULL);
    if (c) SendMessageW(c, WM_SETFONT, (WPARAM)g_font, TRUE);
    return c;
}

static void layout_controls(HWND hwnd, int W, int H) {
    if (!g_controls_created) {
        g_controls_created = 1;
        mk_ctl(L"STATIC", L"Сетевой адаптер (для QR-кода), если их несколько:", SS_LEFT, 0, 16, 190, 420, 20, IDC_STATIC_INFO);
        HWND combo = mk_ctl(L"COMBOBOX", L"", CBS_DROPDOWNLIST | WS_VSCROLL | WS_TABSTOP, 0, 16, 212, 400, 26, IDC_ADAPTER_COMBO);
        (void)combo;
        SendMessageW(GetDlgItem(hwnd, IDC_ADAPTER_COMBO), CB_SETDROPPEDWIDTH, 400, 0);
        mk_ctl(L"STATIC", L"", SS_LEFT, 0, 16, 246, 560, 22, IDC_STATIC_ADDR);

        mk_ctl(L"BUTTON", L"Новый код привязки", BS_PUSHBUTTON | WS_TABSTOP, 0, 16, 280, 180, 30, IDC_BTN_NEWCODE);
        mk_ctl(L"BUTTON", L"Копировать адрес и код", BS_PUSHBUTTON | WS_TABSTOP, 0, 202, 280, 190, 30, IDC_BTN_COPY);
        mk_ctl(L"BUTTON", L"Установить драйвер ViGEmBus (геймпад)", BS_PUSHBUTTON | WS_TABSTOP, 0, 16, 318, 280, 30, IDC_BTN_DRIVER);
        mk_ctl(L"BUTTON", L"Разрешить в брандмауэре Windows", BS_PUSHBUTTON | WS_TABSTOP, 0, 302, 318, 250, 30, IDC_BTN_FIREWALL);

        mk_ctl(L"STATIC", L"", SS_LEFT, 0, 16, 356, 560, 40, IDC_STATIC_DRV);

        HWND edit = CreateWindowExW(WS_EX_CLIENTEDGE, L"EDIT", L"", WS_CHILD | WS_VISIBLE | ES_MULTILINE | ES_AUTOVSCROLL | ES_READONLY | WS_VSCROLL,
            16, 408, 560, 240, hwnd, (HMENU)(INT_PTR)IDC_LOG_EDIT, g_inst, NULL);
        SendMessageW(edit, WM_SETFONT, (WPARAM)g_font, TRUE);
        SendMessageW(edit, EM_SETLIMITTEXT, 60000, 0);
    }
    int logw = W - 32;
    int logh = H - 408 - 16;
    if (logh < 100) logh = 100;
    MoveWindow(GetDlgItem(hwnd, IDC_LOG_EDIT), 16, 408, logw, logh, TRUE);
}

static LRESULT CALLBACK wnd_proc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    switch (msg) {
        case WM_CREATE: {
            g_hwnd = hwnd;
            HDC hdc = GetDC(hwnd);
            g_font = CreateFontW(-15, 0, 0, 0, FW_NORMAL, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
            g_font_bold = CreateFontW(-18, 0, 0, 0, FW_SEMIBOLD, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
            g_font_code = CreateFontW(-34, 0, 0, 0, FW_BOLD, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, FIXED_PITCH, L"Consolas");
            g_font_big = CreateFontW(-22, 0, 0, 0, FW_BOLD, 0, 0, 0, DEFAULT_CHARSET, OUT_DEFAULT_PRECIS, CLIP_DEFAULT_PRECIS, CLEARTYPE_QUALITY, DEFAULT_PITCH, L"Segoe UI");
            ReleaseDC(hwnd, hdc);

            SetTimer(hwnd, ID_TIMER_POLL, 10, NULL);

            add_log("Geck Remote запущен. Порт TCP 47891.");
            add_log("Если Windows покажет окно брандмауэра — нажмите «Разрешить доступ».");
            return 0;
        }
        case WM_SIZE: {
            RECT cr;
            GetClientRect(hwnd, &cr);
            layout_controls(hwnd, cr.right, cr.bottom);
            g_qr_rect.left = cr.right - 276; g_qr_rect.top = 16; g_qr_rect.right = cr.right - 16; g_qr_rect.bottom = 16 + 276;
            g_status_rect.left = 0; g_status_rect.top = 0; g_status_rect.right = cr.right; g_status_rect.bottom = 164;
            InvalidateRect(hwnd, NULL, FALSE);
            return 0;
        }
        case WM_ERASEBKGND:
            return 1;
        case WM_PAINT: {
            PAINTSTRUCT ps;
            HDC hdc = BeginPaint(hwnd, &ps);
            HDC mem = CreateCompatibleDC(hdc);
            RECT cr;
            GetClientRect(hwnd, &cr);
            HBITMAP bmp = CreateCompatibleBitmap(hdc, cr.right, cr.bottom);
            HGDIOBJ old = SelectObject(mem, bmp);
            paint_ui(mem);
            BitBlt(hdc, 0, 0, cr.right, cr.bottom, mem, 0, 0, SRCCOPY);
            SelectObject(mem, old);
            DeleteObject(bmp);
            DeleteDC(mem);
            EndPaint(hwnd, &ps);
            return 0;
        }
        case WM_CTLCOLORSTATIC: {
            HDC hdc = (HDC)wp;
            HWND ctl = (HWND)lp;
            int id = GetDlgCtrlID(ctl);
            if (id == IDC_LOG_EDIT) {
                SetTextColor(hdc, RGB(210, 220, 230));
                SetBkColor(hdc, RGB(18, 22, 26));
                static HBRUSH eb = NULL;
                if (!eb) eb = CreateSolidBrush(RGB(18, 22, 26));
                return (LRESULT)eb;
            }
            SetTextColor(hdc, RGB(170, 182, 194));
            SetBkColor(hdc, RGB(24, 28, 32));
            return (LRESULT)g_bg_brush;
        }
        case WM_CTLCOLOREDIT: {
            HDC hdc = (HDC)wp;
            SetTextColor(hdc, RGB(210, 220, 230));
            SetBkColor(hdc, RGB(18, 22, 26));
            static HBRUSH eb2 = NULL;
            if (!eb2) eb2 = CreateSolidBrush(RGB(18, 22, 26));
            return (LRESULT)eb2;
        }
        case WM_CTLCOLORBTN: {
            HDC hdc = (HDC)wp;
            SetTextColor(hdc, RGB(230, 235, 240));
            SetBkColor(hdc, RGB(46, 54, 62));
            static HBRUSH bb = NULL;
            if (!bb) bb = CreateSolidBrush(RGB(46, 54, 62));
            return (LRESULT)bb;
        }
        case WM_COMMAND: {
            int id = LOWORD(wp);
            int code = HIWORD(wp);
            if (id == IDC_BTN_NEWCODE && code == BN_CLICKED) do_new_code();
            else if (id == IDC_BTN_COPY && code == BN_CLICKED) do_copy_address();
            else if (id == IDC_BTN_DRIVER && code == BN_CLICKED) do_install_driver();
            else if (id == IDC_BTN_FIREWALL && code == BN_CLICKED) do_firewall();
            else if (id == IDC_ADAPTER_COMBO && code == CBN_SELCHANGE) on_combo_change();
            else if (id == IDC_CHK_WASD && code == BN_CLICKED) {
                g_use_wasd = Button_GetCheck(GetDlgItem(hwnd, IDC_CHK_WASD)) == BST_CHECKED ? 1 : 0;
                geck_input_release_all(&g_input);
                toggle_wasd_defaults();
            }
            return 0;
        }
        case WM_TIMER: {
            if (wp == ID_TIMER_POLL) {
                geck_net_poll(&g_net);
                int ready = geck_net_client_count(&g_net);
                int total = 0;
                for (geck_client *c = g_net.clients; c; c = c->next) total++;
                if (ready != g_last_ready_count || total != g_last_client_count) {
                    if (ready == 0 && g_last_ready_count > 0) {
                        geck_input_release_all(&g_input);
                        if (g_vigem) geck_vigem_submit(g_vigem, 0, 0, 0, 0, 0, 0, 0);
                        add_log("Соединение потеряно — все зажатые кнопки и стики отпущены");
                        g_active_client = NULL;
                        if (g_vigem) { geck_vigem_destroy(g_vigem); g_vigem = NULL; }
                        g_vigem_state = 0;
                    }
                    g_last_ready_count = ready;
                    g_last_client_count = total;
                    update_ui_state();
                }
                if (ready > 0) {
                    /* refresh RTT line occasionally */
                    static DWORD last_rtt_paint = 0;
                    DWORD now = GetTickCount();
                    if (now - last_rtt_paint > 500) {
                        last_rtt_paint = now;
                        InvalidateRect(hwnd, &g_status_rect, FALSE);
                    }
                }
                /* driver state can appear after installer finishes externally */
                static DWORD last_drv_check = 0;
                DWORD now = GetTickCount();
                if (now - last_drv_check > 1500) {
                    last_drv_check = now;
                    int inst = geck_driver_installed();
                    if (inst != g_driver_installed) {
                        g_driver_installed = inst;
                        update_ui_state();
                    }
                }
            }
            return 0;
        }
        case WM_APP_NET:
            update_ui_state();
            return 0;
        case WM_GETMINMAXINFO: {
            MINMAXINFO *mmi = (MINMAXINFO *)lp;
            mmi->ptMinTrackSize.x = 904;
            mmi->ptMinTrackSize.y = 820;
            return 0;
        }
        case WM_DESTROY: {
            KillTimer(hwnd, ID_TIMER_POLL);
            if (g_vigem) { geck_vigem_destroy(g_vigem); g_vigem = NULL; }
            geck_input_release_all(&g_input);
            geck_net_stop(&g_net);
            flog_close();
            PostQuitMessage(0);
            return 0;
        }
        default:
            return DefWindowProcW(hwnd, msg, wp, lp);
    }
}

static void init_local_state(void) {
    geck_input_state_init(&g_input);
    g_input.mouse_sensitivity = 1.0f;
    g_driver_installed = geck_driver_installed();
}

static void open_log_file(void) {
    wchar_t local[1024];
    if (GetEnvironmentVariableW(L"LOCALAPPDATA", local, 1024)) {
        wchar_t dir[1100];
        swprintf(dir, 1099, L"%ls\\GeckRemote", local);
        CreateDirectoryW(dir, NULL);
        flog_open(dir);
    }
}

int WINAPI wWinMain(HINSTANCE inst, HINSTANCE prev, PWSTR cmd, int show) {
    (void)prev; (void)cmd;
    g_inst = inst;
    open_log_file();
    flog_write("=== Geck Remote start ===");

    CoInitializeEx(NULL, COINIT_APARTMENTTHREADED);
    INITCOMMONCONTROLSEX icc = {sizeof(icc), ICC_STANDARD_CLASSES};
    InitCommonControlsEx(&icc);

    if (geck_net_global_init() != 0) {
        MessageBoxW(NULL, L"Не удалось инициализировать сеть (Winsock).", L"Geck Remote", MB_OK | MB_ICONERROR);
        return 1;
    }

    g_bg_brush = CreateSolidBrush(RGB(24, 28, 32));
    init_local_state();

    g_adapter_count = geck_list_adapters(g_adapters, 16);
    g_adapter_selected = 0;

    geck_net_cb cb;
    memset(&cb, 0, sizeof(cb));
    cb.log = net_log;
    cb.changed = net_changed;
    cb.input = net_input;
    cb.mode = net_mode;
    cb.keymap = net_keymap;
    cb.message = net_message;

    int err = 0;
    if (geck_net_start(&g_net, g_port, NULL, &cb, &err) != 0) {
        wchar_t msg[300];
        swprintf(msg, 299, L"Не удалось открыть порт TCP %u (код %d).\nВозможно, порт уже занят другим приложением или брандмауэр блокирует запуск.", (unsigned)g_port, err);
        MessageBoxW(NULL, msg, L"Geck Remote", MB_OK | MB_ICONERROR);
        return 1;
    }

    WNDCLASSEXW wc;
    memset(&wc, 0, sizeof(wc));
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = wnd_proc;
    wc.hInstance = inst;
    wc.lpszClassName = L"GeckRemoteMain";
    wc.hCursor = LoadCursor(NULL, IDC_ARROW);
    wc.hIcon = LoadIconW(inst, MAKEINTRESOURCEW(101));
    wc.hIconSm = LoadIconW(inst, MAKEINTRESOURCEW(101));
    wc.hbrBackground = NULL;
    RegisterClassExW(&wc);

    RECT wr = {0, 0, 900, 780};
    DWORD style = WS_OVERLAPPED | WS_CAPTION | WS_SYSMENU | WS_MINIMIZEBOX;
    AdjustWindowRectEx(&wr, style, FALSE, 0);
    HWND hwnd = CreateWindowExW(0, L"GeckRemoteMain", L"Geck Remote — пульт для ПК", style,
                                CW_USEDEFAULT, CW_USEDEFAULT, wr.right - wr.left, wr.bottom - wr.top,
                                NULL, NULL, inst, NULL);
    if (!hwnd) return 1;
    g_hwnd = hwnd;

    rebuild_qr();
    update_ui_state();

    ShowWindow(hwnd, show);
    UpdateWindow(hwnd);

    MSG m;
    while (GetMessageW(&m, NULL, 0, 0)) {
        TranslateMessage(&m);
        DispatchMessageW(&m);
    }
    CoUninitialize();
    return 0;
}
