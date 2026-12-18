/* Geck Remote - host unit tests for portable core (crypto, proto, keys, motion). */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>

#include "core/crypto.h"
#include "core/x25519.h"
#include "core/proto.h"
#include "core/keys.h"
#include "core/motion.h"

static int g_fail = 0;
static int g_checks = 0;

#define CHECK(cond, msg) do { \
    g_checks++; \
    if (!(cond)) { g_fail++; printf("FAIL: %s (%s:%d)\n", msg, __FILE__, __LINE__); } \
} while (0)

static void hexstr(const uint8_t *p, size_t n, char *out) {
    static const char *h = "0123456789abcdef";
    for (size_t i = 0; i < n; i++) { out[2 * i] = h[p[i] >> 4]; out[2 * i + 1] = h[p[i] & 15]; }
    out[2 * n] = 0;
}

static void test_crypto(void) {
    char h[200];
    /* ChaCha20 block vector checked against RFC 8439 / independent implementation */
    uint8_t key[32];
    for (int i = 0; i < 32; i++) key[i] = (uint8_t)i;
    uint8_t nonce[12] = {0, 0, 0, 0, 0, 0, 0, 0x4a, 0, 0, 0, 0};
    uint8_t blk[64];
    geck_chacha20_block(key, 1, nonce, blk);
    hexstr(blk, 64, h);
    CHECK(strcmp(h, "224f51f3401bd9e12fde276fb8631ded8c131f823d2c06e27e4fcaec9ef3cf788a3b0aa372600a92b57974cded2b9334794cba40c63e34cdea212c4cf07d41b7") == 0,
          "chacha20 block vector");

    /* HChaCha20 draft vector (draft-irtf-cfrg-xchacha section 2.2) */
    uint8_t hk[32];
    for (int i = 0; i < 32; i++) hk[i] = (uint8_t)i;
    uint8_t hn[16] = {0x00, 0x00, 0x00, 0x09, 0x00, 0x00, 0x00, 0x4a, 0x00, 0x00, 0x00, 0x00, 0x31, 0x41, 0x59, 0x27};
    uint8_t ho[32];
    geck_hchacha20(hk, hn, ho);
    hexstr(ho, 32, h);
    CHECK(strcmp(h, "82413b4227b27bfed30e42508a877d73a0f9e4d58a74a853c12ec41326d3ecdc") == 0, "hchacha20 vector");

    /* Poly1305 RFC 8439 2.5.2 */
    uint8_t pkey[32] = {0x85, 0xd6, 0xbe, 0x78, 0x57, 0x55, 0x6d, 0x33, 0x7f, 0x44, 0x52, 0xfe, 0x42, 0xd5, 0x06, 0xa8,
                        0x01, 0x03, 0x80, 0x8a, 0xfb, 0x0d, 0xb2, 0xfd, 0x4a, 0xbf, 0xf6, 0xaf, 0x41, 0x49, 0xf5, 0x1b};
    const char *msg = "Cryptographic Forum Research Group";
    uint8_t tag[16];
    geck_poly1305(pkey, (const uint8_t *)msg, strlen(msg), tag);
    hexstr(tag, 16, h);
    CHECK(strcmp(h, "a8061dc1305136c6c22b8baf0c0127a9") == 0, "poly1305 vector");

    /* AEAD RFC 8439 2.8.2 */
    uint8_t k2[32];
    for (int i = 0; i < 32; i++) k2[i] = (uint8_t)(0x80 + i);
    uint8_t n2[12] = {0x07, 0x00, 0x00, 0x00, 0x40, 0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47};
    uint8_t aad[12] = {0x50, 0x51, 0x52, 0x53, 0xc0, 0xc1, 0xc2, 0xc3, 0xc4, 0xc5, 0xc6, 0xc7};
    const char *pt = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.";
    size_t ptlen = strlen(pt);
    uint8_t ct[128], back[128];
    geck_aead_seal(k2, n2, aad, 12, (const uint8_t *)pt, ptlen, ct, tag);
    hexstr(ct, 16, h);
    CHECK(strcmp(h, "d31a8d34648e60db7b86afbc53ef7ec2") == 0, "aead ciphertext prefix");
    hexstr(tag, 16, h);
    CHECK(strcmp(h, "1ae10b594f09e26a7e902ecbd0600691") == 0, "aead tag");
    CHECK(geck_aead_open(k2, n2, aad, 12, ct, ptlen, tag, back) == 1, "aead open ok");
    CHECK(memcmp(back, pt, ptlen) == 0, "aead plaintext roundtrip");
    tag[0] ^= 1;
    CHECK(geck_aead_open(k2, n2, aad, 12, ct, ptlen, tag, back) == 0, "aead tamper detected");

    /* Roundtrip across many lengths (catches block-boundary bugs). */
    int rt_ok = 1;
    for (int len = 0; len <= 300; len++) {
        uint8_t kk[32], nn[12], ad[17], p[300], c[300], d[300], t[16];
        for (int i = 0; i < 32; i++) kk[i] = (uint8_t)i;
        for (int i = 0; i < 12; i++) nn[i] = (uint8_t)i;
        for (int i = 0; i < 17; i++) ad[i] = (uint8_t)i;
        for (int i = 0; i < len; i++) p[i] = (uint8_t)(i * 3);
        geck_aead_seal(kk, nn, ad, 17, p, (size_t)len, c, t);
        if (!geck_aead_open(kk, nn, ad, 17, c, (size_t)len, t, d) || memcmp(p, d, (size_t)len)) { rt_ok = 0; break; }
    }
    CHECK(rt_ok, "aead roundtrip 0..300 bytes");
}

