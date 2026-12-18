/* Geck Remote - Windows TCP server adapter over the portable connection core. */
#include "net.h"
#include "core/crypto.h"
#include <bcrypt.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>

static int win_random(uint8_t *buf, size_t len) {
    return BCryptGenRandom(NULL, buf, (ULONG)len, BCRYPT_USE_SYSTEM_PREFERRED_RNG) == 0 ? 0 : -1;
}

static uint32_t win_now32(void) { return (uint32_t)GetTickCount(); }

int geck_net_global_init(void) {
    WSADATA wsa;
    if (WSAStartup(MAKEWORD(2, 2), &wsa) != 0) return -1;
    geck_conn_set_random(win_random);
    geck_conn_set_clock(win_now32);
    return 0;
}

void geck_net_new_code(geck_net *n, char out[GECK_PAIRING_CODE_LEN + 1]) {
    uint8_t rnd[GECK_PAIRING_CODE_LEN];
    if (win_random(rnd, sizeof(rnd)) != 0) {
        DWORD t = GetTickCount();
        for (size_t i = 0; i < sizeof(rnd); i++) rnd[i] = (uint8_t)(t * (i + 13) + i * 7);
    }
    for (int i = 0; i < GECK_PAIRING_CODE_LEN; i++) out[i] = (char)('0' + (rnd[i] % 10));
    out[GECK_PAIRING_CODE_LEN] = 0;
    memcpy(n->code, out, GECK_PAIRING_CODE_LEN + 1);
}

static void set_nonblocking(SOCKET s) {
    u_long mode = 1;
    ioctlsocket(s, FIONBIO, &mode);
}

/* Per-client context carrying net + client pointers into shared callbacks. */
typedef struct client_wrap {
    geck_client *client;
    geck_net *net;
} client_wrap;

static void cb_ready(void *user) {
    client_wrap *w = (client_wrap *)user;
    w->client->last_rx_ms = GetTickCount();
    if (w->net->cb.log) w->net->cb.log(w->net->cb.user, "Клиент подключён, канал зашифрован (ChaCha20-Poly1305)");
    if (w->net->cb.changed) w->net->cb.changed(w->net->cb.user);
}
static void cb_failed(void *user, int reason, const char *detail) {
    client_wrap *w = (client_wrap *)user;
    char msg[200];
    snprintf(msg, sizeof(msg), "Соединение закрыто: %s (%s)", geck_fail_text(reason), detail ? detail : "");
    if (w->net->cb.log) w->net->cb.log(w->net->cb.user, msg);
    /* defer socket close: mark via state; poll loop prunes */
    if (w->net->cb.changed) w->net->cb.changed(w->net->cb.user);
}
static void cb_input(void *user, const geck_input_frame *f) {
    client_wrap *w = (client_wrap *)user;
    w->client->last_rx_ms = GetTickCount();
    w->client->ping_pending = 0;
    if (w->net->cb.input) w->net->cb.input(w->net->cb.user, w->client, f);
}
static void cb_mode(void *user, int mode) {
    client_wrap *w = (client_wrap *)user;
    w->client->last_rx_ms = GetTickCount();
    w->client->ping_pending = 0;
    if (w->net->cb.mode) w->net->cb.mode(w->net->cb.user, w->client, mode);
}
static void cb_keymap(void *user) {
    client_wrap *w = (client_wrap *)user;
    if (w->net->cb.keymap) w->net->cb.keymap(w->net->cb.user, w->client);
}
static void cb_message(void *user, uint8_t type, const uint8_t *payload, size_t len) {
    client_wrap *w = (client_wrap *)user;
    if (w->net->cb.message) w->net->cb.message(w->net->cb.user, w->client, type, payload, len);
}
static void cb_pong(void *user, uint32_t echo, uint32_t server_time) {
    (void)echo;
    client_wrap *w = (client_wrap *)user;
    geck_client *c = w->client;
    c->ping_pending = 0;
    c->last_rx_ms = GetTickCount();
    /* echo = our millisecond timestamp when supported, otherwise server-side echo */
    uint32_t now = GetTickCount();
    uint32_t rtt = now - echo;
    if (rtt > 60000u) rtt = now - c->ping_sent_at;
    (void)server_time;
    if (rtt <= 60000u) c->rtt_ms = rtt;
}

