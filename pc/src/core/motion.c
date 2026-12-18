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
    /* Second joystick = turret rotation (analog stick -> held Z/X action). */
    const float tdz = 0.30f;
    if (f->look_x > tdz) k |= GECK_KEY_TURRET_RIGHT;
    if (f->look_x < -tdz) k |= GECK_KEY_TURRET_LEFT;
    return k;
}

uint32_t geck_pad_buttons_to_xusb(uint32_t pad_bits, uint32_t dpad) {
    uint32_t xb = 0;
    if (pad_bits & GECK_PAD_A) xb |= 0x1000;
    if (pad_bits & GECK_PAD_B) xb |= 0x2000;
    if (pad_bits & GECK_PAD_X) xb |= 0x4000;
    if (pad_bits & GECK_PAD_Y) xb |= 0x8000;
    if (pad_bits & GECK_PAD_LB) xb |= 0x0100;
    if (pad_bits & GECK_PAD_RB) xb |= 0x0200;
    if (pad_bits & GECK_PAD_BACK) xb |= 0x0020;
    if (pad_bits & GECK_PAD_START) xb |= 0x0010;
    if (pad_bits & GECK_PAD_L3) xb |= 0x0040;
    if (pad_bits & GECK_PAD_R3) xb |= 0x0080;
    if (dpad & 1) xb |= 0x0001;
    if (dpad & 2) xb |= 0x0002;
    if (dpad & 4) xb |= 0x0004;
    if (dpad & 8) xb |= 0x0008;
    return xb;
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
