/*
 * Geck Remote - minimal ViGEmBus client (direct IOCTL, based on the ViGEmClient
 * MIT-licensed API layout by Nefarius Software Solutions e.U.).
 * Uses dynamic loading of the ViGEm bus device interface so no DLL is needed.
 *
 * Flow (mirrors ViGEmClient 1.22):
 *   SetupDiGetClassDevs(GUID_DEVINTERFACE_BUSENUM_VIGEM)
 *   CreateFile(..., FILE_FLAG_OVERLAPPED)
 *   IOCTL_VIGEM_CHECK_VERSION
 *   per serial 1..64:
 *     IOCTL_VIGEM_PLUGIN_TARGET
 *     IOCTL_VIGEM_WAIT_DEVICE_READY  (kept pending until the PDO is operational;
 *         unsupported on pre-1.17 drivers -> ERROR_INVALID_PARAMETER tolerated)
 *   IOCTL_XUSB_SUBMIT_REPORT
 *
 * Without the WAIT_DEVICE_READY step the child PDO may not be ready to receive
 * reports yet and every early submit fails with STATUS_ACCESS_DENIED (which
 * ViGEmClient reports as VIGEM_ERROR_INVALID_TARGET) - the virtual pad then
 * looks connected but ignores all input.
 */
#include "vigem.h"
#include <setupapi.h>
#include <initguid.h>
#include <winioctl.h>
#include <string.h>
#include <stdlib.h>

/* {96E42B22-F5E9-42F8-B043-ED0F932F014F} */
DEFINE_GUID(GECK_GUID_DEVINTERFACE_BUSENUM_VIGEM,
    0x96E42B22, 0xF5E9, 0x42F8, 0xB0, 0x43, 0xED, 0x0F, 0x93, 0x2F, 0x01, 0x4F);

#define GECK_FILE_DEVICE_BUSENUM FILE_DEVICE_BUS_EXTENDER
#define GECK_BUSENUM_IOCTL(_index_) CTL_CODE(GECK_FILE_DEVICE_BUSENUM, _index_, METHOD_BUFFERED, FILE_READ_DATA)
#define GECK_BUSENUM_W_IOCTL(_index_) CTL_CODE(GECK_FILE_DEVICE_BUSENUM, _index_, METHOD_BUFFERED, FILE_WRITE_DATA)
#define GECK_IOCTL_VIGEM_BASE 0x801

#define GECK_IOCTL_VIGEM_PLUGIN_TARGET      GECK_BUSENUM_W_IOCTL(GECK_IOCTL_VIGEM_BASE + 0x000)
#define GECK_IOCTL_VIGEM_UNPLUG_TARGET      GECK_BUSENUM_W_IOCTL(GECK_IOCTL_VIGEM_BASE + 0x001)
#define GECK_IOCTL_VIGEM_CHECK_VERSION      GECK_BUSENUM_W_IOCTL(GECK_IOCTL_VIGEM_BASE + 0x002)
#define GECK_IOCTL_VIGEM_WAIT_DEVICE_READY  GECK_BUSENUM_W_IOCTL(GECK_IOCTL_VIGEM_BASE + 0x003)
#define GECK_IOCTL_XUSB_SUBMIT_REPORT       GECK_BUSENUM_W_IOCTL(GECK_IOCTL_VIGEM_BASE + 0x201)

#define GECK_VIGEM_COMMON_VERSION 0x0001
#define GECK_VIGEM_TARGET_X360 0

#pragma pack(push, 1)
typedef struct {
    ULONG Size;
    ULONG SerialNo;
    ULONG TargetType;
    USHORT VendorId;
    USHORT ProductId;
} geck_plugin_target;

typedef struct {
    ULONG Size;
    ULONG SerialNo;
} geck_unplug_target;

typedef struct {
    ULONG Size;
    ULONG Version;
} geck_check_version;

typedef struct {
    ULONG Size;
    ULONG SerialNo;
} geck_wait_ready;

typedef struct {
    USHORT wButtons;
    BYTE bLeftTrigger;
    BYTE bRightTrigger;
    SHORT sThumbLX;
    SHORT sThumbLY;
    SHORT sThumbRX;
    SHORT sThumbRY;
} geck_xusb_report;

typedef struct {
    ULONG Size;
    ULONG SerialNo;
    geck_xusb_report Report;
} geck_xusb_submit;
#pragma pack(pop)

struct geck_vigem {
    HANDLE bus;
    ULONG serial;
    int attached;
    int wait_ready_supported;
    unsigned long submit_failures;
};

/*
 * Overlapped DeviceIoControl helper. Returns 1 on success, 0 on failure and
 * stores the Win32 error in *out_err (when non-NULL).
 */
