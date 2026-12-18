/* Geck Remote - Windows input injection: keyboard, mouse, gamepad mapping. */
#ifndef GECK_INPUT_INJECT_H
#define GECK_INPUT_INJECT_H

#include <windows.h>
#include <stdint.h>
#include "core/motion.h"
#include "core/keys.h"
#include "core/proto.h"

#ifdef __cplusplus
extern "C" {
#endif

typedef struct {
    uint32_t held_action_bits;
    uint8_t action_keycode[GECK_ACTION_COUNT];
    int key_down[GECK_KEYCODE_COUNT];

    int mouse_left_down;
    int mouse_right_down;
    float mouse_acc_x, mouse_acc_y;
    float mouse_sensitivity;

    /* latest gamepad report (for ViGEm submit) */
    uint32_t pad_buttons;
    int16_t lx, ly, rx, ry;
    uint8_t trig_l, trig_r;
} geck_input_state;

void geck_input_state_init(geck_input_state *st);
void geck_input_release_all(geck_input_state *st);
void geck_apply_protanki(geck_input_state *st, const geck_input_frame *f);
void geck_apply_mouse(geck_input_state *st, const geck_input_frame *f);

/* applies gamepad frame to state and calls submit (if non-null) */
typedef void (*geck_pad_submit_fn)(void *user, const geck_input_state *st);
void geck_apply_gamepad(geck_input_state *st, const geck_input_frame *f,
                        geck_pad_submit_fn submit, void *user);

int geck_input_key_is_down(const geck_input_state *st, int keycode);

#ifdef __cplusplus
}
#endif

#endif
