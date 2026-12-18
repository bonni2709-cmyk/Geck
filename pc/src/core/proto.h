/*
 * Geck Remote - wire protocol (shared by PC app and tests).
 *
 * Transport: TCP, port 47891 (configurable).
 * Handshake (unencrypted, no secrets in clear):
 *   C -> S:  HELLO  { ver:1, proto:"geck", client:"android", name:"..." }
 *   S -> C:  CHALLENGE { ver:1, nonce_c:16 bytes, pub_s:32 bytes, kdf:"x25519" }
 *   C -> S:  AUTH   { pub_c:32 bytes, tag:16 bytes }
 *   S -> C:  AUTH_OK { tag:16 bytes }  or AUTH_FAIL { reason:"bad_code" }
 * then all frames are encrypted with ChaCha20-Poly1305 using a session key
 * derived from X25519 ECDH + pairing code + nonces.
 *
 * Frame WIRE format after handshake (AEAD):
 *   [len: u16 BE][nonce_counter: u32 BE][ciphertext len bytes][tag 16 bytes]
 *   len = ciphertext length (<= 1000), nonce = session nonce prefix (8 bytes)
 *   || counter (4 bytes BE). Counter strictly increases in each direction.
 *
 * Plaintext frame: [type: u8][payload...]
 *
 * Messages (type):
 *   0x01 INPUT     payload: 8 float32 LE (move_x, move_y, look_x, look_y,
 *                  mouse_dx, mouse_dy, trigger_l, trigger_r) + u32 keys
 *                  + u32 mouse_buttons + u32 dpad  = 44 bytes
 *   0x02 MODE      payload: u8 mode (0 = protanki, 1 = mouse, 2 = gamepad)
 *   0x03 PING      payload: u32 client_time_ms
 *   0x04 PONG      payload: u32 echo + u32 server_time_ms
 *   0x05 BYE       payload: none
 *   0x06 SETTINGS  payload: u8 flags (bit0 = wasd, bit1 = raw mouse)
 *   0x07 STATUS    payload: u8 status (0 ok, 1 error), utf8 message
 *   0x08 KEYMAP    payload: GECK_ACTION_COUNT bytes, action -> geck keycode index
 *
 * Mode-specific meaning of INPUT fields:
 *   GECK_MODE_PROTANKI: keys = action bits (geck_action_bit), move_x/y drive
 *                       forward/back/left/right actions automatically.
 *   GECK_MODE_MOUSE:   mouse_dx/dy relative touch-pad delta, mouse_buttons bit0=L,
 *                      bit1=R; keys unused (0).
 *   GECK_MODE_GAMEPAD: keys = pad button bits (GECK_PAD_*), move/look = sticks
 *                      (-1..1, y positive = up), trigger_l/r = 0..1,
 *                      dpad bits: 1=up, 2=down, 4=left, 8=right.
 */
/* Gamepad button bits in INPUT.keys when mode == GECK_MODE_GAMEPAD. */
#define GECK_PAD_A      (1u << 0)
#define GECK_PAD_B      (1u << 1)
#define GECK_PAD_X      (1u << 2)
#define GECK_PAD_Y      (1u << 3)
#define GECK_PAD_LB     (1u << 4)
#define GECK_PAD_RB     (1u << 5)
#define GECK_PAD_BACK   (1u << 6)
#define GECK_PAD_START  (1u << 7)
#define GECK_PAD_L3     (1u << 8)
#define GECK_PAD_R3     (1u << 9)
#define GECK_PAD_DPAD_UP    (1u << 0)
#define GECK_PAD_DPAD_DOWN  (1u << 1)
#define GECK_PAD_DPAD_LEFT  (1u << 2)
#define GECK_PAD_DPAD_RIGHT (1u << 3)
#ifndef GECK_PROTO_H
#define GECK_PROTO_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define GECK_PROTO_VERSION 1
#define GECK_DEFAULT_PORT 47891
#define GECK_MAX_FRAME 1000
#define GECK_PAIRING_CODE_LEN 8   /* digits, e.g. "482913" */
#define GECK_MAX_NAME 40