static int ioctl_ov_timeout(HANDLE h, DWORD code, void *in, DWORD in_len,
                            DWORD timeout_ms, DWORD *out_err) {
    DWORD transferred = 0;
    OVERLAPPED ov;
    memset(&ov, 0, sizeof(ov));
    ov.hEvent = CreateEventW(NULL, FALSE, FALSE, NULL);
    BOOL ok = DeviceIoControl(h, code, in, in_len, NULL, 0, &transferred, &ov);
    if (!ok) {
        DWORD e = GetLastError();
        if (e == ERROR_IO_PENDING) {
            DWORD w = WaitForSingleObject(ov.hEvent, timeout_ms == 0 ? INFINITE : timeout_ms);
            if (w == WAIT_OBJECT_0) {
                if (GetOverlappedResult(h, &ov, &transferred, FALSE) != 0) {
                    ok = TRUE;
                    e = 0;
                } else {
                    e = GetLastError();
                }
            } else {
                CancelIoEx(h, &ov);
                e = (w == WAIT_TIMEOUT) ? ERROR_TIMEOUT : GetLastError();
            }
        }
        if (!ok && out_err) *out_err = e;
    }
    if (ov.hEvent) CloseHandle(ov.hEvent);
    return ok ? 1 : 0;
}

static int ioctl_ov(HANDLE h, DWORD code, void *in, DWORD in_len, DWORD *out_err) {
    return ioctl_ov_timeout(h, code, in, in_len, 0, out_err);
}

static int open_bus(HANDLE *out, DWORD *out_err) {
    HDEVINFO set = SetupDiGetClassDevsW(&GECK_GUID_DEVINTERFACE_BUSENUM_VIGEM, NULL, NULL,
                                        DIGCF_PRESENT | DIGCF_DEVICEINTERFACE);
    if (set == INVALID_HANDLE_VALUE) {
        if (out_err) *out_err = GetLastError();
        return -1;
    }
    int result = -1;
    SP_DEVICE_INTERFACE_DATA ifdata;
    memset(&ifdata, 0, sizeof(ifdata));
    ifdata.cbSize = sizeof(ifdata);
    for (DWORD idx = 0; SetupDiEnumDeviceInterfaces(set, NULL, &GECK_GUID_DEVINTERFACE_BUSENUM_VIGEM, idx, &ifdata); idx++) {
        DWORD need = 0;
        SetupDiGetDeviceInterfaceDetailW(set, &ifdata, NULL, 0, &need, NULL);
        if (need == 0) continue;
        PSP_DEVICE_INTERFACE_DETAIL_DATA_W detail = (PSP_DEVICE_INTERFACE_DETAIL_DATA_W)malloc(need);
        if (!detail) continue;
        memset(detail, 0, need);
        detail->cbSize = sizeof(SP_DEVICE_INTERFACE_DETAIL_DATA_W);
        if (SetupDiGetDeviceInterfaceDetailW(set, &ifdata, detail, need, &need, NULL)) {
            HANDLE h = CreateFileW(detail->DevicePath, GENERIC_READ | GENERIC_WRITE,
                                   FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_EXISTING,
                                   FILE_ATTRIBUTE_NORMAL | FILE_FLAG_NO_BUFFERING | FILE_FLAG_WRITE_THROUGH | FILE_FLAG_OVERLAPPED,
                                   NULL);
            if (h != INVALID_HANDLE_VALUE) {
                geck_check_version cv;
                memset(&cv, 0, sizeof(cv));
                cv.Size = sizeof(cv);
                cv.Version = GECK_VIGEM_COMMON_VERSION;
                DWORD err = 0;
                if (ioctl_ov(h, GECK_IOCTL_VIGEM_CHECK_VERSION, &cv, sizeof(cv), &err)) {
                    *out = h;
                    result = 0;
                    free(detail);
                    break;
                }
                if (out_err) *out_err = err;
                CloseHandle(h);
            } else if (out_err) {
                *out_err = GetLastError();
            }
        }
        free(detail);
    }
    if (result != 0 && out_err && *out_err == 0) *out_err = ERROR_DEVICE_NOT_CONNECTED;
    SetupDiDestroyDeviceInfoList(set);
    return result;
}

int geck_vigem_driver_installed(void) {
    HDEVINFO set = SetupDiGetClassDevsW(&GECK_GUID_DEVINTERFACE_BUSENUM_VIGEM, NULL, NULL,
                                        DIGCF_PRESENT | DIGCF_DEVICEINTERFACE);
    if (set == INVALID_HANDLE_VALUE) return 0;
    SP_DEVICE_INTERFACE_DATA ifdata;
    memset(&ifdata, 0, sizeof(ifdata));
    ifdata.cbSize = sizeof(ifdata);
    int found = SetupDiEnumDeviceInterfaces(set, NULL, &GECK_GUID_DEVINTERFACE_BUSENUM_VIGEM, 0, &ifdata) ? 1 : 0;
    SetupDiDestroyDeviceInfoList(set);
    return found;
}