static void test_x25519(void) {
    char h[80];
    /* RFC 7748 section 6.1 test vector */
    uint8_t a[32] = {0x77,0x07,0x6d,0x0a,0x73,0x18,0xa5,0x7d,0x3c,0x16,0xc1,0x72,0x51,0xb2,0x66,0x45,
                     0xdf,0x4c,0x2f,0x87,0xeb,0xc0,0x99,0x2a,0xb1,0x77,0xfb,0xa5,0x1d,0xb9,0x2c,0x2a};
    uint8_t b[32] = {0x5d,0xab,0x08,0x7e,0x62,0x4a,0x8a,0x4b,0x79,0xe1,0x7f,0x8b,0x83,0x80,0x0e,0xe6,
                     0x6f,0x3b,0xb1,0x29,0x26,0x18,0xb6,0xfd,0x1c,0x2f,0x8b,0x27,0xff,0x88,0xe0,0xeb};
    uint8_t A[32], B[32], s1[32], s2[32];
    geck_x25519_public(A, a);
    geck_x25519_public(B, b);
    hexstr(A, 32, h);
    CHECK(strcmp(h, "8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a") == 0, "x25519 alice public");
    hexstr(B, 32, h);
    CHECK(strcmp(h, "de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f") == 0, "x25519 bob public");
    geck_x25519(s1, a, B);
    geck_x25519(s2, b, A);
    hexstr(s1, 32, h);
    CHECK(strcmp(h, "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742") == 0, "x25519 shared secret");
    CHECK(memcmp(s1, s2, 32) == 0, "x25519 both sides agree");
}

static void test_keys(void) {
    const geck_key_info *t = geck_key_table();
    CHECK(strcmp(t[1].id, "W") == 0 && t[1].scan == 0x11, "key W scan code");
    CHECK(strcmp(t[7].id, "LEFT") == 0 && t[7].extended == 1 && t[7].scan == 0x4B, "key LEFT extended");
    CHECK(geck_keycode_by_id("SPACE") == 12, "lookup SPACE");
    CHECK(geck_keycode_by_id("NOPE") == 0, "lookup unknown");
    unsigned char m[GECK_ACTION_COUNT];
    geck_default_keymap(m);
    CHECK(strcmp(t[m[GECK_ACT_FORWARD]].id, "W") == 0, "default forward W");
    CHECK(strcmp(t[m[GECK_ACT_FIRE]].id, "SPACE") == 0, "default fire Space");
    CHECK(strcmp(t[m[GECK_ACT_TURRET_LEFT]].id, "Z") == 0, "default turret left Z");
    CHECK(strcmp(t[m[GECK_ACT_TURRET_RIGHT]].id, "X") == 0, "default turret right X");
    CHECK(strcmp(t[m[GECK_ACT_TURRET_CENTER]].id, "C") == 0, "default center C");
    CHECK(strcmp(t[m[GECK_ACT_SUPPLY5]].id, "5") == 0, "default supply5 5");
    CHECK(strcmp(t[m[GECK_ACT_CAM_UP]].id, "Q") == 0, "default cam up Q");
    CHECK(strcmp(t[m[GECK_ACT_STATS]].id, "TAB") == 0, "default stats Tab");
    geck_arrow_keymap(m);
    CHECK(strcmp(t[m[GECK_ACT_FORWARD]].id, "UP") == 0, "arrow layout forward Up");
}

