/* Geck Remote - in-memory loopback tests for the connection state machine. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "core/connection.h"

static int g_fail = 0, g_checks = 0;
#define CHECK(cond, msg) do { g_checks++; if (!(cond)) { g_fail++; printf("FAIL: %s (%s:%d)\n", msg, __FILE__, __LINE__); } } while (0)

static uint32_t g_rng_state = 0x12345678u;
static int test_random(uint8_t *buf, size_t len) {
    for (size_t i = 0; i < len; i++) {
        g_rng_state = g_rng_state * 1664525u + 1013904223u;
        buf[i] = (uint8_t)(g_rng_state >> 24);
    }
    return 0;
}
static uint32_t g_now = 1000;
static uint32_t test_clock(void) { return g_now; }

/* Simple two-endpoint harness with byte-granular pumping. */
typedef struct {
    geck_conn client, server;
    int client_ready, server_ready;
    int client_fail, server_fail;
    int inputs;
    geck_input_frame last_input;
    int modes;
    int last_mode;
    uint32_t pong_echo, pong_time;
    char peer_name[64];
    char status_msg[256];
    int byes;
} harness;

static void h_on_client_ready(void *u) { ((harness *)u)->client_ready++; }
static void h_on_server_ready(void *u) { ((harness *)u)->server_ready++; }
static void h_on_client_fail(void *u, int reason, const char *d) { (void)d; ((harness *)u)->client_fail = reason; }
static void h_on_server_fail(void *u, int reason, const char *d) { (void)d; ((harness *)u)->server_fail = reason; }
static void h_on_input(void *u, const geck_input_frame *f) { harness *h = (harness *)u; h->inputs++; h->last_input = *f; }
static void h_on_mode(void *u, int mode) { harness *h = (harness *)u; h->modes++; h->last_mode = mode; }
static void h_on_pong(void *u, uint32_t echo, uint32_t t) { harness *h = (harness *)u; h->pong_echo = echo; h->pong_time = t; }
static void h_on_peer_name(void *u, const char *name) { strncpy(((harness *)u)->peer_name, name, 63); }
static void h_on_message(void *u, uint8_t type, const uint8_t *payload, size_t len) {
    harness *h = (harness *)u;
    if (type == GECK_MSG_STATUS && len > 1) {
        size_t n = len - 1; if (n > 255) n = 255;
        memcpy(h->status_msg, payload + 1, n); h->status_msg[n] = 0;
    }
}

/* Pump bytes between endpoints; chunk = max bytes per feed. */
static void pump(harness *h, int chunk) {
    for (int iter = 0; iter < 200; iter++) {
        int moved = 0;
        uint8_t buf[1024];
        for (;;) {
            size_t n = geck_conn_take_tx(&h->client, buf, chunk > 0 ? (size_t)chunk : sizeof(buf));
            if (n == 0) break;
            moved = 1;
            geck_conn_feed(&h->server, buf, n);
        }
        for (;;) {
            size_t n = geck_conn_take_tx(&h->server, buf, chunk > 0 ? (size_t)chunk : sizeof(buf));
            if (n == 0) break;
            moved = 1;
            geck_conn_feed(&h->client, buf, n);
        }
        if (!moved) break;
    }
}

static void setup(harness *h, const char *client_code, const char *server_code, int chunk) {
    memset(h, 0, sizeof(*h));
    geck_conn_cb ccb = {h, h_on_client_ready, h_on_client_fail, h_on_input, h_on_mode, h_on_message, h_on_pong, 0, 0};
    geck_conn_cb scb = {h, h_on_server_ready, h_on_server_fail, h_on_input, h_on_mode, h_on_message, h_on_pong, h_on_peer_name, 0};
    geck_conn_init_client(&h->client, client_code, "Pixel_7", &ccb);
    geck_conn_init_server(&h->server, server_code, &scb);
    geck_conn_start_client(&h->client);
    pump(h, chunk);
}

static void test_handshake_ok(void) {
    harness h;
    setup(&h, "482913", "482913", 0);
    CHECK(h.client_ready == 1, "client ready after handshake");
    CHECK(h.server_ready == 1, "server ready after handshake");
    CHECK(h.client_fail == 0 && h.server_fail == 0, "no failures on good handshake");
    CHECK(strcmp(h.peer_name, "Pixel_7") == 0, "server learned client name");
    CHECK(h.client.state == GECK_ST_READY && h.server.state == GECK_ST_READY, "both READY");
}

static void test_handshake_bytewise(void) {
    harness h;
    setup(&h, "000000", "000000", 1); /* 1 byte per feed */
    CHECK(h.client_ready == 1 && h.server_ready == 1, "byte-wise handshake succeeds");

    /* send input byte-wise */
    geck_input_frame f;
    geck_input_frame_clear(&f);
    f.move_y = 1.0f;
    f.move_x = -0.5f;
    f.look_x = 0.25f;
    f.keys = (1u << 0) | (1u << 7);
    f.mouse_dx = 3.5f;
    f.mouse_buttons = 1;
    geck_conn_send_input(&h.client, &f);
    pump(&h, 1);
    CHECK(h.inputs == 1, "one input delivered byte-wise");
    CHECK(h.last_input.move_y == 1.0f && h.last_input.move_x == -0.5f, "input axes preserved");
    CHECK(h.last_input.keys == ((1u << 0) | (1u << 7)), "input keys preserved");
    CHECK(h.last_input.mouse_dx == 3.5f && h.last_input.mouse_buttons == 1, "mouse fields preserved");
}

