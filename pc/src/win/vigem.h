/* Geck Remote - ViGEmBus virtual Xbox 360 controller client (dynamic load). */
#ifndef GECK_VIGEM_H
#define GECK_VIGEM_H

#include <windows.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct geck_vigem geck_vigem;

/* Returns 1 if ViGEmBus driver is installed (bus device interface present). */
int geck_vigem_driver_installed(void);

/* Create client + virtual pad. Returns NULL if driver missing / attach failed;
 * *err receives a short reason code (e.g. "no_driver", "connect", "plug_in"). */
geck_vigem *geck_vigem_create(const char **err);

/* Submit report: XUSB buttons mask, triggers 0..255, sticks -32768..32767. */
int geck_vigem_submit(geck_vigem *v, uint32_t buttons, uint8_t trig_l, uint8_t trig_r,
                      int16_t lx, int16_t ly, int16_t rx, int16_t ry);

/* Number of report submissions that failed since creation (diagnostics). */
unsigned long geck_vigem_submit_failures(const geck_vigem *v);

/* Assigned bus serial (slot) of the virtual pad, 0 if none. */
int geck_vigem_serial(const geck_vigem *v);

/* Unplug virtual pad and free resources. Safe with NULL. */
void geck_vigem_destroy(geck_vigem *v);

#ifdef __cplusplus
}
#endif

#endif
