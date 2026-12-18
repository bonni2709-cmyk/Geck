/* Geck Remote - input-to-keys mapping core. */
#include "motion.h"
#include <string.h>
#include <math.h>

void geck_input_frame_clear(geck_input_frame *f) { memset(f, 0, sizeof(*f)); }

uint32_t geck_protanki_keys(const geck_input_frame *f) {
    /* The Android client already sends explicit action bits (bit per geck_action).
       Movement axes are also allowed to drive movement for simple clients. */
    uint32_t k = f->keys;
    const float dz = 0.35f;
    if (f->move_y > dz) k |= GECK_KEY_FORWARD;
    if (f->move_y < -dz) k |= GECK_KEY_BACK;
    if (f->move_x > dz) k |= GECK_KEY_RIGHT;
    if (f->move_x < -dz) k |= GECK_KEY_LEFT;
    return k;
}

int16_t geck_axis_to_s16(float v, float deadzone, int invert) {
    if (v > 1.0f) v = 1.0f;
    if (v < -1.0f) v = -1.0f;
    if (v > -deadzone && v < deadzone) return 0;
    float a = (float)fabs((double)v);
    float sign = (v < 0) ? -1.0f : 1.0f;
    float scaled = (a - deadzone) / (1.0f - deadzone);
    if (scaled < 0) scaled = 0;
    if (scaled > 1) scaled = 1;
    if (invert) sign = -sign;
    float out = sign * scaled * 32767.0f;
    if (out > 32767.0f) out = 32767.0f;
    if (out < -32767.0f) out = -32767.0f;
    return (int16_t)out;
}

void geck_mouse_delta(float touch_dx, float touch_dy, float sensitivity,
                      float *acc_x, float *acc_y, int *out_dx, int *out_dy) {
    *acc_x += touch_dx * sensitivity;
    *acc_y += touch_dy * sensitivity;
    int dx = (int)(*acc_x);
    int dy = (int)(*acc_y);
    *acc_x -= (float)dx;
    *acc_y -= (float)dy;
    *out_dx = dx;
    *out_dy = dy;
}
