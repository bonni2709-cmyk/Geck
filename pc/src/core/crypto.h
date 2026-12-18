/*
 * Geck Remote - portable cryptography (ChaCha20, HChaCha20, Poly1305, RFC 8439 AEAD).
 * No external dependencies. Constant-time tag comparison.
 */
#ifndef GECK_CRYPTO_H
#define GECK_CRYPTO_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#define GECK_KEY_LEN   32
#define GECK_NONCE_LEN 12
#define GECK_TAG_LEN   16

/* Raw ChaCha20 block (RFC 8439 section 2.3). out must hold 64 bytes. */
void geck_chacha20_block(const uint8_t key[32], uint32_t counter,
                         const uint8_t nonce[12], uint8_t out[64]);

/* HChaCha20 (draft-irtf-cfrg-xchacha). out = 32 bytes. */
void geck_hchacha20(const uint8_t key[32], const uint8_t nonce[16], uint8_t out[32]);

/* XOR stream: counter starts at `counter`. in and out may alias. */
void geck_chacha20_xor(const uint8_t key[32], const uint8_t nonce[12], uint32_t counter,
                       const uint8_t *in, uint8_t *out, size_t len);

/* Poly1305 one-shot (RFC 8439 section 2.5). tag = 16 bytes. */
void geck_poly1305(const uint8_t key[32], const uint8_t *msg, size_t len, uint8_t tag[16]);

/*
 * AEAD_CHACHA20_POLY1305 (RFC 8439 section 2.8).
 * ct must hold pt_len bytes; tag holds 16 bytes. ct and pt may alias.
 * aad may be NULL when aad_len == 0.
 */
void geck_aead_seal(const uint8_t key[32], const uint8_t nonce[12],
                    const uint8_t *aad, size_t aad_len,
                    const uint8_t *pt, size_t pt_len,
                    uint8_t *ct, uint8_t tag[16]);

/* Returns 1 on success, 0 on authentication failure. */
int geck_aead_open(const uint8_t key[32], const uint8_t nonce[12],
                   const uint8_t *aad, size_t aad_len,
                   const uint8_t *ct, size_t ct_len,
                   const uint8_t tag[16], uint8_t *pt);

/* Constant-time comparison: 1 if equal. */
int geck_ct_equal(const uint8_t *a, const uint8_t *b, size_t len);

/* Best-effort secure zero (volatile). */
void geck_memzero(void *p, size_t len);

#ifdef __cplusplus
}
#endif

#endif
