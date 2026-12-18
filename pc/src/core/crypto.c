/* Geck Remote - portable ChaCha20 / HChaCha20 / Poly1305 / AEAD implementation. */
#include "crypto.h"
#include <string.h>

static uint32_t rotl32(uint32_t x, int n) { return (x << n) | (x >> (32 - n)); }

static uint32_t load32_le(const uint8_t *p) {
    return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}
static void store32_le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)v; p[1] = (uint8_t)(v >> 8); p[2] = (uint8_t)(v >> 16); p[3] = (uint8_t)(v >> 24);
}
static void store64_le(uint8_t *p, uint64_t v) {
    store32_le(p, (uint32_t)v);
    store32_le(p + 4, (uint32_t)(v >> 32));
}

#define QR(a, b, c, d)                    \
    do {                                  \
        a += b; d ^= a; d = rotl32(d, 16);\
        c += d; b ^= c; b = rotl32(b, 12);\
        a += b; d ^= a; d = rotl32(d, 8); \
        c += d; b ^= c; b = rotl32(b, 7); \
    } while (0)

static void chacha20_rounds(uint32_t s[16]) {
    for (int i = 0; i < 10; i++) {
        QR(s[0], s[4], s[8], s[12]);
        QR(s[1], s[5], s[9], s[13]);
        QR(s[2], s[6], s[10], s[14]);
        QR(s[3], s[7], s[11], s[15]);
        QR(s[0], s[5], s[10], s[15]);
        QR(s[1], s[6], s[11], s[12]);
        QR(s[2], s[7], s[8], s[13]);
        QR(s[3], s[4], s[9], s[14]);
    }
}

static void chacha20_init(uint32_t s[16], const uint8_t key[32], uint32_t counter, const uint8_t nonce[12]) {
    s[0] = 0x61707865u; s[1] = 0x3320646eu; s[2] = 0x79622d32u; s[3] = 0x6b206574u;
    for (int i = 0; i < 8; i++) s[4 + i] = load32_le(key + 4 * i);
    s[12] = counter;
    s[13] = load32_le(nonce + 0);
    s[14] = load32_le(nonce + 4);
    s[15] = load32_le(nonce + 8);
}

void geck_chacha20_block(const uint8_t key[32], uint32_t counter, const uint8_t nonce[12], uint8_t out[64]) {
    uint32_t s[16], w[16];
    chacha20_init(s, key, counter, nonce);
    memcpy(w, s, sizeof(w));
    chacha20_rounds(w);
    for (int i = 0; i < 16; i++) store32_le(out + 4 * i, w[i] + s[i]);
}

void geck_hchacha20(const uint8_t key[32], const uint8_t nonce[16], uint8_t out[32]) {
    uint32_t s[16];
    s[0] = 0x61707865u; s[1] = 0x3320646eu; s[2] = 0x79622d32u; s[3] = 0x6b206574u;
    for (int i = 0; i < 8; i++) s[4 + i] = load32_le(key + 4 * i);
    for (int i = 0; i < 4; i++) s[12 + i] = load32_le(nonce + 4 * i);
    chacha20_rounds(s);
    for (int i = 0; i < 4; i++) store32_le(out + 4 * i, s[i]);
    for (int i = 0; i < 4; i++) store32_le(out + 16 + 4 * i, s[12 + i]);
}

void geck_chacha20_xor(const uint8_t key[32], const uint8_t nonce[12], uint32_t counter,
                       const uint8_t *in, uint8_t *out, size_t len) {
    uint8_t block[64];
    size_t off = 0;
    while (off < len) {
        geck_chacha20_block(key, counter++, nonce, block);
        size_t n = len - off;
        if (n > 64) n = 64;
        for (size_t i = 0; i < n; i++) out[off + i] = (uint8_t)(in[off + i] ^ block[i]);
        off += n;
    }
    geck_memzero(block, sizeof(block));
}

/* ---------------- Poly1305 (radix 2^26, 32-bit limbs), streaming ---------------- */

typedef struct {
    uint32_t r0, r1, r2, r3, r4;
    uint32_t s1, s2, s3, s4;
    uint32_t h0, h1, h2, h3, h4;
    uint8_t pad[16];
    uint8_t buf[16];
    size_t buf_len;
} poly1305_ctx;

static void poly1305_init(poly1305_ctx *c, const uint8_t key[32]) {
    c->r0 = (load32_le(key + 0)) & 0x3ffffffu;
    c->r1 = (load32_le(key + 3) >> 2) & 0x3ffff03u;
    c->r2 = (load32_le(key + 6) >> 4) & 0x3ffc0ffu;
    c->r3 = (load32_le(key + 9) >> 6) & 0x3f03fffu;
    c->r4 = (load32_le(key + 12) >> 8) & 0x00fffffu;
    c->s1 = c->r1 * 5; c->s2 = c->r2 * 5; c->s3 = c->r3 * 5; c->s4 = c->r4 * 5;
    c->h0 = c->h1 = c->h2 = c->h3 = c->h4 = 0;
    memcpy(c->pad, key + 16, 16);
    c->buf_len = 0;
}

