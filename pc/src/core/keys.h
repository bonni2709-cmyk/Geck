/*
 * Geck Remote - key code table shared by PC (key injection) and Android (remap UI).
 * Index = wire keycode. Order MUST stay identical in the Java copy.
 */
#ifndef GECK_KEYS_H
#define GECK_KEYS_H

#ifdef __cplusplus
extern "C" {
#endif

#define GECK_KEYCODE_COUNT 79

typedef struct {
    const char *id;        /* short stable identifier (ASCII) */
    const char *label_ru;  /* label shown in the Android remap UI (UTF-8) */
    unsigned char scan;    /* Set 1 scan code (Windows) */
    unsigned char extended;/* 1 if E0 prefix needed */
} geck_key_info;

const geck_key_info *geck_key_table(void);
int geck_keycode_by_id(const char *id);

/* Default keymap for ProTanki actions (index = action id 0..21). */
#define GECK_ACTION_COUNT 22

enum geck_action {
    GECK_ACT_FORWARD = 0,
    GECK_ACT_BACK = 1,
    GECK_ACT_LEFT = 2,
    GECK_ACT_RIGHT = 3,
    GECK_ACT_TURRET_LEFT = 4,
    GECK_ACT_TURRET_RIGHT = 5,
    GECK_ACT_TURRET_CENTER = 6,
    GECK_ACT_FIRE = 7,
    GECK_ACT_SUPPLY1 = 8,
    GECK_ACT_SUPPLY2 = 9,
    GECK_ACT_SUPPLY3 = 10,
    GECK_ACT_SUPPLY4 = 11,
    GECK_ACT_SUPPLY5 = 12,
    GECK_ACT_CAM_UP = 13,
    GECK_ACT_CAM_DOWN = 14,
    GECK_ACT_STATS = 15,
    GECK_ACT_PAUSE = 16,
    GECK_ACT_SELF_DESTRUCT = 17,
    GECK_ACT_CHAT = 18,
    GECK_ACT_DROP_FLAG = 19,
    GECK_ACT_ESCAPE = 20,
    GECK_ACT_ENTER = 21
};

/* Action -> semantic input bit (geck_input_frame.keys). */
unsigned int geck_action_bit(int action);

/* Fill out default keycodes (0..GECK_ACTION_COUNT-1) = GECK_KC_* indices. */
void geck_default_keymap(unsigned char out_map[GECK_ACTION_COUNT]);

/* Fill alternate arrow-key movement layout. */
void geck_arrow_keymap(unsigned char out_map[GECK_ACTION_COUNT]);

#ifdef __cplusplus
}
#endif

#endif