static void test_motion(void) {
    geck_input_frame f;
    geck_input_frame_clear(&f);
    f.move_y = 1.0f;
    uint32_t k = geck_protanki_keys(&f);
    CHECK(k & GECK_KEY_FORWARD, "axis up -> forward");
    f.move_y = -1.0f; f.move_x = 1.0f;
    k = geck_protanki_keys(&f);
    CHECK((k & GECK_KEY_BACK) && (k & GECK_KEY_RIGHT) && !(k & GECK_KEY_FORWARD), "axis down-right");
    CHECK(geck_axis_to_s16(0.1f, 0.2f, 0) == 0, "deadzone zeroes");
    CHECK(geck_axis_to_s16(1.0f, 0.2f, 0) == 32767, "full axis");
    CHECK(geck_axis_to_s16(-1.0f, 0.2f, 1) == 32767, "inverted axis");
    float ax = 0, ay = 0; int dx = 0, dy = 0;
    for (int i = 0; i < 10; i++) geck_mouse_delta(0.3f, -0.25f, 1.0f, &ax, &ay, &dx, &dy), (void)dx, (void)dy;
    /* accumulated integer movement should be 3, -2 after 10 frames */
    geck_mouse_delta(0, 0, 1.0f, &ax, &ay, &dx, &dy);
    CHECK(dx == 0 && dy == 0, "mouse remainder kept");
    ax = 0; ay = 0;
    geck_mouse_delta(10.0f, -5.0f, 1.0f, &ax, &ay, &dx, &dy);
    CHECK(dx == 10 && dy == -5, "mouse delta basic");

    /* Second joystick (turret rotation) maps to TURRET action bits */
    geck_input_frame_clear(&f);
    f.look_x = 0.8f;
    k = geck_protanki_keys(&f);
    CHECK((k & GECK_KEY_TURRET_RIGHT) && !(k & GECK_KEY_TURRET_LEFT), "turret stick right -> TURRET_RIGHT");
    f.look_x = -0.8f;
    k = geck_protanki_keys(&f);
    CHECK((k & GECK_KEY_TURRET_LEFT) && !(k & GECK_KEY_TURRET_RIGHT), "turret stick left -> TURRET_LEFT");
    f.look_x = 0.1f;
    k = geck_protanki_keys(&f);
    CHECK((k & (GECK_KEY_TURRET_LEFT | GECK_KEY_TURRET_RIGHT)) == 0, "turret stick deadzone");
    f.look_x = 0.0f; f.keys = (uint32_t)(1u << 4);
    k = geck_protanki_keys(&f);
    CHECK((k & (1u << 4)) != 0, "explicit turret action bits preserved");

    /* Gamepad abstract bits -> XUSB (XInput) button mask */
    CHECK(geck_pad_buttons_to_xusb(GECK_PAD_A, 0) == 0x1000, "XUSB A");
    CHECK(geck_pad_buttons_to_xusb(GECK_PAD_B | GECK_PAD_Y, 0) == (0x2000 | 0x8000), "XUSB B|Y");
    CHECK(geck_pad_buttons_to_xusb(GECK_PAD_LB | GECK_PAD_RB, 0) == (0x0100 | 0x0200), "XUSB LB/RB");
    CHECK(geck_pad_buttons_to_xusb(GECK_PAD_BACK | GECK_PAD_START | GECK_PAD_L3 | GECK_PAD_R3, 0) ==
          (0x0020 | 0x0010 | 0x0040 | 0x0080), "XUSB back/start/L3/R3");
    CHECK(geck_pad_buttons_to_xusb(0, 1 | 2 | 4 | 8) == 0x000F, "XUSB dpad directions");
    CHECK(geck_pad_buttons_to_xusb(GECK_PAD_X, 4) == (0x4000 | 0x0004), "XUSB mixed");
}