static void poly1305_block(poly1305_ctx *c, const uint8_t m[16], int full) {
    uint32_t hibit = full ? (1u << 24) : 0u;
    uint32_t h0 = c->h0 + ((load32_le(m + 0)) & 0x3ffffffu);
    uint32_t h1 = c->h1 + ((load32_le(m + 3) >> 2) & 0x3ffffffu);
    uint32_t h2 = c->h2 + ((load32_le(m + 6) >> 4) & 0x3ffffffu);
    uint32_t h3 = c->h3 + ((load32_le(m + 9) >> 6) & 0x3ffffffu);
    uint32_t h4 = c->h4 + ((load32_le(m + 12) >> 8) | hibit);

    uint64_t d0 = (uint64_t)h0 * c->r0 + (uint64_t)h1 * c->s4 + (uint64_t)h2 * c->s3 + (uint64_t)h3 * c->s2 + (uint64_t)h4 * c->s1;
    uint64_t d1 = (uint64_t)h0 * c->r1 + (uint64_t)h1 * c->r0 + (uint64_t)h2 * c->s4 + (uint64_t)h3 * c->s3 + (uint64_t)h4 * c->s2;
    uint64_t d2 = (uint64_t)h0 * c->r2 + (uint64_t)h1 * c->r1 + (uint64_t)h2 * c->r0 + (uint64_t)h3 * c->s4 + (uint64_t)h4 * c->s3;
    uint64_t d3 = (uint64_t)h0 * c->r3 + (uint64_t)h1 * c->r2 + (uint64_t)h2 * c->r1 + (uint64_t)h3 * c->r0 + (uint64_t)h4 * c->s4;
    uint64_t d4 = (uint64_t)h0 * c->r4 + (uint64_t)h1 * c->r3 + (uint64_t)h2 * c->r2 + (uint64_t)h3 * c->r1 + (uint64_t)h4 * c->r0;

    uint32_t cc = (uint32_t)(d0 >> 26); h0 = (uint32_t)d0 & 0x3ffffffu;
    d1 += cc; cc = (uint32_t)(d1 >> 26); h1 = (uint32_t)d1 & 0x3ffffffu;
    d2 += cc; cc = (uint32_t)(d2 >> 26); h2 = (uint32_t)d2 & 0x3ffffffu;
    d3 += cc; cc = (uint32_t)(d3 >> 26); h3 = (uint32_t)d3 & 0x3ffffffu;
    d4 += cc; cc = (uint32_t)(d4 >> 26); h4 = (uint32_t)d4 & 0x3ffffffu;
    h0 += cc * 5; cc = h0 >> 26; h0 &= 0x3ffffffu;
    h1 += cc;

    c->h0 = h0; c->h1 = h1; c->h2 = h2; c->h3 = h3; c->h4 = h4;
}

static void poly1305_update(poly1305_ctx *c, const uint8_t *m, size_t len) {
    if (c->buf_len > 0) {
        size_t take = 16 - c->buf_len;
        if (take > len) take = len;
        memcpy(c->buf + c->buf_len, m, take);
        c->buf_len += take;
        m += take; len -= take;
        if (c->buf_len == 16) {
            poly1305_block(c, c->buf, 1);
            c->buf_len = 0;
        }
    }
    while (len >= 16) {
        poly1305_block(c, m, 1);
        m += 16; len -= 16;
    }
    if (len > 0) {
        memcpy(c->buf, m, len);
        c->buf_len = len;
    }
}

