/* Geck Remote - connection state machine implementation. */
#include "connection.h"
#include "crypto.h"
#include "x25519.h"
#include <string.h>
#include <stdio.h>
#include <stdlib.h>

/* ---------------- hex helpers ---------------- */

static void hx_encode(const uint8_t *in, size_t len, char *out) {
    static const char *h = "0123456789abcdef";
    for (size_t i = 0; i < len; i++) {
        out[2 * i] = h[in[i] >> 4];
        out[2 * i + 1] = h[in[i] & 15];
    }
    out[2 * len] = 0;
}

static int hx_val(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static int hx_decode(const char *hex, uint8_t *out, size_t cap) {
    size_t n = 0;
    while (hex[0] && hex[1]) {
        int a = hx_val(hex[0]), b = hx_val(hex[1]);
        if (a < 0 || b < 0) return -1;
        if (n >= cap) return -1;
        out[n++] = (uint8_t)((a << 4) | b);
        hex += 2;
    }
    if (hex[0]) return -1;
    return (int)n;
}

/* ---------------- handshake crypto helpers ---------------- */

static void auth_tag(const uint8_t shared[32], const char *code,
                     const uint8_t nc[16], const uint8_t ns[16],
                     const char *label, const char *msg, uint8_t tag[16]) {
    uint8_t key[32];
    geck_derive_named(shared, code, nc, ns, label, key, 32);
    uint8_t nonce[12];
    memset(nonce, 0, sizeof(nonce));
    uint8_t dummy[64];
    size_t mlen = strlen(msg);
    if (mlen > sizeof(dummy)) mlen = sizeof(dummy);
    geck_aead_seal(key, nonce, NULL, 0, (const uint8_t *)msg, mlen, dummy, tag);
    geck_memzero(dummy, sizeof(dummy));
    geck_memzero(key, sizeof(key));
}

static void tag_client(const uint8_t shared[32], const char *code, const uint8_t nc[16], const uint8_t ns[16], uint8_t tag[16]) {
    auth_tag(shared, code, nc, ns, "GECK-AUTH-CLIENT", "GECK-AUTH-C", tag);
}
static void tag_server(const uint8_t shared[32], const char *code, const uint8_t nc[16], const uint8_t ns[16], uint8_t tag[16]) {
    auth_tag(shared, code, nc, ns, "GECK-AUTH-SERVER", "GECK-AUTH-S", tag);
}

/* ---------------- random source ---------------- */

static geck_random_fn g_random = NULL;
static geck_clock_fn g_clock = NULL;
void geck_conn_set_random(geck_random_fn fn) { g_random = fn; }
void geck_conn_set_clock(geck_clock_fn fn) { g_clock = fn; }

static int fill_random(uint8_t *buf, size_t len) {
    if (!g_random) return -1;
    return g_random(buf, len);
}

/* ---------------- tx helpers ---------------- */

static int queue_bytes(geck_conn *c, const uint8_t *data, size_t len) {
    if (c->tx_len + len > sizeof(c->tx)) {
        geck_conn_fail(c, GECK_FAIL_BAD_FRAME, "tx_overflow");
        return -1;
    }
    memcpy(c->tx + c->tx_len, data, len);
    c->tx_len += len;
    return 0;
}

static int queue_text(geck_conn *c, const char *text) {
    return queue_bytes(c, (const uint8_t *)text, strlen(text));
}

static int queue_frame(geck_conn *c, uint8_t type, const uint8_t *payload, size_t len) {
    uint8_t frame[GECK_WIRE_MAX];
    size_t n = geck_frame_seal(&c->keys, type, payload, len, frame, sizeof(frame));
    if (n == 0) return -1;
    return queue_bytes(c, frame, n);
}

/* ---------------- init / start ---------------- */

static void conn_reset_common(geck_conn *c, int role, const geck_conn_cb *cb) {
    memset(c, 0, sizeof(*c));
    c->role = role;
    c->state = GECK_ST_IDLE;
    c->fail_reason = GECK_FAIL_NONE;
    if (cb) c->cb = *cb;
}

static void copy_code(char dst[GECK_PAIRING_CODE_LEN + 1], const char *code) {
    memset(dst, 0, GECK_PAIRING_CODE_LEN + 1);
    if (!code) return;
    size_t n = strlen(code);
    if (n > GECK_PAIRING_CODE_LEN) n = GECK_PAIRING_CODE_LEN;
    memcpy(dst, code, n);
}

void geck_conn_init_client(geck_conn *c, const char *code, const char *device_name, const geck_conn_cb *cb) {
    conn_reset_common(c, GECK_ROLE_CLIENT, cb);
    copy_code(c->code, code);
    memset(c->own_name, 0, sizeof(c->own_name));
    if (device_name) {
        size_t n = strlen(device_name);
        if (n > GECK_MAX_NAME) n = GECK_MAX_NAME;
        for (size_t i = 0; i < n; i++) {
            char ch = device_name[i];
            if (ch <= ' ' || ch > '~' || ch == ' ') ch = '_';
            c->own_name[i] = ch;
        }
    }
    if (!c->own_name[0]) strcpy(c->own_name, "android");
}

void geck_conn_init_server(geck_conn *c, const char *code, const geck_conn_cb *cb) {
    conn_reset_common(c, GECK_ROLE_SERVER, cb);
    copy_code(c->code, code);
    geck_default_keymap(c->keymap);
    c->keymap_set = 1;
}

int geck_conn_start_client(geck_conn *c) {
    if (c->role != GECK_ROLE_CLIENT) return -1;
    if (c->state != GECK_ST_IDLE) return -1;
    if (fill_random(c->priv, 32) != 0 || fill_random(c->nonce_own, 16) != 0) {
        geck_conn_fail(c, GECK_FAIL_BAD_KEY, "rng_failed");
        return -1;
    }
    geck_x25519_public(c->pub, c->priv);
    char nh[40], line[200];
    hx_encode(c->nonce_own, 16, nh);
    snprintf(line, sizeof(line), "GECK1 HELLO v%d %s %s\n", GECK_PROTO_VERSION, c->own_name, nh);
    c->state = GECK_ST_HELLO_SENT;
    return queue_text(c, line);
}

/* ---------------- plain (handshake) line processing ---------------- */

/* Split a mutable line into tokens by single spaces. Returns token count. */
static int split_tokens(char *line, char *toks[], int max_toks) {
    int n = 0;
    char *p = line;
    while (*p && n < max_toks) {
        while (*p == ' ' || *p == '\r' || *p == '\n') p++;
        if (!*p) break;
        toks[n++] = p;
        while (*p && *p != ' ' && *p != '\r' && *p != '\n') p++;
        if (*p) *p++ = 0;
    }
    return n;
}

static int handle_plain_server(geck_conn *c, char *line) {
    char *t[8];
    int n = split_tokens(line, t, 8);
    if (n < 2 || strcmp(t[0], "GECK1") != 0) {
        queue_text(c, "GECK1 AUTH_FAIL BAD_PROTO\n");
        geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "bad_handshake");
        return -1;
    }

    if (strcmp(t[1], "HELLO") == 0) {
        /* GECK1 HELLO v1 <name> <nonce_c_hex> */
        if (n < 5 || strcmp(t[2], "v1") != 0) {
            queue_text(c, "GECK1 AUTH_FAIL BAD_PROTO\n");
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "hello_version");
            return -1;
        }
        strncpy(c->peer_name, t[3], GECK_MAX_NAME);
        c->peer_name[GECK_MAX_NAME] = 0;
        if (c->cb.on_peer_name) c->cb.on_peer_name(c->cb.user, c->peer_name);
        if (hx_decode(t[4], c->nonce_peer, 16) != 16) {
            queue_text(c, "GECK1 AUTH_FAIL BAD_PROTO\n");
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "hello_nonce");
            return -1;
        }
        if (fill_random(c->priv, 32) != 0 || fill_random(c->nonce_own, 16) != 0) {
            geck_conn_fail(c, GECK_FAIL_BAD_KEY, "rng_failed");
            return -1;
        }
        geck_x25519_public(c->pub, c->priv);
        char ns_hex[40], pub_hex[80], out[220];
        hx_encode(c->nonce_own, 16, ns_hex);
        hx_encode(c->pub, 32, pub_hex);
        snprintf(out, sizeof(out), "GECK1 CHALLENGE v%d %s %s\n", GECK_PROTO_VERSION, ns_hex, pub_hex);
        c->state = GECK_ST_CHALLENGE_SENT;
        return queue_text(c, out);
    }

    if (strcmp(t[1], "AUTH") == 0) {
        if (c->state != GECK_ST_CHALLENGE_SENT || n < 4) {
            queue_text(c, "GECK1 AUTH_FAIL BAD_PROTO\n");
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "auth_state");
            return -1;
        }
        uint8_t pub_c[32], tag_c[16], expect[16], shared[32];
        if (hx_decode(t[2], pub_c, 32) != 32 || hx_decode(t[3], tag_c, 16) != 16) {
            queue_text(c, "GECK1 AUTH_FAIL BAD_PROTO\n");
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "auth_hex");
            return -1;
        }
        memcpy(c->peer_pub, pub_c, 32);
        geck_x25519(shared, c->priv, pub_c);
        if (geck_x25519_is_zero(shared)) {
            geck_memzero(shared, 32);
            queue_text(c, "GECK1 AUTH_FAIL BAD_KEY\n");
            geck_conn_fail(c, GECK_FAIL_BAD_KEY, "low_order_key");
            return -1;
        }
        /* nonce_client = c->nonce_peer, nonce_server = c->nonce_own */
        tag_client(shared, c->code, c->nonce_peer, c->nonce_own, expect);
        int ok = geck_ct_equal(expect, tag_c, 16);
        geck_memzero(expect, sizeof(expect));
        if (!ok) {
            geck_memzero(shared, 32);
            queue_text(c, "GECK1 AUTH_FAIL BAD_CODE\n");
            geck_conn_fail(c, GECK_FAIL_BAD_CODE, "bad_code");
            return -1;
        }
        geck_derive_keys(&c->keys, shared, c->code, c->nonce_peer, c->nonce_own, 1);
        uint8_t tag_s[16];
        tag_server(shared, c->code, c->nonce_peer, c->nonce_own, tag_s);
        geck_memzero(shared, 32);
        char ts_hex[40], out[96];
        hx_encode(tag_s, 16, ts_hex);
        snprintf(out, sizeof(out), "GECK1 AUTH_OK %s\n", ts_hex);
        queue_text(c, out);
        c->state = GECK_ST_READY;
        if (c->cb.on_ready) c->cb.on_ready(c->cb.user);
        return 0;
    }

    queue_text(c, "GECK1 AUTH_FAIL BAD_PROTO\n");
    geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "unknown_command");
    return -1;
}

