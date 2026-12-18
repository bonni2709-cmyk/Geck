/*
 * Geck Remote - X25519 (Curve25519 ECDH), portable C implementation.
 * Based on the well-known public domain TweetNaCl reference algorithm
 * (Bernstein et al.) re-expressed with clear names.
 */
#ifndef GECK_X25519_H
#define GECK_X25519_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Computes scalar * point on Curve25519. out and point may alias. */
void geck_x25519(uint8_t out[32], const uint8_t scalar[32], const uint8_t point[32]);

/* out = scalar * basepoint (9). */
void geck_x25519_public(uint8_t out[32], const uint8_t scalar[32]);

/* Returns 1 if all 32 bytes are zero (low-order point check), else 0. */
int geck_x25519_is_zero(const uint8_t v[32]);

#ifdef __cplusplus
}
#endif

#endif