static void test_protocol(void) {
    /* two "sides" derive mirrored keys and exchange frames */
    uint8_t shared[32], nc[16], ns[16];
    for (int i = 0; i < 32; i++) shared[i] = (uint8_t)(i * 7 + 1);
    for (int i = 0; i < 16; i++) { nc[i] = (uint8_t)(0x10 + i); ns[i] = (uint8_t)(0xA0 + i); }

    struct geck_keys cs, sr;
    geck_derive_keys(&cs, shared, "482913", nc, ns, 0);
    geck_derive_keys(&sr, shared, "482913", nc, ns, 1);

    uint8_t payload[GECK_INPUT_PAYLOAD_LEN];
    geck_encode_input_payload(payload, 0.5f, -1.0f, 0.25f, 0.0f, 12.0f, -3.0f, 0.0f, 1.0f,
                              GECK_KEY_FORWARD | GECK_KEY_FIRE, 1, 2);
    uint8_t frame[GECK_WIRE_MAX];
    size_t n = geck_frame_seal(&cs, GECK_MSG_INPUT, payload, sizeof(payload), frame, sizeof(frame));
    CHECK(n > 0, "seal input frame");

    uint8_t type = 0, out[GECK_MAX_FRAME];
    size_t out_len = 0;
    int used = geck_frame_open(&sr, frame, n, &type, out, &out_len);
    CHECK(used == (int)n, "open consumes frame");
    CHECK(type == GECK_MSG_INPUT, "frame type decoded");
    CHECK(out_len == GECK_INPUT_PAYLOAD_LEN, "payload len");

    float mx, my, lx, ly, mdx, mdy, tl, tr;
    uint32_t keys, mb, dpad;
    CHECK(geck_decode_input_payload(out, out_len, &mx, &my, &lx, &ly, &mdx, &mdy, &tl, &tr, &keys, &mb, &dpad), "decode input payload");
    CHECK(fabsf(mx - 0.5f) < 1e-6f && fabsf(my + 1.0f) < 1e-6f, "decode axes");
    CHECK(fabsf(mdx - 12.0f) < 1e-6f && fabsf(mdy + 3.0f) < 1e-6f, "decode mouse deltas");
    CHECK(keys == (GECK_KEY_FORWARD | GECK_KEY_FIRE) && mb == 1 && dpad == 2, "decode bits");

    /* Replay must fail (counter already advanced) */
    CHECK(geck_frame_open(&sr, frame, n, &type, out, &out_len) == -1, "replay rejected");

    /* Wrong pairing code => different keys => auth fails */
    struct geck_keys wrong;
    geck_derive_keys(&wrong, shared, "000000", nc, ns, 1);
    n = geck_frame_seal(&cs, GECK_MSG_MODE, (const uint8_t *)"\x01", 1, frame, sizeof(frame));
    CHECK(geck_frame_open(&wrong, frame, n, &type, out, &out_len) == -1, "wrong code cannot decrypt");

    /* Tamper frame */
    geck_derive_keys(&cs, shared, "482913", nc, ns, 0);
    geck_derive_keys(&sr, shared, "482913", nc, ns, 1);
    n = geck_frame_seal(&cs, GECK_MSG_MODE, (const uint8_t *)"\x02", 1, frame, sizeof(frame));
    frame[10] ^= 0x01;
    CHECK(geck_frame_open(&sr, frame, n, &type, out, &out_len) == -1, "tampered frame rejected");

    /* Large frame (near limit) - fresh session after the tamper test */
    geck_derive_keys(&cs, shared, "482913", nc, ns, 0);
    geck_derive_keys(&sr, shared, "482913", nc, ns, 1);
    uint8_t big[GECK_MAX_FRAME - 1];
    for (size_t i = 0; i < sizeof(big); i++) big[i] = (uint8_t)(i * 11);
    n = geck_frame_seal(&cs, GECK_MSG_STATUS, big, sizeof(big), frame, sizeof(frame));
    CHECK(n == 6 + GECK_MAX_FRAME + 16, "max frame size");
    CHECK(geck_frame_open(&sr, frame, n, &type, out, &out_len) == (int)n, "max frame consumed");
    CHECK(out_len == sizeof(big) && memcmp(out, big, sizeof(big)) == 0, "max frame payload intact");
}

int main(void) {
    test_crypto();
    test_x25519();
    test_keys();
    test_motion();
    test_protocol();
    printf("\n%d checks, %d failures\n", g_checks, g_fail);
    return g_fail ? 1 : 0;
}
