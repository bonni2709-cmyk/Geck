/* Geck Remote - wire protocol implementation. */
#include "proto.h"
#include "crypto.h"
#include <string.h>

void geck_put_u32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
}
uint32_t geck_get_u32(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
void geck_put_f32(uint8_t *p, float v) {
    uint32_t u;
    memcpy(&u, &v, 4);
    geck_put_u32(p, u);
}
float geck_get_f32(const uint8_t *p) {
    uint32_t u = geck_get_u32(p);
    float v;
    memcpy(&v, &u, 4);
    return v;
}

/*
 * Named key derivation (shared construction with the Android Java side):
 *   block_key = HChaCha20(shared, nc XOR ns)
 *   nonce     = fold(label, code, nc, ns)
 *   out       = ChaCha20(block_key, nonce, counters 0..)
 */
void geck_derive_named(const uint8_t shared[32], const char *code,
                       const uint8_t nc[16], const uint8_t ns[16],
                       const char *label, uint8_t *out, size_t out_len) {
    uint8_t mix[16];
    for (int i = 0; i < 16; i++) mix[i] = (uint8_t)(nc[i] ^ ns[i]);
    uint8_t bk[32];
    geck_hchacha20(shared, mix, bk);

    uint32_t h1 = 2166136261u, h2 = 0x811c9dc5u;
    for (const char *p = label; *p; p++) { h1 ^= (uint8_t)*p; h1 *= 16777619u; }
    for (int i = 0; i < GECK_PAIRING_CODE_LEN && code[i]; i++) {
        unsigned char ch = (unsigned char)code[i];
        h1 ^= ch; h1 *= 16777619u;
        h2 ^= ch; h2 *= 16777619u;
    }
    for (int i = 0; i < 16; i++) {
        h1 ^= nc[i]; h1 *= 16777619u;
        h2 ^= ns[i]; h2 *= 16777619u;
    }
    uint8_t nonce[12];
    memset(nonce, 0, sizeof(nonce));
    nonce[0] = (uint8_t)h1; nonce[1] = (uint8_t)(h1 >> 8); nonce[2] = (uint8_t)(h1 >> 16); nonce[3] = (uint8_t)(h1 >> 24);
    nonce[4] = (uint8_t)h2; nonce[5] = (uint8_t)(h2 >> 8); nonce[6] = (uint8_t)(h2 >> 16); nonce[7] = (uint8_t)(h2 >> 24);
    uint32_t h3 = 0;
    for (const char *p = label; *p; p++) h3 = h3 * 131u + (unsigned char)*p;
    for (int i = 0; i < 16; i++) h3 = h3 * 131u + nc[i] * 3u + ns[i] * 5u;
    nonce[8] = (uint8_t)h3; nonce[9] = (uint8_t)(h3 >> 8); nonce[10] = (uint8_t)(h3 >> 16); nonce[11] = (uint8_t)(h3 >> 24);

    size_t done = 0;
    uint32_t counter = 0;
    while (done < out_len) {
        uint8_t block[64];
        geck_chacha20_block(bk, counter++, nonce, block);
        size_t n = out_len - done;
        if (n > 64) n = 64;
        memcpy(out + done, block, n);
        done += n;
        geck_memzero(block, sizeof(block));
    }
    geck_memzero(bk, sizeof(bk));
}

void geck_derive_keys(struct geck_keys *k,
                      const uint8_t shared[32],
                      const char *pair_code,
                      const uint8_t nonce_client[16],
                      const uint8_t nonce_server[16],
                      int is_server) {
    memset(k, 0, sizeof(*k));
    /* 40 bytes per direction: 32-byte key + 8-byte nonce prefix */
    uint8_t client_tx[40], server_tx[40];
    geck_derive_named(shared, pair_code, nonce_client, nonce_server, "CLIENT->", client_tx, 40);
    geck_derive_named(shared, pair_code, nonce_client, nonce_server, "SERVER->", server_tx, 40);

    if (is_server) {
        memcpy(k->tx_key, server_tx, 32);
        memcpy(k->tx_nonce_prefix, server_tx + 32, 8);
        memcpy(k->rx_key, client_tx, 32);
        memcpy(k->rx_nonce_prefix, client_tx + 32, 8);
    } else {
        memcpy(k->tx_key, client_tx, 32);
        memcpy(k->tx_nonce_prefix, client_tx + 32, 8);
        memcpy(k->rx_key, server_tx, 32);
        memcpy(k->rx_nonce_prefix, server_tx + 32, 8);
    }
    geck_memzero(client_tx, sizeof(client_tx));
    geck_memzero(server_tx, sizeof(server_tx));
}

size_t geck_frame_seal(struct geck_keys *k, uint8_t type,
                       const uint8_t *payload, size_t payload_len,
                       uint8_t *out, size_t out_cap) {
    if (payload_len + 1 > GECK_MAX_FRAME) return 0;
    size_t ct_len = payload_len + 1;
    if (out_cap < 2 + 4 + ct_len + GECK_TAG_LEN) return 0;

    uint8_t nonce[12];
    memcpy(nonce, k->tx_nonce_prefix, 8);
    nonce[8] = (uint8_t)(k->tx_counter >> 24);
    nonce[9] = (uint8_t)(k->tx_counter >> 16);
    nonce[10] = (uint8_t)(k->tx_counter >> 8);
    nonce[11] = (uint8_t)k->tx_counter;

    out[0] = (uint8_t)(ct_len >> 8);
    out[1] = (uint8_t)ct_len;
    out[2] = (uint8_t)(k->tx_counter >> 24);
    out[3] = (uint8_t)(k->tx_counter >> 16);
    out[4] = (uint8_t)(k->tx_counter >> 8);
    out[5] = (uint8_t)k->tx_counter;

    uint8_t *ct = out + 6;
    ct[0] = type;
    if (payload_len) memcpy(ct + 1, payload, payload_len);
    /* AAD = header (len + counter) */
    uint8_t tag[16];
    geck_aead_seal(k->tx_key, nonce, out, 6, ct, ct_len, ct, tag);
    memcpy(ct + ct_len, tag, 16);
    k->tx_counter++;
    return 6 + ct_len + 16;
}

int geck_frame_open(struct geck_keys *k, const uint8_t *in, size_t in_len,
                    uint8_t *type, uint8_t *payload, size_t *payload_len) {
    if (in_len < 6 + 1 + GECK_TAG_LEN) return -1;
    size_t ct_len = ((size_t)in[0] << 8) | in[1];
    if (ct_len < 1 || ct_len > GECK_MAX_FRAME) return -1;
    if (in_len < 6 + ct_len + GECK_TAG_LEN) return -1;

    uint32_t counter = ((uint32_t)in[2] << 24) | ((uint32_t)in[3] << 16) | ((uint32_t)in[4] << 8) | in[5];
    if (counter != k->rx_counter) return -1; /* replay / out-of-order */

    uint8_t nonce[12];
    memcpy(nonce, k->rx_nonce_prefix, 8);
    nonce[8] = in[2]; nonce[9] = in[3]; nonce[10] = in[4]; nonce[11] = in[5];

    const uint8_t *ct = in + 6;
    const uint8_t *tag = ct + ct_len;

    /* Decode into a scratch buffer then split type/payload */
    uint8_t plain[GECK_MAX_FRAME];
    if (!geck_aead_open(k->rx_key, nonce, in, 6, ct, ct_len, tag, plain)) return -1;
    *type = plain[0];
    *payload_len = ct_len - 1;
    if (ct_len > 1) memcpy(payload, plain + 1, ct_len - 1);
    geck_memzero(plain, ct_len);
    k->rx_counter++;
    return (int)(6 + ct_len + GECK_TAG_LEN);
}

size_t geck_encode_input_payload(uint8_t out[GECK_INPUT_PAYLOAD_LEN],
                                 float move_x, float move_y, float look_x, float look_y,
                                 float mouse_dx, float mouse_dy,
                                 float trigger_l, float trigger_r,
                                 uint32_t keys, uint32_t mouse_buttons, uint32_t dpad) {
    geck_put_f32(out + 0, move_x);
    geck_put_f32(out + 4, move_y);
    geck_put_f32(out + 8, look_x);
    geck_put_f32(out + 12, look_y);
    geck_put_f32(out + 16, mouse_dx);
    geck_put_f32(out + 20, mouse_dy);
    geck_put_f32(out + 24, trigger_l);
    geck_put_f32(out + 28, trigger_r);
    geck_put_u32(out + 32, keys);
    geck_put_u32(out + 36, mouse_buttons);
    geck_put_u32(out + 40, dpad);
    return GECK_INPUT_PAYLOAD_LEN;
}

int geck_decode_input_payload(const uint8_t *p, size_t len,
                              float *move_x, float *move_y, float *look_x, float *look_y,
                              float *mouse_dx, float *mouse_dy,
                              float *trigger_l, float *trigger_r,
                              uint32_t *keys, uint32_t *mouse_buttons, uint32_t *dpad) {
    if (len < GECK_INPUT_PAYLOAD_LEN) return 0;
    *move_x = geck_get_f32(p + 0);
    *move_y = geck_get_f32(p + 4);
    *look_x = geck_get_f32(p + 8);
    *look_y = geck_get_f32(p + 12);
    *mouse_dx = geck_get_f32(p + 16);
    *mouse_dy = geck_get_f32(p + 20);
    *trigger_l = geck_get_f32(p + 24);
    *trigger_r = geck_get_f32(p + 28);
    *keys = geck_get_u32(p + 32);
    *mouse_buttons = geck_get_u32(p + 36);
    *dpad = geck_get_u32(p + 40);
    return 1;
}