static int handle_plain_client(geck_conn *c, char *line) {
    char *t[8];
    int n = split_tokens(line, t, 8);
    if (n < 2 || strcmp(t[0], "GECK1") != 0) {
        geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "bad_handshake");
        return -1;
    }
    if (strcmp(t[1], "AUTH_FAIL") == 0) {
        const char *why = n >= 3 ? t[2] : "";
        if (strcmp(why, "BAD_CODE") == 0) geck_conn_fail(c, GECK_FAIL_BAD_CODE, "bad_code");
        else if (strcmp(why, "BUSY") == 0) geck_conn_fail(c, GECK_FAIL_BUSY, "busy");
        else geck_conn_fail(c, GECK_FAIL_BAD_PROTO, why[0] ? why : "auth_fail");
        return -1;
    }
    if (strcmp(t[1], "CHALLENGE") == 0) {
        if (c->state != GECK_ST_HELLO_SENT || n < 5 || strcmp(t[2], "v1") != 0) {
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "challenge_state");
            return -1;
        }
        if (hx_decode(t[3], c->nonce_peer, 16) != 16 || hx_decode(t[4], c->peer_pub, 32) != 32) {
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "challenge_hex");
            return -1;
        }
        uint8_t shared[32];
        geck_x25519(shared, c->priv, c->peer_pub);
        if (geck_x25519_is_zero(shared)) {
            geck_memzero(shared, 32);
            geck_conn_fail(c, GECK_FAIL_BAD_KEY, "low_order_key");
            return -1;
        }
        uint8_t tag_c[16];
        tag_client(shared, c->code, c->nonce_own, c->nonce_peer, tag_c);
        /* Keep shared in a temporary place for AUTH_OK verification. */
        memcpy(c->shared_tmp, shared, 32);
        char pub_hex[80], tag_hex[40], out[220];
        hx_encode(c->pub, 32, pub_hex);
        hx_encode(tag_c, 16, tag_hex);
        snprintf(out, sizeof(out), "GECK1 AUTH %s %s\n", pub_hex, tag_hex);
        c->state = GECK_ST_AUTH_SENT;
        return queue_text(c, out);
    }
    if (strcmp(t[1], "AUTH_OK") == 0) {
        if (c->state != GECK_ST_AUTH_SENT || n < 3) {
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "auth_ok_state");
            return -1;
        }
        uint8_t tag_s[16], expect[16];
        if (hx_decode(t[2], tag_s, 16) != 16) {
            geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "auth_ok_hex");
            return -1;
        }
        const uint8_t *shared = c->shared_tmp;
        tag_server(shared, c->code, c->nonce_own, c->nonce_peer, expect);
        int ok = geck_ct_equal(expect, tag_s, 16);
        geck_memzero(expect, sizeof(expect));
        if (!ok) {
            geck_conn_fail(c, GECK_FAIL_SERVER_AUTH, "server_tag_mismatch");
            return -1;
        }
        geck_derive_keys(&c->keys, shared, c->code, c->nonce_own, c->nonce_peer, 0);
        geck_memzero(c->shared_tmp, sizeof(c->shared_tmp));
        c->state = GECK_ST_READY;
        if (c->cb.on_ready) c->cb.on_ready(c->cb.user);
        return 0;
    }
    geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "unknown_command");
    return -1;
}

