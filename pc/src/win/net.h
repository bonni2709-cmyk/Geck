/* Geck Remote - Windows TCP server adapter over the portable connection core. */
#ifndef GECK_NET_H
#define GECK_NET_H

#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <stdint.h>
#include "core/connection.h"

#ifdef __cplusplus
extern "C" {
#endif

#define GECK_MAX_CLIENTS 4

typedef struct geck_client {
    SOCKET sock;
    geck_conn conn;
    uint32_t last_rx_ms;
    uint32_t last_ping_ms;
    int ping_pending;
    uint32_t ping_sent_at;
    uint32_t rtt_ms;
    struct geck_client *next;
} geck_client;

/* UI-facing callbacks */
typedef struct {
    void *user;
    void (*log)(void *user, const char *utf8);
    void (*changed)(void *user);                     /* status changed: update UI */
    void (*input)(void *user, geck_client *c, const geck_input_frame *f);
    void (*mode)(void *user, geck_client *c, int mode);
    void (*keymap)(void *user, geck_client *c);
    void (*message)(void *user, geck_client *c, uint8_t type, const uint8_t *payload, size_t len);
} geck_net_cb;

typedef struct {
    SOCKET listen_sock;
    unsigned short port;
    char code[GECK_PAIRING_CODE_LEN + 1];
    geck_client *clients;
    geck_net_cb cb;
    int running;
} geck_net;

int geck_net_global_init(void);
int geck_net_start(geck_net *n, unsigned short port, const char *code, const geck_net_cb *cb, int *err);
void geck_net_stop(geck_net *n);
void geck_net_poll(geck_net *n);
int geck_net_client_count(const geck_net *n);
geck_client *geck_net_first_ready(const geck_net *n);
void geck_net_close_client(geck_net *n, geck_client *c, const char *reason);
void geck_net_new_code(geck_net *n, char out[GECK_PAIRING_CODE_LEN + 1]);

/* Send helpers (no-op if not ready) */
int geck_net_send_status(geck_net *n, geck_client *c, const char *text);
int geck_net_send_mode(geck_net *n, geck_client *c, int mode);
int geck_net_send_bye(geck_net *n, geck_client *c);

#ifdef __cplusplus
}
#endif

#endif