int geck_net_start(geck_net *n, unsigned short port, const char *code, const geck_net_cb *cb, int *err) {
    memset(n, 0, sizeof(*n));
    n->listen_sock = INVALID_SOCKET;
    n->port = port;
    if (cb) n->cb = *cb;

    SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == INVALID_SOCKET) { if (err) *err = WSAGetLastError(); return -1; }
    BOOL yes = TRUE;
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, (const char *)&yes, sizeof(yes));
    /* Do not allow other processes to hijack our port silently */
    setsockopt(s, SOL_SOCKET, SO_EXCLUSIVEADDRUSE, (const char *)&yes, sizeof(yes));

    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_ANY);
    addr.sin_port = htons(port);
    if (bind(s, (struct sockaddr *)&addr, sizeof(addr)) == SOCKET_ERROR) {
        if (err) *err = WSAGetLastError();
        closesocket(s);
        return -1;
    }
    if (listen(s, 8) == SOCKET_ERROR) {
        if (err) *err = WSAGetLastError();
        closesocket(s);
        return -1;
    }
    set_nonblocking(s);
    n->listen_sock = s;
    n->running = 1;

    if (code && strlen(code) == GECK_PAIRING_CODE_LEN) {
        memcpy(n->code, code, GECK_PAIRING_CODE_LEN + 1);
    } else {
        geck_net_new_code(n, n->code);
    }
    return 0;
}

static void flush_client(geck_client *c);

void geck_net_stop(geck_net *n) {
    geck_client *c = n->clients;
    while (c) {
        geck_client *nx = c->next;
        if (c->sock != INVALID_SOCKET) {
            if (c->conn.state == GECK_ST_READY) geck_conn_send_bye(&c->conn);
            flush_client(c);
            closesocket(c->sock);
            c->sock = INVALID_SOCKET;
        }
        free(c->conn.cb.user);
        free(c);
        c = nx;
    }
    n->clients = NULL;
    if (n->listen_sock != INVALID_SOCKET) {
        closesocket(n->listen_sock);
        n->listen_sock = INVALID_SOCKET;
    }
    n->running = 0;
}

static void flush_client(geck_client *c) {
    for (;;) {
        size_t len = 0;
        const uint8_t *p = geck_conn_tx_ptr(&c->conn, &len);
        if (len == 0) break;
        int r = send(c->sock, (const char *)p, (int)len, 0);
        if (r > 0) {
            geck_conn_tx_consume(&c->conn, (size_t)r);
            if ((size_t)r < len) break; /* socket busy, retry next poll */
            continue;
        }
        if (r == SOCKET_ERROR) {
            int e = WSAGetLastError();
            if (e == WSAEWOULDBLOCK) break;
        }
        break;
    }
}

static void close_client_internal(geck_client *c) {
    if (c->sock != INVALID_SOCKET) {
        if (c->conn.state == GECK_ST_READY && c->conn.tx_len == 0) geck_conn_send_bye(&c->conn);
        flush_client(c);
        closesocket(c->sock);
        c->sock = INVALID_SOCKET;
    }
}

void geck_net_close_client(geck_net *n, geck_client *c, const char *reason) {
    (void)reason;
    close_client_internal(c);
    if (n->cb.changed) n->cb.changed(n->cb.user);
}

static void poll_client(geck_net *n, geck_client *c) {
    uint8_t buf[2048];
    for (;;) {
        int r = recv(c->sock, (char *)buf, sizeof(buf), 0);
        if (r > 0) {
            c->last_rx_ms = GetTickCount();
            geck_conn_feed(&c->conn, buf, (size_t)r);
            if (c->conn.state == GECK_ST_FAILED) break;
            if (r < (int)sizeof(buf)) break;
            continue;
        }
        if (r == 0) {
            /* peer closed */
            if (c->conn.state == GECK_ST_READY) {
                geck_conn_fail(&c->conn, GECK_FAIL_PEER_CLOSED, "socket_eof");
            } else {
                geck_conn_fail(&c->conn, GECK_FAIL_PEER_CLOSED, "socket_eof");
            }
            break;
        }
        int e = WSAGetLastError();
        if (e == WSAEWOULDBLOCK) break;
        if (e == WSAEINTR) continue;
        geck_conn_fail(&c->conn, GECK_FAIL_PEER_CLOSED, "socket_error");
        break;
    }
    flush_client(c);
    if (c->conn.state == GECK_ST_READY) {
        uint32_t now = GetTickCount();
        if ((uint32_t)(now - c->last_rx_ms) > 6000) {
            geck_conn_fail(&c->conn, GECK_FAIL_TIMEOUT, "idle_timeout");
        } else if (!c->ping_pending && (uint32_t)(now - c->last_ping_ms) >= 1000) {
            c->ping_pending = 1;
            c->ping_sent_at = now;
            c->last_ping_ms = now;
            geck_conn_send_ping(&c->conn, now);
            flush_client(c);
        }
    } else if (c->conn.state != GECK_ST_FAILED) {
        uint32_t now = GetTickCount();
        if ((uint32_t)(now - c->last_rx_ms) > 5000) {
            /* stuck handshake */
            geck_conn_fail(&c->conn, GECK_FAIL_TIMEOUT, "handshake_timeout");
        }
    }
    if (c->conn.state == GECK_ST_FAILED) close_client_internal(c);
}