enum geck_msg_type {
    GECK_MSG_INPUT = 0x01,
    GECK_MSG_MODE = 0x02,
    GECK_MSG_PING = 0x03,
    GECK_MSG_PONG = 0x04,
    GECK_MSG_BYE = 0x05,
    GECK_MSG_SETTINGS = 0x06,
    GECK_MSG_STATUS = 0x07,
    GECK_MSG_KEYMAP = 0x08,
    GECK_MSG_HELLO = 0x10,
    GECK_MSG_CHALLENGE = 0x11,
    GECK_MSG_AUTH = 0x12,
    GECK_MSG_AUTH_OK = 0x13,
    GECK_MSG_AUTH_FAIL = 0x14
};

enum geck_mode {
    GECK_MODE_PROTANKI = 0,
    GECK_MODE_MOUSE = 1,
    GECK_MODE_GAMEPAD = 2
};

/* Wire frames are at most: 2 (len) + 4 (counter) + GECK_MAX_FRAME + 16 (tag). */
#define GECK_WIRE_MAX (2 + 4 + GECK_MAX_FRAME + 16)

/* Handshake packet (plaintext JSON-ish text, no binary needed):
 * "GECK1 HELLO <name>\n", "GECK1 CHALLENGE <hex nonce 32> <hex pub 64>\n", ...
 * We keep handshake as compact text lines for easy debugging.
 */

/* Key schedule: derive 32-byte session key and 8-byte nonce prefixes for each
 * direction from shared secret + pairing code + both nonces. */
struct geck_keys {
    uint8_t tx_key[32];
    uint8_t rx_key[32];
    uint8_t tx_nonce_prefix[8];
    uint8_t rx_nonce_prefix[8];
    uint32_t tx_counter;
    uint32_t rx_counter;
};

/* Named sub-key derivation (direction/usage label). */
void geck_derive_named(const uint8_t shared[32], const char *code,
                       const uint8_t nc[16], const uint8_t ns[16],
                       const char *label, uint8_t *out, size_t out_len);

void geck_derive_keys(struct geck_keys *k,
                      const uint8_t shared[32],
                      const char *pair_code,
                      const uint8_t nonce_client[16],
                      const uint8_t nonce_server[16],
                      int is_server);

/* Build a wire frame into out (size >= GECK_WIRE_MAX). Returns frame length,
 * or 0 on failure (message too large). */
size_t geck_frame_seal(struct geck_keys *k, uint8_t type,
                       const uint8_t *payload, size_t payload_len,
                       uint8_t *out, size_t out_cap);

/* Open a wire frame. Returns total bytes consumed (>0), 0 if incomplete,
 * -1 on authentication/format error. On success type, payload and payload_len are set.
 * `in` must point at a full frame of `in_len` bytes. */
int geck_frame_open(struct geck_keys *k, const uint8_t *in, size_t in_len,
                    uint8_t *type, uint8_t *payload, size_t *payload_len);

/* Little-endian helpers for payload encoding. */
void geck_put_u32(uint8_t *p, uint32_t v);
uint32_t geck_get_u32(const uint8_t *p);
void geck_put_f32(uint8_t *p, float v);
float geck_get_f32(const uint8_t *p);

/* Encode/decode INPUT payload (44 bytes). */
#define GECK_INPUT_PAYLOAD_LEN 44
size_t geck_encode_input_payload(uint8_t out[GECK_INPUT_PAYLOAD_LEN],
                                 float move_x, float move_y, float look_x, float look_y,
                                 float mouse_dx, float mouse_dy,
                                 float trigger_l, float trigger_r,
                                 uint32_t keys, uint32_t mouse_buttons, uint32_t dpad);
int geck_decode_input_payload(const uint8_t *p, size_t len,
                              float *move_x, float *move_y, float *look_x, float *look_y,
                              float *mouse_dx, float *mouse_dy,
                              float *trigger_l, float *trigger_r,
                              uint32_t *keys, uint32_t *mouse_buttons, uint32_t *dpad);

#ifdef __cplusplus
}
#endif

#endif