/* ---------------- encrypted frame processing ---------------- */

static int handle_frames(geck_conn *c) {
    for (;;) {
        if (c->state != GECK_ST_READY) return 0;
        if (c->rx_len < 6) return 0;
        size_t ct_len = ((size_t)c->rx[0] << 8) | c->rx[1];
        if (ct_len < 1 || ct_len > GECK_MAX_FRAME) {
            geck_conn_fail(c, GECK_FAIL_BAD_FRAME, "bad_length");
            return -1;
        }
        size_t total = 6 + ct_len + GECK_TAG_LEN;
        if (c->rx_len < total) return 0;

        uint8_t type = 0;
        uint8_t payload[GECK_MAX_FRAME];
        size_t plen = 0;
        int used = geck_frame_open(&c->keys, c->rx, total, &type, payload, &plen);
        if (used < 0) {
            geck_conn_fail(c, GECK_FAIL_BAD_FRAME, "auth_failed");
            return -1;
        }
        memmove(c->rx, c->rx + total, c->rx_len - total);
        c->rx_len -= total;

        if (c->role == GECK_ROLE_SERVER) {
            switch (type) {
                case GECK_MSG_INPUT: {
                    if (plen != GECK_INPUT_PAYLOAD_LEN) { geck_conn_fail(c, GECK_FAIL_BAD_FRAME, "input_len"); return -1; }
                    geck_input_frame f;
                    geck_input_frame_clear(&f);
                    uint32_t keys, mb, dpad;
                    geck_decode_input_payload(payload, plen, &f.move_x, &f.move_y, &f.look_x, &f.look_y,
                                              &f.mouse_dx, &f.mouse_dy, &f.trigger_l, &f.trigger_r,
                                              &keys, &mb, &dpad);
                    f.keys = keys; f.mouse_buttons = mb; f.dpad = dpad;
                    if (c->cb.on_input) c->cb.on_input(c->cb.user, &f);
                    break;
                }
                case GECK_MSG_MODE: {
                    if (plen < 1) break;
                    c->mode = payload[0];
                    if (c->cb.on_mode) c->cb.on_mode(c->cb.user, c->mode);
                    break;
                }
                case GECK_MSG_PING: {
                    if (plen < 4) break;
                    uint32_t now = g_clock ? g_clock() : 0;
                    uint8_t pong[8];
                    memcpy(pong, payload, 4);
                    geck_put_u32(pong + 4, now);
                    queue_frame(c, GECK_MSG_PONG, pong, 8);
                    break;
                }
                case GECK_MSG_PONG: {
                    if (plen >= 8 && c->cb.on_pong) {
                        c->cb.on_pong(c->cb.user, geck_get_u32(payload), geck_get_u32(payload + 4));
                    }
                    break;
                }
                case GECK_MSG_KEYMAP: {
                    if (plen >= GECK_ACTION_COUNT) {
                        memcpy(c->keymap, payload, GECK_ACTION_COUNT);
                        c->keymap_set = 1;
                        if (c->cb.on_keymap) c->cb.on_keymap(c->cb.user);
                    }
                    break;
                }
                case GECK_MSG_BYE: {
                    geck_conn_fail(c, GECK_FAIL_PEER_CLOSED, "bye");
                    return -1;
                }
                default:
                    if (c->cb.on_message) c->cb.on_message(c->cb.user, type, payload, plen);
                    break;
            }
        } else {
            switch (type) {
                case GECK_MSG_PING: {
                    if (plen >= 4) {
                        uint8_t pong[8];
                        memcpy(pong, payload, 4);
                        geck_put_u32(pong + 4, g_clock ? g_clock() : 0);
                        queue_frame(c, GECK_MSG_PONG, pong, 8);
                    }
                    break;
                }
                case GECK_MSG_PONG: {
                    if (plen >= 8 && c->cb.on_pong) {
                        c->cb.on_pong(c->cb.user, geck_get_u32(payload), geck_get_u32(payload + 4));
                    }
                    break;
                }
                case GECK_MSG_BYE: {
                    geck_conn_fail(c, GECK_FAIL_PEER_CLOSED, "bye");
                    return -1;
                }
                default:
                    if (c->cb.on_message) c->cb.on_message(c->cb.user, type, payload, plen);
                    break;
            }
        }
    }
}