geck_vigem *geck_vigem_create(const char **err) {
    if (err) *err = NULL;
    if (!geck_vigem_driver_installed()) {
        if (err) *err = "no_driver";
        return NULL;
    }
    geck_vigem *v = (geck_vigem *)calloc(1, sizeof(geck_vigem));
    if (!v) { if (err) *err = "oom"; return NULL; }
    v->bus = INVALID_HANDLE_VALUE;
    DWORD err_code = 0;
    if (open_bus(&v->bus, &err_code) != 0) {
        if (err) *err = "connect";
        free(v);
        return NULL;
    }

    /*
     * Try serials 1..64. For each serial: PLUGIN_TARGET, then
     * WAIT_DEVICE_READY (tolerating ERROR_INVALID_PARAMETER on pre-1.17
     * drivers, exactly like ViGEmClient does). Only accept a serial whose
     * device actually became ready.
     */
    ULONG serial = 0;
    DWORD last_plug_err = 0;
    for (ULONG candidate = 1; candidate <= 64 && !serial; candidate++) {
        geck_plugin_target pt;
        memset(&pt, 0, sizeof(pt));
        pt.Size = sizeof(pt);
        pt.SerialNo = candidate;
        pt.TargetType = GECK_VIGEM_TARGET_X360;
        pt.VendorId = 0x045E;
        pt.ProductId = 0x028E;
        DWORD perr = 0;
        if (!ioctl_ov(v->bus, GECK_IOCTL_VIGEM_PLUGIN_TARGET, &pt, sizeof(pt), &perr)) {
            last_plug_err = perr;
            continue;
        }
        geck_wait_ready wr;
        memset(&wr, 0, sizeof(wr));
        wr.Size = sizeof(wr);
        wr.SerialNo = candidate;
        DWORD werr = 0;
        if (ioctl_ov_timeout(v->bus, GECK_IOCTL_VIGEM_WAIT_DEVICE_READY, &wr, sizeof(wr), 4000, &werr)) {
            v->wait_ready_supported = 1;
            serial = candidate;
            break;
        }
        if (werr == ERROR_INVALID_PARAMETER) {
            /* ViGEmBus < 1.17: WAIT_DEVICE_READY does not exist; PLUGIN_TARGET is
               synchronous on those versions, so the device is ready now. */
            v->wait_ready_supported = 0;
            serial = candidate;
            break;
        }
        /* Device did not become ready: unplug and try the next serial slot. */
        geck_unplug_target ut;
        memset(&ut, 0, sizeof(ut));
        ut.Size = sizeof(ut);
        ut.SerialNo = candidate;
        DWORD uerr = 0;
        ioctl_ov(v->bus, GECK_IOCTL_VIGEM_UNPLUG_TARGET, &ut, sizeof(ut), &uerr);
    }
    if (!serial) {
        CloseHandle(v->bus);
        free(v);
        if (err) *err = last_plug_err ? "plug_in" : "plug_in";
        return NULL;
    }
    v->serial = serial;
    v->attached = 1;
    return v;
}

int geck_vigem_submit(geck_vigem *v, uint32_t buttons, uint8_t trig_l, uint8_t trig_r,
                      int16_t lx, int16_t ly, int16_t rx, int16_t ry) {
    if (!v || v->bus == INVALID_HANDLE_VALUE) return -1;
    geck_xusb_submit sub;
    memset(&sub, 0, sizeof(sub));
    sub.Size = sizeof(sub);
    sub.SerialNo = v->serial;
    sub.Report.wButtons = (USHORT)buttons;
    sub.Report.bLeftTrigger = trig_l;
    sub.Report.bRightTrigger = trig_r;
    sub.Report.sThumbLX = lx;
    sub.Report.sThumbLY = ly;
    sub.Report.sThumbRX = rx;
    sub.Report.sThumbRY = ry;
    DWORD err = 0;
    int ok = ioctl_ov(v->bus, GECK_IOCTL_XUSB_SUBMIT_REPORT, &sub, sizeof(sub), &err);
    if (!ok) {
        v->submit_failures++;
        /* STATUS_ACCESS_DENIED (5) right after plug-in: device still powering
           up. Retry briefly rather than dropping the input. */
        if (err == ERROR_ACCESS_DENIED) {
            for (int attempt = 0; attempt < 3 && !ok; attempt++) {
                Sleep(5);
                ok = ioctl_ov(v->bus, GECK_IOCTL_XUSB_SUBMIT_REPORT, &sub, sizeof(sub), &err);
            }
        }
    }
    return ok ? 0 : -1;
}

unsigned long geck_vigem_submit_failures(const geck_vigem *v) {
    return v ? v->submit_failures : 0;
}

int geck_vigem_serial(const geck_vigem *v) {
    return v ? (int)v->serial : 0;
}

void geck_vigem_destroy(geck_vigem *v) {
    if (!v) return;
    if (v->bus != INVALID_HANDLE_VALUE) {
        /* zero the report first */
        geck_vigem_submit(v, 0, 0, 0, 0, 0, 0, 0);
        if (v->attached) {
            geck_unplug_target ut;
            memset(&ut, 0, sizeof(ut));
            ut.Size = sizeof(ut);
            ut.SerialNo = v->serial;
            DWORD uerr = 0;
            ioctl_ov(v->bus, GECK_IOCTL_VIGEM_UNPLUG_TARGET, &ut, sizeof(ut), &uerr);
        }
        CloseHandle(v->bus);
        v->bus = INVALID_HANDLE_VALUE;
    }
    free(v);
}