static void poly1305_final(poly1305_ctx *c, uint8_t tag[16]) {
    if (c->buf_len > 0) {
        uint8_t tmp[16];
        memset(tmp, 0, sizeof(tmp));
        memcpy(tmp, c->buf, c->buf_len);
        tmp[c->buf_len] = 1;
        poly1305_block(c, tmp, 0);
        c->buf_len = 0;
    }
    uint32_t h0 = c->h0, h1 = c->h1, h2 = c->h2, h3 = c->h3, h4 = c->h4, cc;

    cc = h1 >> 26; h1 &= 0x3ffffffu;
    h2 += cc; cc = h2 >> 26; h2 &= 0x3ffffffu;
    h3 += cc; cc = h3 >> 26; h3 &= 0x3ffffffu;
    h4 += cc; cc = h4 >> 26; h4 &= 0x3ffffffu;
    h0 += cc * 5; cc = h0 >> 26; h0 &= 0x3ffffffu;
    h1 += cc;

    uint32_t g0 = h0 + 5; cc = g0 >> 26; g0 &= 0x3ffffffu;
    uint32_t g1 = h1 + cc; cc = g1 >> 26; g1 &= 0x3ffffffu;
    uint32_t g2 = h2 + cc; cc = g2 >> 26; g2 &= 0x3ffffffu;
    uint32_t g3 = h3 + cc; cc = g3 >> 26; g3 &= 0x3ffffffu;
    uint32_t g4 = h4 + cc - (1u << 26);

    uint32_t mask = (g4 >> 31) - 1;
    g0 &= mask; g1 &= mask; g2 &= mask; g3 &= mask; g4 &= mask;
    mask = ~mask;
    h0 = (h0 & mask) | g0;
    h1 = (h1 & mask) | g1;
    h2 = (h2 & mask) | g2;
    h3 = (h3 & mask) | g3;
    h4 = (h4 & mask) | g4;

    uint32_t f0 = ((h0) | (h1 << 26)) & 0xffffffffu;
    uint32_t f1 = ((h1 >> 6) | (h2 << 20)) & 0xffffffffu;
    uint32_t f2 = ((h2 >> 12) | (h3 << 14)) & 0xffffffffu;
    uint32_t f3 = ((h3 >> 18) | (h4 << 8)) & 0xffffffffu;

    uint64_t acc = (uint64_t)f0 + load32_le(c->pad + 0);
    f0 = (uint32_t)acc;
    acc = (uint64_t)f1 + load32_le(c->pad + 4) + (acc >> 32);
    f1 = (uint32_t)acc;
    acc = (uint64_t)f2 + load32_le(c->pad + 8) + (acc >> 32);
    f2 = (uint32_t)acc;
    acc = (uint64_t)f3 + load32_le(c->pad + 12) + (acc >> 32);
    f3 = (uint32_t)acc;

    store32_le(tag + 0, f0);
    store32_le(tag + 4, f1);
    store32_le(tag + 8, f2);
    store32_le(tag + 12, f3);
}

void geck_poly1305(const uint8_t key[32], const uint8_t *msg, size_t len, uint8_t tag[16]) {
    poly1305_ctx c;
    poly1305_init(&c, key);
    poly1305_update(&c, msg, len);
    poly1305_final(&c, tag);
    geck_memzero(&c, sizeof(c));
}

/* ---------------- AEAD ---------------- */

static void aead_tag(const uint8_t key[32], const uint8_t nonce[12],
                     const uint8_t *aad, size_t aad_len,
                     const uint8_t *ct, size_t ct_len, uint8_t tag[16]) {
    uint8_t poly_key[64];
    static const uint8_t zeros[16] = {0};
    geck_chacha20_block(key, 0, nonce, poly_key);
    poly1305_ctx c;
    poly1305_init(&c, poly_key);
    if (aad_len) {
        poly1305_update(&c, aad, aad_len);
        size_t pad = (16 - (aad_len % 16)) % 16;
        if (pad) poly1305_update(&c, zeros, pad);
    }
    if (ct_len) {
        poly1305_update(&c, ct, ct_len);
        size_t pad = (16 - (ct_len % 16)) % 16;
        if (pad) poly1305_update(&c, zeros, pad);
    }
    uint8_t lens[16];
    store64_le(lens, (uint64_t)aad_len);
    store64_le(lens + 8, (uint64_t)ct_len);
    poly1305_update(&c, lens, 16);
    poly1305_final(&c, tag);
    geck_memzero(&c, sizeof(c));
    geck_memzero(poly_key, sizeof(poly_key));
}

void geck_aead_seal(const uint8_t key[32], const uint8_t nonce[12],
                    const uint8_t *aad, size_t aad_len,
                    const uint8_t *pt, size_t pt_len,
                    uint8_t *ct, uint8_t tag[16]) {
    geck_chacha20_xor(key, nonce, 1, pt, ct, pt_len);
    aead_tag(key, nonce, aad, aad_len, ct, pt_len, tag);
}

int geck_aead_open(const uint8_t key[32], const uint8_t nonce[12],
                   const uint8_t *aad, size_t aad_len,
                   const uint8_t *ct, size_t ct_len,
                   const uint8_t tag[16], uint8_t *pt) {
    uint8_t expected[16];
    aead_tag(key, nonce, aad, aad_len, ct, ct_len, expected);
    int ok = geck_ct_equal(expected, tag, 16);
    geck_memzero(expected, sizeof(expected));
    if (!ok) return 0;
    geck_chacha20_xor(key, nonce, 1, ct, pt, ct_len);
    return 1;
}

int geck_ct_equal(const uint8_t *a, const uint8_t *b, size_t len) {
    volatile uint8_t d = 0;
    for (size_t i = 0; i < len; i++) d |= (uint8_t)(a[i] ^ b[i]);
    return d == 0;
}

void geck_memzero(void *p, size_t len) {
    volatile uint8_t *v = (volatile uint8_t *)p;
    while (len--) *v++ = 0;
}
