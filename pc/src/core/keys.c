/* Geck Remote - key code table. */
#include "keys.h"
#include <string.h>

/* Keycode indices (must match Java KeyCodes.java). */
enum {
    KC_NONE = 0,
    KC_W, KC_A, KC_S, KC_D,
    KC_UP, KC_DOWN, KC_LEFT, KC_RIGHT,
    KC_Z, KC_X, KC_C, KC_SPACE,
    KC_1, KC_2, KC_3, KC_4, KC_5,
    KC_Q, KC_E, KC_TAB, KC_ENTER, KC_ESC, KC_P, KC_DELETE, KC_F,
    KC_SHIFT, KC_CTRL, KC_ALT,
    KC_R, KC_T, KC_G, KC_V, KC_B, KC_H, KC_J, KC_K, KC_L, KC_M, KC_N, KC_U, KC_I, KC_O,
    KC_6, KC_7, KC_8, KC_9, KC_0,
    KC_F1, KC_F2, KC_F3, KC_F4, KC_F5, KC_F6, KC_F7, KC_F8, KC_F9, KC_F10, KC_F11, KC_F12,
    KC_INSERT, KC_HOME, KC_END, KC_PGUP, KC_PGDN,
    KC_BACKSPACE, KC_BACKSLASH, KC_MINUS, KC_EQUAL, KC_COMMA, KC_PERIOD, KC_SLASH,
    KC_SEMICOLON, KC_APOSTROPHE, KC_GRAVE, KC_LBRACKET, KC_RBRACKET, KC_CAPSLOCK, KC_NUMLOCK
};

static const geck_key_info g_keys[GECK_KEYCODE_COUNT] = {
    /* 0  none      */ {"NONE", "—", 0x00, 0},
    /* 1  W         */ {"W", "W", 0x11, 0},
    /* 2  A         */ {"A", "A", 0x1E, 0},
    /* 3  S         */ {"S", "S", 0x1F, 0},
    /* 4  D         */ {"D", "D", 0x20, 0},
    /* 5  Up        */ {"UP", "Стрелка вверх", 0x48, 1},
    /* 6  Down      */ {"DOWN", "Стрелка вниз", 0x50, 1},
    /* 7  Left      */ {"LEFT", "Стрелка влево", 0x4B, 1},
    /* 8  Right     */ {"RIGHT", "Стрелка вправо", 0x4D, 1},
    /* 9  Z         */ {"Z", "Z", 0x2C, 0},
    /* 10 X         */ {"X", "X", 0x2D, 0},
    /* 11 C         */ {"C", "C", 0x2E, 0},
    /* 12 Space     */ {"SPACE", "Пробел", 0x39, 0},
    /* 13 1         */ {"1", "1", 0x02, 0},
    /* 14 2         */ {"2", "2", 0x03, 0},
    /* 15 3         */ {"3", "3", 0x04, 0},
    /* 16 4         */ {"4", "4", 0x05, 0},
    /* 17 5         */ {"5", "5", 0x06, 0},
    /* 18 Q         */ {"Q", "Q", 0x10, 0},
    /* 19 E         */ {"E", "E", 0x12, 0},
    /* 20 Tab       */ {"TAB", "Tab", 0x0F, 0},
    /* 21 Enter     */ {"ENTER", "Enter", 0x1C, 0},
    /* 22 Esc       */ {"ESC", "Esc", 0x01, 0},
    /* 23 P         */ {"P", "P", 0x19, 0},
    /* 24 Delete    */ {"DELETE", "Delete", 0x53, 1},
    /* 25 F         */ {"F", "F", 0x21, 0},
    /* 26 Shift     */ {"SHIFT", "Shift", 0x2A, 0},
    /* 27 Ctrl      */ {"CTRL", "Ctrl", 0x1D, 0},
    /* 28 Alt       */ {"ALT", "Alt", 0x38, 0},
    /* 29 R         */ {"R", "R", 0x13, 0},
    /* 30 T         */ {"T", "T", 0x14, 0},
    /* 31 G         */ {"G", "G", 0x22, 0},
    /* 32 V         */ {"V", "V", 0x2F, 0},
    /* 33 B         */ {"B", "B", 0x30, 0},
    /* 34 H         */ {"H", "H", 0x23, 0},
    /* 35 J         */ {"J", "J", 0x24, 0},
    /* 36 K         */ {"K", "K", 0x25, 0},
    /* 37 L         */ {"L", "L", 0x26, 0},
    /* 38 M         */ {"M", "M", 0x32, 0},
    /* 39 N         */ {"N", "N", 0x31, 0},
    /* 40 U         */ {"U", "U", 0x16, 0},
    /* 41 I         */ {"I", "I", 0x17, 0},
    /* 42 O         */ {"O", "O", 0x18, 0},
    /* 43 6         */ {"6", "6", 0x07, 0},
    /* 44 7         */ {"7", "7", 0x08, 0},
    /* 45 8         */ {"8", "8", 0x09, 0},
    /* 46 9         */ {"9", "9", 0x0A, 0},
    /* 47 0         */ {"0", "0", 0x0B, 0},
    /* 48 F1        */ {"F1", "F1", 0x3B, 0},
    /* 49 F2        */ {"F2", "F2", 0x3C, 0},
    /* 50 F3        */ {"F3", "F3", 0x3D, 0},
    /* 51 F4        */ {"F4", "F4", 0x3E, 0},
    /* 52 F5        */ {"F5", "F5", 0x3F, 0},
    /* 53 F6        */ {"F6", "F6", 0x40, 0},
    /* 54 F7        */ {"F7", "F7", 0x41, 0},
    /* 55 F8        */ {"F8", "F8", 0x42, 0},
    /* 56 F9        */ {"F9", "F9", 0x43, 0},
    /* 57 F10       */ {"F10", "F10", 0x44, 0},
    /* 58 F11       */ {"F11", "F11", 0x57, 0},
    /* 59 F12       */ {"F12", "F12", 0x58, 0},
    /* 60 Insert    */ {"INSERT", "Insert", 0x52, 1},
    /* 61 Home      */ {"HOME", "Home", 0x47, 1},
    /* 62 End       */ {"END", "End", 0x4F, 1},
    /* 63 PageUp    */ {"PGUP", "PageUp", 0x49, 1},
    /* 64 PageDown  */ {"PGDN", "PageDown", 0x51, 1},
    /* 65 Backspace */ {"BACKSPACE", "Backspace", 0x0E, 0},
    /* 66 Backslash */ {"BACKSLASH", "\\", 0x2B, 0},
    /* 67 Minus     */ {"MINUS", "-", 0x0C, 0},
    /* 68 Equal     */ {"EQUAL", "=", 0x0D, 0},
    /* 69 Comma     */ {"COMMA", ",", 0x33, 0},
    /* 70 Period    */ {"PERIOD", ".", 0x34, 0},
    /* 71 Slash     */ {"SLASH", "/", 0x35, 0},
    /* 72 Semicolon */ {"SEMICOLON", ";", 0x27, 0},
    /* 73 Apostrophe*/ {"APOSTROPHE", "'", 0x28, 0},
    /* 74 Grave     */ {"GRAVE", "`", 0x29, 0},
    /* 75 [         */ {"LBRACKET", "[", 0x1A, 0},
    /* 76 ]         */ {"RBRACKET", "]", 0x1B, 0},
    /* 77 CapsLock  */ {"CAPSLOCK", "CapsLock", 0x3A, 0},
    /* 78 NumLock   */ {"NUMLOCK", "NumLock", 0x45, 1}
};

