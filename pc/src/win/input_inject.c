/* Geck Remote - Windows input injection: keyboard, mouse, gamepad mapping. */
#include "input_inject.h"
#include <string.h>

static UINT scan_to_vk_or_key(WORD scan, int extended) {
    /* KEYEVENTF_SCANCODE works for games using raw input; games using VK
       messages also accept it. We send scan code events via SendInput. */
    (void)extended;
    return scan;
}

static void key_event(WORD scan, int extended, int down) {
    INPUT in;
    memset(&in, 0, sizeof(in));
    in.type = INPUT_KEYBOARD;
    in.ki.wScan = scan;
    in.ki.dwFlags = (down ? 0 : KEYEVENTF_KEYUP) | KEYEVENTF_SCANCODE | (extended ? KEYEVENTF_EXTENDEDKEY : 0);
    SendInput(1, &in, sizeof(in));
}

static void mouse_event_btn(DWORD flags) {
    INPUT in;
    memset(&in, 0, sizeof(in));
    in.type = INPUT_MOUSE;
    in.mi.dwFlags = flags;
    SendInput(1, &in, sizeof(in));
}

static void mouse_event_move(LONG dx, LONG dy) {
    INPUT in;
    memset(&in, 0, sizeof(in));
    in.type = INPUT_MOUSE;
    in.mi.dx = dx;
    in.mi.dy = dy;
    in.mi.dwFlags = MOUSEEVENTF_MOVE;
    SendInput(1, &in, sizeof(in));
}

static void mouse_event_wheel(LONG delta) {
    INPUT in;
    memset(&in, 0, sizeof(in));
    in.type = INPUT_MOUSE;
    in.mi.mouseData = (DWORD)delta;
    in.mi.dwFlags = MOUSEEVENTF_WHEEL;
    SendInput(1, &in, sizeof(in));
}

void geck_input_state_init(geck_input_state *st) {
    memset(st, 0, sizeof(*st));
    geck_default_keymap(st->action_keycode);
    st->mouse_sensitivity = 1.0f;
}

void geck_input_release_all(geck_input_state *st) {
    if (!st) return;
    const geck_key_info *t = geck_key_table();
    for (int i = 1; i < GECK_KEYCODE_COUNT; i++) {
        if (st->key_down[i]) {
            key_event(t[i].scan, t[i].extended, 0);
            st->key_down[i] = 0;
        }
    }
    if (st->mouse_left_down) { mouse_event_btn(MOUSEEVENTF_LEFTUP); st->mouse_left_down = 0; }
    if (st->mouse_right_down) { mouse_event_btn(MOUSEEVENTF_RIGHTUP); st->mouse_right_down = 0; }
    st->held_action_bits = 0;
    st->pad_buttons = 0;
    st->lx = st->ly = st->rx = st->ry = 0;
    st->trig_l = st->trig_r = 0;
}

int geck_input_key_is_down(const geck_input_state *st, int keycode) {
    if (keycode <= 0 || keycode >= GECK_KEYCODE_COUNT) return 0;
    return st->key_down[keycode];
}

void geck_apply_protanki(geck_input_state *st, const geck_input_frame *f) {
    const geck_key_info *t = geck_key_table();
    uint32_t bits = geck_protanki_keys(f);

    /* Release actions that were held and are not in the new bitmask. */
    uint32_t released = st->held_action_bits & ~bits;
    uint32_t pressed = bits & ~st->held_action_bits;

    for (int a = 0; a < GECK_ACTION_COUNT; a++) {
        uint32_t b = geck_action_bit(a);
        int kc = st->action_keycode[a];
        if (kc <= 0 || kc >= GECK_KEYCODE_COUNT) continue;
        if (released & b) {
            /* Only release if no other held action maps to the same keycode. */
            int still = 0;
            for (int a2 = 0; a2 < GECK_ACTION_COUNT; a2++) {
                if (a2 != a && (bits & geck_action_bit(a2)) && st->action_keycode[a2] == kc) still = 1;
            }
            if (!still) {
                key_event(t[kc].scan, t[kc].extended, 0);
                st->key_down[kc] = 0;
            }
        }
    }
    for (int a = 0; a < GECK_ACTION_COUNT; a++) {
        uint32_t b = geck_action_bit(a);
        int kc = st->action_keycode[a];
        if (kc <= 0 || kc >= GECK_KEYCODE_COUNT) continue;
        if (pressed & b) {
            if (!st->key_down[kc]) {
                key_event(t[kc].scan, t[kc].extended, 1);
                st->key_down[kc] = 1;
            }
        }
    }
    st->held_action_bits = bits;
}