/* ---------------- main feed ---------------- */

int geck_conn_feed(geck_conn *c, const uint8_t *data, size_t len) {
    if (c->state == GECK_ST_FAILED) return -1;
    if (len > sizeof(c->rx) - c->rx_len) {
        geck_conn_fail(c, GECK_FAIL_BAD_FRAME, "rx_overflow");
        return -1;
    }
    memcpy(c->rx + c->rx_len, data, len);
    c->rx_len += len;

    if (c->state == GECK_ST_READY) {
        return handle_frames(c);
    }

    /* handshake phase: consume complete lines. After READY transition, remaining
       bytes are processed as encrypted frames. */
    for (;;) {
        if (c->state == GECK_ST_READY) return handle_frames(c);
        if (c->state == GECK_ST_FAILED) return -1;
        size_t i;
        for (i = 0; i < c->rx_len; i++) if (c->rx[i] == '\n') break;
        if (i >= c->rx_len) break;
        if (i > 400) { geck_conn_fail(c, GECK_FAIL_BAD_PROTO, "line_too_long"); return -1; }
        char line[420];
        memcpy(line, c->rx, i);
        line[i] = 0;
        memmove(c->rx, c->rx + i + 1, c->rx_len - i - 1);
        c->rx_len -= i + 1;

        int rc;
        if (c->role == GECK_ROLE_SERVER) rc = handle_plain_server(c, line);
        else rc = handle_plain_client(c, line);
        if (rc < 0) return -1;
    }
    return 0;
}

