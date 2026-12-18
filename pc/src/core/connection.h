/*
 * Geck Remote - transport-agnostic connection state machine (handshake + encrypted frames).
 * Used by the Windows server and by host tests (Linux), and mirrored 1:1 in the
 * Android Java implementation (Protocol.java).
 */
#ifndef GECK_CONNECTION_H
#define GECK_CONNECTION_H

#include <stddef.h>
#include <stdint.h>
#include "core/proto.h"
#include "core/motion.h"
#include "core/keys.h"

#ifdef __cplusplus
extern "C" {
#endif

#define GECK_CONN_TX_CAP 32768
#define GECK_CONN_RX_CAP 8192

enum geck_conn_role { GECK_ROLE_SERVER = 0, GECK_ROLE_CLIENT = 1 };

enum geck_conn_state {
    GECK_ST_IDLE = 0,
    GECK_ST_HELLO_SENT,      /* client: sent HELLO */
    GECK_ST_CHALLENGE_SENT,  /* server: sent CHALLENGE */
    GECK_ST_AUTH_SENT,       /* client: sent AUTH */
    GECK_ST_READY,           /* encrypted channel active */
    GECK_ST_FAILED
};

/* Failure reasons (also sent in AUTH_FAIL text by the server). */
enum geck_fail_reason {
    GECK_FAIL_NONE = 0,
    GECK_FAIL_BAD_PROTO,
    GECK_FAIL_BAD_CODE,
    GECK_FAIL_BAD_KEY,
    GECK_FAIL_SERVER_AUTH,   /* client: server tag mismatch */
    GECK_FAIL_BAD_FRAME,     /* AEAD failure / framing error */
    GECK_FAIL_TIMEOUT,
    GECK_FAIL_PEER_CLOSED,
    GECK_FAIL_BUSY
};

typedef struct {
    void *user;
    void (*on_ready)(void *user);
    void (*on_failed)(void *user, int reason, const char *detail);
    void (*on_input)(void *user, const geck_input_frame *f);
    void (*on_mode)(void *user, int mode);
    void (*on_message)(void *user, uint8_t type, const uint8_t *payload, size_t len);
    void (*on_pong)(void *user, uint32_t echo, uint32_t server_time_ms);
    void (*on_peer_name)(void *user, const char *name);
    void (*on_keymap)(void *user);
} geck_conn_cb;

typedef struct geck_conn {
    int role;
    int state;
    int fail_reason;
    char fail_detail[96];

    char code[GECK_PAIRING_CODE_LEN + 1];
    char peer_name[GECK_MAX_NAME + 1];
    char own_name[GECK_MAX_NAME + 1];

    uint8_t priv[32];
    uint8_t pub[32];
    uint8_t nonce_own[16];
    uint8_t nonce_peer[16];
    uint8_t peer_pub[32];
    uint8_t shared_tmp[32];
    struct geck_keys keys;

    int mode;
    uint8_t keymap[GECK_ACTION_COUNT];
    int keymap_set;

    uint8_t rx[GECK_CONN_RX_CAP];
    size_t rx_len;
    uint8_t tx[GECK_CONN_TX_CAP];
    size_t tx_len;

    geck_conn_cb cb;
} geck_conn;

/* fill bytes with random data; platform hook (geck_conn_set_random) */
typedef int (*geck_random_fn)(uint8_t *buf, size_t len);
void geck_conn_set_random(geck_random_fn fn);

/* Monotonic millisecond clock hook (used for PONG server_time). */
typedef uint32_t (*geck_clock_fn)(void);
void geck_conn_set_clock(geck_clock_fn fn);

/* Initialize as client. Call geck_conn_start_client() to emit HELLO. */
void geck_conn_init_client(geck_conn *c, const char *code, const char *device_name, const geck_conn_cb *cb);
/* Initialize as server. Pairing code must be GECK_PAIRING_CODE_LEN chars. */
void geck_conn_init_server(geck_conn *c, const char *code, const geck_conn_cb *cb);

/* Client: generate keys and queue HELLO. */
int geck_conn_start_client(geck_conn *c);

/* Feed bytes received from the socket. Returns 0 ok, -1 conn failed. */
int geck_conn_feed(geck_conn *c, const uint8_t *data, size_t len);

/* Pull queued outgoing bytes. Returns number of bytes copied. */
size_t geck_conn_take_tx(geck_conn *c, uint8_t *out, size_t cap);

/* queued tx bytes remaining */
size_t geck_conn_tx_pending(const geck_conn *c);
/* Zero-copy access to queued outgoing bytes (valid until next tx operation). */
const uint8_t *geck_conn_tx_ptr(const geck_conn *c, size_t *len);
/* Consume n sent bytes from the front of the tx queue. */
void geck_conn_tx_consume(geck_conn *c, size_t n);

/* Send encrypted frames (valid in READY state). Return 0 ok, -1 otherwise. */
int geck_conn_send_mode(geck_conn *c, int mode);
int geck_conn_send_input(geck_conn *c, const geck_input_frame *f);
int geck_conn_send_ping(geck_conn *c, uint32_t client_time_ms);
int geck_conn_send_pong(geck_conn *c, uint32_t echo, uint32_t server_time_ms);
int geck_conn_send_status(geck_conn *c, const char *utf8_text);
int geck_conn_send_bye(geck_conn *c);
int geck_conn_send_keymap(geck_conn *c, const uint8_t map[GECK_ACTION_COUNT]);

/* Mark failed and notify callback once. */
void geck_conn_fail(geck_conn *c, int reason, const char *detail);

/* Human-readable (Russian) description of a failure reason. */
const char *geck_fail_text(int reason);

#ifdef __cplusplus
}
#endif

#endif
