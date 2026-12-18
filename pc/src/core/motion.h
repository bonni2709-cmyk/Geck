/*
 * Geck Remote - input-to-keys mapping core (shared between PC and unit tests).
 * Contains:
 *  - ProTanki profile: axis -> key states (WASD, turret stick -> TURRET actions)
 *  - Mouse mode: relative movement accumulation with sensitivity
 *  - Gamepad mode: axis normalization for the virtual X360 controller
 */
#ifndef GECK_MOTION_H
#define GECK_MOTION_H

#include <stdint.h>
#include "proto.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Key bit positions used in the input frame (uint32_t keys). */
enum {
    GECK_KEY_FORWARD = 1 << 0,
    GECK_KEY_BACK = 1 << 1,
    GECK_KEY_LEFT = 1 << 2,
    GECK_KEY_RIGHT = 1 << 3,
    GECK_KEY_TURRET_LEFT = 1 << 4,
    GECK_KEY_TURRET_RIGHT = 1 << 5,
    GECK_KEY_TURRET_CENTER = 1 << 6,
    GECK_KEY_FIRE = 1 << 7,
    GECK_KEY_SUPPLY1 = 1 << 8,
    GECK_KEY_SUPPLY2 = 1 << 9,
    GECK_KEY_SUPPLY3 = 1 << 10,
    GECK_KEY_SUPPLY4 = 1 << 11,
    GECK_KEY_SUPPLY5 = 1 << 12,
    GECK_KEY_CAM_UP = 1 << 13,
    GECK_KEY_CAM_DOWN = 1 << 14,
    GECK_KEY_STATS = 1 << 15,
    GECK_KEY_PAUSE = 1 << 16,
    GECK_KEY_SELF_DESTRUCT = 1 << 17,
    GECK_KEY_CHAT = 1 << 18,
    GECK_KEY_DROP_FLAG = 1 << 19,
    GECK_KEY_ESCAPE = 1 << 20,
    GECK_KEY_ENTER = 1 << 21
};

/* Mouse mode: bits in geck_input_frame.keys. */
#define GECK_MOUSE_KEY_WHEEL_UP   (1u << 0)
#define GECK_MOUSE_KEY_WHEEL_DOWN (1u << 1)

/* Normalized input frame, shared by all modes. */
typedef struct {
    /* Movement axes: -1..1 (x = right, y = forward). For ProTanki, y<0 = forward. */
    float move_x;
    float move_y;
    /* Turret / right stick: -1..1. */
    float look_x;
    float look_y;
    /* Buttons as a bitmask. */
    uint32_t keys;
    /* Mouse / touchpad relative deltas (in pixels/units for this frame). */
    float mouse_dx;
    float mouse_dy;
    /* Mouse buttons: bit0 = left, bit1 = right. */
    uint32_t mouse_buttons;
    /* Gamepad triggers 0..1. */
    float trigger_l;
    float trigger_r;
    /* D-pad: bit0 up, bit1 down, bit2 left, bit3 right. */
    uint32_t dpad;
} geck_input_frame;

/* Zero the frame. */
void geck_input_frame_clear(geck_input_frame *f);

/*
 * ProTanki key mapping: given axes and explicit key bits, compute the final key
 * bitmask to inject.
 *  - Movement axes map to W/S/A/D when |axis| > 0.35 (digital keys).
 *  - Turret rotation: an analog right stick (look_x) maps to
 *    TURRET_LEFT / TURRET_RIGHT when |look_x| > 0.30, so ProTanki can be driven
 *    with a second joystick instead of (or in addition to) the Z/X buttons.
 *    The action bits are then resolved through the user's keymap on the PC.
 */
uint32_t geck_protanki_keys(const geck_input_frame *f);

/*
 * Gamepad mode: map abstract pad bits (GECK_PAD_*) + dpad bits (1=up, 2=down,
 * 4=left, 8=right) to the XUSB (Xbox 360 / XInput) wButtons mask.
 */
uint32_t geck_pad_buttons_to_xusb(uint32_t pad_bits, uint32_t dpad);

/*
 * Gamepad mode: convert normalized axes (-1..1) into XInput-style int16 range,
 * with a configurable deadzone and optional Y inversion (XInput Y positive = up).
 */
int16_t geck_axis_to_s16(float v, float deadzone, int invert);

/*
 * Mouse mode: convert a touch delta (pixels) into a relative mouse delta
 * (dx, dy) scaled by sensitivity. Fractional remainders are accumulated in
 * acc_x/acc_y so no motion is lost across frames.
 */
void geck_mouse_delta(float touch_dx, float touch_dy, float sensitivity,
                      float *acc_x, float *acc_y, int *out_dx, int *out_dy);

#ifdef __cplusplus
}
#endif

#endif