void geck_conn_fail(geck_conn *c, int reason, const char *detail) {
    if (c->state == GECK_ST_FAILED) return;
    c->state = GECK_ST_FAILED;
    c->fail_reason = reason;
    if (detail) {
        strncpy(c->fail_detail, detail, sizeof(c->fail_detail) - 1);
        c->fail_detail[sizeof(c->fail_detail) - 1] = 0;
    }
    if (c->cb.on_failed) c->cb.on_failed(c->cb.user, reason, c->fail_detail);
}

size_t geck_conn_take_tx(geck_conn *c, uint8_t *out, size_t cap) {
    size_t n = c->tx_len < cap ? c->tx_len : cap;
    if (n) memcpy(out, c->tx, n);
    if (n < c->tx_len) memmove(c->tx, c->tx + n, c->tx_len - n);
    c->tx_len -= n;
    return n;
}

size_t geck_conn_tx_pending(const geck_conn *c) { return c->tx_len; }

const uint8_t *geck_conn_tx_ptr(const geck_conn *c, size_t *len) {
    *len = c->tx_len;
    return c->tx;
}

void geck_conn_tx_consume(geck_conn *c, size_t n) {
    if (n > c->tx_len) n = c->tx_len;
    if (n < c->tx_len) memmove(c->tx, c->tx + n, c->tx_len - n);
    c->tx_len -= n;
}