static void test_wrong_code(void) {
    harness h;
    setup(&h, "111111", "222222", 0);
    CHECK(h.client_ready == 0 && h.server_ready == 0, "wrong code no ready");
    CHECK(h.server_fail == GECK_FAIL_BAD_CODE, "server reports BAD_CODE");
    CHECK(h.client_fail == GECK_FAIL_BAD_CODE, "client reports BAD_CODE");
}

static void test_many_inputs_and_modes(void) {
    harness h;
    setup(&h, "482913", "482913", 0);
    for (int i = 0; i < 500; i++) {
        geck_input_frame f;
        geck_input_frame_clear(&f);
        f.move_y = (i % 2) ? 1.0f : -1.0f;
        f.keys = (uint32_t)i;
        geck_conn_send_input(&h.client, &f);
        pump(&h, 0); /* stream like a real connection */
    }
    CHECK(h.client.state == GECK_ST_READY, "client still ready after 500 frames");
    CHECK(h.inputs == 500, "500 inputs delivered in order");
    CHECK(h.last_input.keys == 499, "last input keys match");
    CHECK(h.client_fail == 0 && h.server_fail == 0, "no errors on stream");

    geck_conn_send_mode(&h.client, GECK_MODE_MOUSE);
    geck_conn_send_mode(&h.client, GECK_MODE_GAMEPAD);
    pump(&h, 0);
    CHECK(h.modes == 2 && h.last_mode == GECK_MODE_GAMEPAD, "mode changes delivered");

    geck_conn_send_status(&h.server, "ok");
    pump(&h, 0);
    CHECK(strcmp(h.status_msg, "ok") == 0, "status message delivered");
}

static void test_ping_pong(void) {
    harness h;
    setup(&h, "482913", "482913", 0);
    g_now = 54321;
    geck_conn_send_ping(&h.client, 1234);
    pump(&h, 0);
    CHECK(h.pong_echo == 1234, "pong echo");
    CHECK(h.pong_time == 54321, "pong server time");
}

static void test_tamper_encrypted(void) {
    harness h;
    setup(&h, "482913", "482913", 0);
    geck_input_frame f;
    geck_input_frame_clear(&f);
    f.move_y = 1.0f;
    geck_conn_send_input(&h.client, &f);
    uint8_t frame[GECK_WIRE_MAX];
    size_t n = geck_conn_take_tx(&h.client, frame, sizeof(frame));
    CHECK(n > 20, "frame produced");
    frame[10] ^= 0x40;
    int rc = geck_conn_feed(&h.server, frame, n);
    CHECK(rc == -1, "tampered encrypted frame rejected");
    CHECK(h.server_fail == GECK_FAIL_BAD_FRAME, "server reports bad frame");
    CHECK(h.inputs == 0, "tampered input not delivered");
}

static void test_bye_and_peer_closed(void) {
    harness h;
    setup(&h, "482913", "482913", 0);
    geck_conn_send_bye(&h.client);
    pump(&h, 0);
    CHECK(h.server_fail == GECK_FAIL_PEER_CLOSED, "server sees peer closed after BYE");
    CHECK(h.server_fail != 0, "server failed state set");
}

static void test_bad_proto(void) {
    geck_conn server;
    memset(&server, 0, sizeof(server));
    int failed = 0, ready = 0;
    /* callbacks */
    struct { int *f; int *r; } st = {&failed, &ready};
    (void)st;
    geck_conn_cb cb;
    memset(&cb, 0, sizeof(cb));
    geck_conn_init_server(&server, "482913", &cb);
    /* raw garbage */
    const char *garbage = "GET / HTTP/1.1\r\nHost: x\r\n\r\n";
    /* capture failures via callback */
    static int s_fail;
    static int s_ready;
    s_fail = 0; s_ready = 0;
    cb.user = &s_fail;
    (void)ready;
    geck_conn_feed(&server, (const uint8_t *)garbage, strlen(garbage));
    /* Without a callback for failure state still becomes FAILED */
    CHECK(server.state == GECK_ST_FAILED, "server rejects garbage input");
    uint8_t out[64];
    size_t n = geck_conn_take_tx(&server, out, sizeof(out));
    CHECK(n > 0 && memmem(out, n, "AUTH_FAIL", 9) != NULL, "server answers AUTH_FAIL to garbage");
}

int main(void) {
    geck_conn_set_random(test_random);
    geck_conn_set_clock(test_clock);
    test_handshake_ok();
    test_handshake_bytewise();
    test_wrong_code();
    test_many_inputs_and_modes();
    test_ping_pong();
    test_tamper_encrypted();
    test_bye_and_peer_closed();
    test_bad_proto();
    printf("\n%d checks, %d failures\n", g_checks, g_fail);
    return g_fail ? 1 : 0;
}