void geck_apply_mouse(geck_input_state *st, const geck_input_frame *f) {
    float acc_x = st->mouse_acc_x, acc_y = st->mouse_acc_y;
    int dx = 0, dy = 0;
    geck_mouse_delta(f->mouse_dx, f->mouse_dy, st->mouse_sensitivity, &acc_x, &acc_y, &dx, &dy);
    st->mouse_acc_x = acc_x;
    st->mouse_acc_y = acc_y;
    if (dx != 0 || dy != 0) mouse_event_move(dx, dy);

    if (f->mouse_buttons & 1) {
        if (!st->mouse_left_down) { mouse_event_btn(MOUSEEVENTF_LEFTDOWN); st->mouse_left_down = 1; }
    } else if (st->mouse_left_down) {
        mouse_event_btn(MOUSEEVENTF_LEFTUP);
        st->mouse_left_down = 0;
    }
    if (f->mouse_buttons & 2) {
        if (!st->mouse_right_down) { mouse_event_btn(MOUSEEVENTF_RIGHTDOWN); st->mouse_right_down = 1; }
    } else if (st->mouse_right_down) {
        mouse_event_btn(MOUSEEVENTF_RIGHTUP);
        st->mouse_right_down = 0;
    }

    if (f->keys & GECK_MOUSE_KEY_WHEEL_UP) mouse_event_wheel(120);
    if (f->keys & GECK_MOUSE_KEY_WHEEL_DOWN) mouse_event_wheel(-120);
}

static uint32_t dpad_to_xusb(uint32_t dpad) {
    uint32_t b = 0;
    if (dpad & 1) b |= 0x0001; /* XUSB_GAMEPAD_DPAD_UP */
    if (dpad & 2) b |= 0x0002; /* DOWN */
    if (dpad & 4) b |= 0x0004; /* LEFT */
    if (dpad & 8) b |= 0x0008; /* RIGHT */
    return b;
}

void geck_apply_gamepad(geck_input_state *st, const geck_input_frame *f,
                        geck_pad_submit_fn submit, void *user) {
    /* Map abstract pad bits (GECK_PAD_*) to XUSB button mask. */
    uint32_t b = f->keys;
    uint32_t xb = 0;
    if (b & GECK_PAD_A) xb |= 0x1000;
    if (b & GECK_PAD_B) xb |= 0x2000;
    if (b & GECK_PAD_X) xb |= 0x4000;
    if (b & GECK_PAD_Y) xb |= 0x8000;
    if (b & GECK_PAD_LB) xb |= 0x0100;
    if (b & GECK_PAD_RB) xb |= 0x0200;
    if (b & GECK_PAD_BACK) xb |= 0x0020;
    if (b & GECK_PAD_START) xb |= 0x0010;
    if (b & GECK_PAD_L3) xb |= 0x0040;
    if (b & GECK_PAD_R3) xb |= 0x0080;
    xb |= dpad_to_xusb(f->dpad);

    st->pad_buttons = xb;
    st->lx = geck_axis_to_s16(f->move_x, 0.08f, 0);
    st->ly = geck_axis_to_s16(f->move_y, 0.08f, 0);
    st->rx = geck_axis_to_s16(f->look_x, 0.08f, 0);
    st->ry = geck_axis_to_s16(f->look_y, 0.08f, 0);
    float tl = f->trigger_l, tr = f->trigger_r;
    if (tl < 0) tl = 0; if (tl > 1) tl = 1;
    if (tr < 0) tr = 0; if (tr > 1) tr = 1;
    st->trig_l = (uint8_t)(tl * 255.0f);
    st->trig_r = (uint8_t)(tr * 255.0f);

    if (submit) submit(user, st);
}