int geck_conn_send_mode(geck_conn *c, int mode) {
    if (c->state != GECK_ST_READY) return -1;
    c->mode = mode;
    uint8_t b = (uint8_t)mode;
    return queue_frame(c, GECK_MSG_MODE, &b, 1);
}

int geck_conn_send_input(geck_conn *c, const geck_input_frame *f) {
    if (c->state != GECK_ST_READY) return -1;
    uint8_t payload[GECK_INPUT_PAYLOAD_LEN];
    geck_encode_input_payload(payload, f->move_x, f->move_y, f->look_x, f->look_y,
                              f->mouse_dx, f->mouse_dy, f->trigger_l, f->trigger_r,
                              f->keys, f->mouse_buttons, f->dpad);
    return queue_frame(c, GECK_MSG_INPUT, payload, sizeof(payload));
}

int geck_conn_send_ping(geck_conn *c, uint32_t client_time_ms) {
    if (c->state != GECK_ST_READY) return -1;
    uint8_t p[4];
    geck_put_u32(p, client_time_ms);
    return queue_frame(c, GECK_MSG_PING, p, 4);
}

int geck_conn_send_pong(geck_conn *c, uint32_t echo, uint32_t server_time_ms) {
    if (c->state != GECK_ST_READY) return -1;
    uint8_t p[8];
    geck_put_u32(p, echo);
    geck_put_u32(p + 4, server_time_ms);
    return queue_frame(c, GECK_MSG_PONG, p, 8);
}

int geck_conn_send_status(geck_conn *c, const char *utf8_text) {
    if (c->state != GECK_ST_READY) return -1;
    /* A leading 0x01 marks an error-level notice (payload[0] = 1); text follows. */
    uint8_t level = 0;
    if (utf8_text[0] == '\x01') { level = 1; utf8_text++; }
    size_t n = strlen(utf8_text);
    if (n > GECK_MAX_FRAME - 2) n = GECK_MAX_FRAME - 2;
    uint8_t payload[GECK_MAX_FRAME];
    payload[0] = level;
    memcpy(payload + 1, utf8_text, n);
    return queue_frame(c, GECK_MSG_STATUS, payload, n + 1);
}

int geck_conn_send_bye(geck_conn *c) {
    if (c->state != GECK_ST_READY) return -1;
    return queue_frame(c, GECK_MSG_BYE, NULL, 0);
}

int geck_conn_send_keymap(geck_conn *c, const uint8_t map[GECK_ACTION_COUNT]) {
    if (c->state != GECK_ST_READY) return -1;
    return queue_frame(c, GECK_MSG_KEYMAP, map, GECK_ACTION_COUNT);
}

const char *geck_fail_text(int reason) {
    switch (reason) {
        case GECK_FAIL_NONE: return "нет ошибки";
        case GECK_FAIL_BAD_PROTO: return "несовместимая версия или повреждённые данные";
        case GECK_FAIL_BAD_CODE: return "неверный код подключения или адрес";
        case GECK_FAIL_BAD_KEY: return "ошибка обмена ключами";
        case GECK_FAIL_SERVER_AUTH: return "не удалось проверить подлинность ПК";
        case GECK_FAIL_BAD_FRAME: return "повреждённый или подделанный пакет";
        case GECK_FAIL_TIMEOUT: return "связь потеряна (тайм-аут)";
        case GECK_FAIL_PEER_CLOSED: return "удалённая сторона закрыла соединение";
        case GECK_FAIL_BUSY: return "ПК занят: слишком много подключений";
        default: return "неизвестная ошибка";
    }
}
