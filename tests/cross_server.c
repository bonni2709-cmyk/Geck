/*
 * Cross-test TCP server for interoperability testing with the Android Java client.
 * Usage: cross_server <port> <pairing_code> <timeout_sec> [expect_tamper]
 * Prints READY / INPUT lines / FAIL lines. Exit code 0 if at least one input
 * was received (or "expect_tamper" mode: exit 0 if tampering was detected).
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <errno.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <fcntl.h>

#include "core/connection.h"
#include "core/crypto.h"

static int g_ready = 0, g_failed = 0, g_inputs = 0;
static int g_fail_reason = 0;
static char g_fail_detail[128];
static float g_last_my, g_last_mx, g_last_lx;
static uint32_t g_last_keys = 0, g_last_protanki = 0;
static int g_modes = 0, g_last_mode = -1;
static int g_ping_sent = 0;
static int g_keymap_ok = 0;
static int g_pong = 0;

static uint32_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (uint32_t)(ts.tv_sec * 1000 + ts.tv_nsec / 1000000);
}
static int platform_random(uint8_t *buf, size_t len) {
    FILE *f = fopen("/dev/urandom", "rb");
    if (!f) return -1;
    size_t got = fread(buf, 1, len, f);
    fclose(f);
    return got == len ? 0 : -1;
}
static void on_ready(void *u) { (void)u; g_ready++; printf("READY\n"); fflush(stdout); }
static void on_failed(void *u, int reason, const char *d) {
    (void)u;
    g_failed = 1; g_fail_reason = reason;
    strncpy(g_fail_detail, d ? d : "", sizeof(g_fail_detail) - 1);
    printf("FAIL %d %s\n", reason, d ? d : "");
    fflush(stdout);
}
static void on_input(void *u, const geck_input_frame *f) {
    (void)u;
    g_inputs++;
    g_last_my = f->move_y; g_last_mx = f->move_x; g_last_lx = f->look_x; g_last_keys = f->keys;
    g_last_protanki = geck_protanki_keys(f);
    printf("INPUT #%d mx=%.2f my=%.2f lx=%.2f keys=%u mdx=%.2f mb=%u dpad=%u protanki=%u\n", g_inputs,
           f->move_x, f->move_y, f->look_x, f->keys, f->mouse_dx, f->mouse_buttons, f->dpad, g_last_protanki);
    fflush(stdout);
}
static void on_mode(void *u, int mode) { (void)u; g_modes++; g_last_mode = mode; printf("MODE %d\n", mode); fflush(stdout); }
static void on_keymap(void *u) {
    (void)u;
    g_keymap_ok = 1;
    printf("KEYMAP\n"); fflush(stdout);
}
static void on_pong(void *u, uint32_t echo, uint32_t t) { (void)u; (void)t; g_pong++; printf("PONG echo=%u\n", echo); fflush(stdout); }

int main(int argc, char **argv) {
    if (argc < 4) { fprintf(stderr, "usage: cross_server port code timeout_sec [tamper]\n"); return 2; }
    int port = atoi(argv[1]);
    const char *code = argv[2];
    int timeout = atoi(argv[3]);
    int tamper_mode = (argc > 4 && strcmp(argv[4], "tamper") == 0);

    geck_conn_set_random(platform_random);
    geck_conn_set_clock(now_ms);

    int ls = socket(AF_INET, SOCK_STREAM, 0);
    int yes = 1;
    setsockopt(ls, SOL_SOCKET, SO_REUSEADDR, &yes, sizeof(yes));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    addr.sin_port = htons((uint16_t)port);
    if (bind(ls, (struct sockaddr *)&addr, sizeof(addr)) != 0) { perror("bind"); return 2; }
    if (listen(ls, 4) != 0) { perror("listen"); return 2; }
    printf("LISTENING %d\n", port);
    fflush(stdout);

    int cs = -1;
    uint32_t start = now_ms();
    while (cs < 0 && now_ms() - start < (uint32_t)timeout * 1000) {
        struct sockaddr_in peer;
        socklen_t plen = sizeof(peer);
        cs = accept(ls, (struct sockaddr *)&peer, &plen);
        if (cs < 0) usleep(10000);
    }
    if (cs < 0) { printf("TIMEOUT_NO_CLIENT\n"); return 3; }
    const char *name = "AndroidTest";
    (void)name;
    int one = 1;
    setsockopt(cs, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));

    geck_conn conn;
    geck_conn_cb cb;
    memset(&cb, 0, sizeof(cb));
    cb.on_ready = on_ready;
    cb.on_failed = on_failed;
    cb.on_input = on_input;
    cb.on_mode = on_mode;
    cb.on_keymap = on_keymap;
    cb.on_pong = on_pong;
    geck_conn_init_server(&conn, code, &cb);

    uint8_t buf[2048];
    start = now_ms();
    int tamper_done = 0;
    while (now_ms() - start < (uint32_t)timeout * 1000) {
        fd_set fds;
        FD_ZERO(&fds);
        FD_SET(cs, &fds);
        struct timeval tv = {0, 20000};
        int rc = select(cs + 1, &fds, NULL, NULL, &tv);
        if (rc > 0) {
            uint8_t in[1024];
            ssize_t n = recv(cs, in, sizeof(in), 0);
            if (n <= 0) { if (n == 0) { printf("PEER_CLOSED\n"); break; } continue; }
            if (tamper_mode && g_ready && !tamper_done) {
                in[n / 2] ^= 0x55;
                tamper_done = 1;
            }
            geck_conn_feed(&conn, in, (size_t)n);
        }
        for (;;) {
            size_t k;
            const uint8_t *p = geck_conn_tx_ptr(&conn, &k);
            if (k == 0) break;
            ssize_t w = send(cs, p, k, 0);
            if (w > 0) geck_conn_tx_consume(&conn, (size_t)w);
            else break;
        }
        if (g_ready && !g_ping_sent) { geck_conn_send_ping(&conn, now_ms()); g_ping_sent = 1; }
        if (g_failed) break;
        if (!tamper_mode && g_inputs >= 5 && g_modes >= 1 && g_keymap_ok && g_pong >= 1) {
            /* give client a moment to close */
            usleep(200000);
            break;
        }
    }
    if (tamper_mode) {
        printf("TAMPER_RESULT failed=%d reason=%d\n", g_failed, g_fail_reason);
        return (g_failed && g_fail_reason == GECK_FAIL_BAD_FRAME) ? 0 : 1;
    }
    printf("SUMMARY ready=%d failed=%d inputs=%d modes=%d keymap=%d pong=%d last_my=%.2f last_mx=%.2f last_keys=%u last_lx=%.2f last_protanki=%u\n",
           g_ready, g_failed, g_inputs, g_modes, g_keymap_ok, g_pong, g_last_my, g_last_mx, g_last_keys, g_last_lx, g_last_protanki);
    if (g_ready && g_inputs >= 5 && g_modes >= 1 && g_keymap_ok && g_pong >= 1) return 0;
    return 1;
}