const geck_key_info *geck_key_table(void) { return g_keys; }

int geck_keycode_by_id(const char *id) {
    for (int i = 1; i < GECK_KEYCODE_COUNT; i++) {
        if (strcmp(g_keys[i].id, id) == 0) return i;
    }
    return 0;
}

unsigned int geck_action_bit(int action) {
    switch (action) {
        case GECK_ACT_FORWARD: return 1u << 0;
        case GECK_ACT_BACK: return 1u << 1;
        case GECK_ACT_LEFT: return 1u << 2;
        case GECK_ACT_RIGHT: return 1u << 3;
        case GECK_ACT_TURRET_LEFT: return 1u << 4;
        case GECK_ACT_TURRET_RIGHT: return 1u << 5;
        case GECK_ACT_TURRET_CENTER: return 1u << 6;
        case GECK_ACT_FIRE: return 1u << 7;
        case GECK_ACT_SUPPLY1: return 1u << 8;
        case GECK_ACT_SUPPLY2: return 1u << 9;
        case GECK_ACT_SUPPLY3: return 1u << 10;
        case GECK_ACT_SUPPLY4: return 1u << 11;
        case GECK_ACT_SUPPLY5: return 1u << 12;
        case GECK_ACT_CAM_UP: return 1u << 13;
        case GECK_ACT_CAM_DOWN: return 1u << 14;
        case GECK_ACT_STATS: return 1u << 15;
        case GECK_ACT_PAUSE: return 1u << 16;
        case GECK_ACT_SELF_DESTRUCT: return 1u << 17;
        case GECK_ACT_CHAT: return 1u << 18;
        case GECK_ACT_DROP_FLAG: return 1u << 19;
        case GECK_ACT_ESCAPE: return 1u << 20;
        case GECK_ACT_ENTER: return 1u << 21;
        default: return 0;
    }
}

void geck_default_keymap(unsigned char out_map[GECK_ACTION_COUNT]) {
    out_map[GECK_ACT_FORWARD] = KC_W;
    out_map[GECK_ACT_BACK] = KC_S;
    out_map[GECK_ACT_LEFT] = KC_A;
    out_map[GECK_ACT_RIGHT] = KC_D;
    out_map[GECK_ACT_TURRET_LEFT] = KC_Z;
    out_map[GECK_ACT_TURRET_RIGHT] = KC_X;
    out_map[GECK_ACT_TURRET_CENTER] = KC_C;
    out_map[GECK_ACT_FIRE] = KC_SPACE;
    out_map[GECK_ACT_SUPPLY1] = KC_1;
    out_map[GECK_ACT_SUPPLY2] = KC_2;
    out_map[GECK_ACT_SUPPLY3] = KC_3;
    out_map[GECK_ACT_SUPPLY4] = KC_4;
    out_map[GECK_ACT_SUPPLY5] = KC_5;
    out_map[GECK_ACT_CAM_UP] = KC_Q;
    out_map[GECK_ACT_CAM_DOWN] = KC_E;
    out_map[GECK_ACT_STATS] = KC_TAB;
    out_map[GECK_ACT_PAUSE] = KC_P;
    out_map[GECK_ACT_SELF_DESTRUCT] = KC_DELETE;
    out_map[GECK_ACT_CHAT] = KC_ENTER;
    out_map[GECK_ACT_DROP_FLAG] = KC_F;
    out_map[GECK_ACT_ESCAPE] = KC_ESC;
    out_map[GECK_ACT_ENTER] = KC_ENTER;
}

void geck_arrow_keymap(unsigned char out_map[GECK_ACTION_COUNT]) {
    geck_default_keymap(out_map);
    out_map[GECK_ACT_FORWARD] = KC_UP;
    out_map[GECK_ACT_BACK] = KC_DOWN;
    out_map[GECK_ACT_LEFT] = KC_LEFT;
    out_map[GECK_ACT_RIGHT] = KC_RIGHT;
}