void geck_net_poll(geck_net *n) {
    if (!n->running) return;
    /* accept */
    for (;;) {
        struct sockaddr_in peer;
        int plen = sizeof(peer);
        SOCKET s = accept(n->listen_sock, (struct sockaddr *)&peer, &plen);
        if (s == INVALID_SOCKET) break;
        int count = 0;
        for (geck_client *x = n->clients; x; x = x->next) count++;
        if (count >= GECK_MAX_CLIENTS) {
            const char *busy = "GECK1 AUTH_FAIL BUSY\n";
            send(s, busy, (int)strlen(busy), 0);
            closesocket(s);
            continue;
        }
        geck_client *c = (geck_client *)calloc(1, sizeof(geck_client));
        client_wrap *w = (client_wrap *)calloc(1, sizeof(client_wrap));
        if (!c || !w) { if (c) free(c); if (w) free(w); closesocket(s); continue; }
        c->sock = s;
        c->last_rx_ms = GetTickCount();
        c->last_ping_ms = GetTickCount();
        w->client = c;
        w->net = n;
        geck_conn_cb cb;
        memset(&cb, 0, sizeof(cb));
        cb.user = w;
        cb.on_ready = cb_ready;
        cb.on_failed = cb_failed;
        cb.on_input = cb_input;
        cb.on_mode = cb_mode;
        cb.on_keymap = cb_keymap;
        cb.on_message = cb_message;
        cb.on_pong = cb_pong;
        geck_conn_init_server(&c->conn, n->code, &cb);
        set_nonblocking(s);
        int one = 1;
        setsockopt(s, IPPROTO_TCP, TCP_NODELAY, (const char *)&one, sizeof(one));
        c->next = n->clients;
        n->clients = c;

        char ip[64] = "?";
        inet_ntop(AF_INET, &peer.sin_addr, ip, sizeof(ip));
        if (n->cb.log) { char m[160]; snprintf(m, sizeof(m), "Подключение с %s — ожидание рукопожатия", ip); n->cb.log(n->cb.user, m); }
    }

    geck_client *c = n->clients;
    while (c) {
        geck_client *nx = c->next;
        if (c->sock != INVALID_SOCKET) poll_client(n, c);
        c = nx;
    }

    /* prune closed */
    geck_client **pp = &n->clients;
    while (*pp) {
        geck_client *cur = *pp;
        if (cur->sock == INVALID_SOCKET) {
            *pp = cur->next;
            free(cur->conn.cb.user);
            free(cur);
        } else {
            pp = &cur->next;
        }
    }
}

int geck_net_client_count(const geck_net *n) {
    int c = 0;
    for (geck_client *x = n->clients; x; x = x->next) if (x->sock != INVALID_SOCKET && x->conn.state == GECK_ST_READY) c++;
    return c;
}

geck_client *geck_net_first_ready(const geck_net *n) {
    for (geck_client *x = n->clients; x; x = x->next) if (x->sock != INVALID_SOCKET && x->conn.state == GECK_ST_READY) return x;
    return NULL;
}

int geck_net_send_status(geck_net *n, geck_client *c, const char *text) {
    if (!c || c->sock == INVALID_SOCKET) return -1;
    int r = geck_conn_send_status(&c->conn, text);
    flush_client(c);
    return r;
}

int geck_net_send_mode(geck_net *n, geck_client *c, int mode) {
    if (!c || c->sock == INVALID_SOCKET) return -1;
    int r = geck_conn_send_mode(&c->conn, mode);
    flush_client(c);
    return r;
}

int geck_net_send_bye(geck_net *n, geck_client *c) {
    if (!c || c->sock == INVALID_SOCKET) return -1;
    geck_conn_send_bye(&c->conn);
    flush_client(c);
    return 0;
}
