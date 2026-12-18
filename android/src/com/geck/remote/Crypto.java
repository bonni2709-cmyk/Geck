package com.geck.remote;

/**
 * Geck Remote - portable cryptography (ChaCha20, HChaCha20, Poly1305, RFC 8439 AEAD).
 * Mirrors pc/src/core/crypto.c exactly (verified with cross-tests).
 */
public final class Crypto {
    public static final int KEY_LEN = 32;
    public static final int NONCE_LEN = 12;
    public static final int TAG_LEN = 16;

    private Crypto() {}

    private static int rotl(int x, int n) { return (x << n) | (x >>> (32 - n)); }

    private static void qr(int[] s, int a, int b, int c, int d) {
        s[a] += s[b]; s[d] ^= s[a]; s[d] = rotl(s[d], 16);
        s[c] += s[d]; s[b] ^= s[c]; s[b] = rotl(s[b], 12);
        s[a] += s[b]; s[d] ^= s[a]; s[d] = rotl(s[d], 8);
        s[c] += s[d]; s[b] ^= s[c]; s[b] = rotl(s[b], 7);
    }

    private static void rounds(int[] s) {
        for (int i = 0; i < 10; i++) {
            qr(s, 0, 4, 8, 12); qr(s, 1, 5, 9, 13); qr(s, 2, 6, 10, 14); qr(s, 3, 7, 11, 15);
            qr(s, 0, 5, 10, 15); qr(s, 1, 6, 11, 12); qr(s, 2, 7, 8, 13); qr(s, 3, 4, 9, 14);
        }
    }

    private static int ld32(byte[] p, int o) {
        return (p[o] & 0xff) | ((p[o + 1] & 0xff) << 8) | ((p[o + 2] & 0xff) << 16) | ((p[o + 3] & 0xff) << 24);
    }

    public static void st32le(byte[] p, int o, int v) { st32(p, o, v); }

    private static void st32(byte[] p, int o, int v) {
        p[o] = (byte) v; p[o + 1] = (byte) (v >> 8); p[o + 2] = (byte) (v >> 16); p[o + 3] = (byte) (v >> 24);
    }

    public static void chacha20Block(byte[] key, int counter, byte[] nonce, byte[] out, int outOff) {
        int[] s = new int[16];
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574;
        for (int i = 0; i < 8; i++) s[4 + i] = ld32(key, 4 * i);
        s[12] = counter;
        s[13] = ld32(nonce, 0); s[14] = ld32(nonce, 4); s[15] = ld32(nonce, 8);
        int[] w = s.clone();
        rounds(w);
        for (int i = 0; i < 16; i++) st32(out, outOff + 4 * i, w[i] + s[i]);
    }

    public static void hchacha20(byte[] key, byte[] nonce16, byte[] out, int outOff) {
        int[] s = new int[16];
        s[0] = 0x61707865; s[1] = 0x3320646e; s[2] = 0x79622d32; s[3] = 0x6b206574;
        for (int i = 0; i < 8; i++) s[4 + i] = ld32(key, 4 * i);
        for (int i = 0; i < 4; i++) s[12 + i] = ld32(nonce16, 4 * i);
        rounds(s);
        for (int i = 0; i < 4; i++) st32(out, outOff + 4 * i, s[i]);
        for (int i = 0; i < 4; i++) st32(out, outOff + 16 + 4 * i, s[12 + i]);
    }

    public static void chacha20Xor(byte[] key, byte[] nonce, int counter, byte[] in, int inOff, byte[] out, int outOff, int len) {
        byte[] block = new byte[64];
        int off = 0;
        while (off < len) {
            chacha20Block(key, counter++, nonce, block, 0);
            int n = Math.min(64, len - off);
            for (int i = 0; i < n; i++) out[outOff + off + i] = (byte) (in[inOff + off + i] ^ block[i]);
            off += n;
        }
        zero(block);
    }

    // ---------------- Poly1305 (radix 2^26, streaming) ----------------

    private static final class Poly {
        long r0, r1, r2, r3, r4, s1, s2, s3, s4;
        long h0, h1, h2, h3, h4;
        final byte[] pad = new byte[16];
        final byte[] buf = new byte[16];
        int bufLen;

        Poly(byte[] key) {
            r0 = ld32(key, 0) & 0x3ffffffL;
            r1 = (ld32(key, 3) >>> 2) & 0x3ffff03L;
            r2 = (ld32(key, 6) >>> 4) & 0x3ffc0ffL;
            r3 = (ld32(key, 9) >>> 6) & 0x3f03fffL;
            r4 = (ld32(key, 12) >>> 8) & 0x00fffffL;
            s1 = r1 * 5; s2 = r2 * 5; s3 = r3 * 5; s4 = r4 * 5;
            System.arraycopy(key, 16, pad, 0, 16);
        }

        void block(byte[] m, int off, boolean full) {
            long hibit = full ? (1L << 24) : 0;
            long h0 = this.h0 + (ld32(m, off) & 0x3ffffffL);
            long h1 = this.h1 + ((ld32(m, off + 3) >>> 2) & 0x3ffffffL);
            long h2 = this.h2 + ((ld32(m, off + 6) >>> 4) & 0x3ffffffL);
            long h3 = this.h3 + ((ld32(m, off + 9) >>> 6) & 0x3ffffffL);
            long h4 = this.h4 + (((ld32(m, off + 12) & 0xffffffffL) >>> 8) | hibit);

            long d0 = h0 * r0 + h1 * s4 + h2 * s3 + h3 * s2 + h4 * s1;
            long d1 = h0 * r1 + h1 * r0 + h2 * s4 + h3 * s3 + h4 * s2;
            long d2 = h0 * r2 + h1 * r1 + h2 * r0 + h3 * s4 + h4 * s3;
            long d3 = h0 * r3 + h1 * r2 + h2 * r1 + h3 * r0 + h4 * s4;
            long d4 = h0 * r4 + h1 * r3 + h2 * r2 + h3 * r1 + h4 * r0;

            long c = d0 >>> 26; h0 = d0 & 0x3ffffffL;
            d1 += c; c = d1 >>> 26; h1 = d1 & 0x3ffffffL;
            d2 += c; c = d2 >>> 26; h2 = d2 & 0x3ffffffL;
            d3 += c; c = d3 >>> 26; h3 = d3 & 0x3ffffffL;
            d4 += c; c = d4 >>> 26; h4 = d4 & 0x3ffffffL;
            h0 += c * 5; c = h0 >>> 26; h0 &= 0x3ffffffL;
            h1 += c;

            this.h0 = h0; this.h1 = h1; this.h2 = h2; this.h3 = h3; this.h4 = h4;
        }

        void update(byte[] m, int off, int len) {
            if (bufLen > 0) {
                int take = Math.min(16 - bufLen, len);
                System.arraycopy(m, off, buf, bufLen, take);
                bufLen += take; off += take; len -= take;
                if (bufLen == 16) { block(buf, 0, true); bufLen = 0; }
            }
            while (len >= 16) { block(m, off, true); off += 16; len -= 16; }
            if (len > 0) { System.arraycopy(m, off, buf, 0, len); bufLen = len; }
        }

        void updateZeros(int n) {
            byte[] z = new byte[n];
            update(z, 0, n);
        }

        void updateLens(long aadLen, long ctLen) {
            byte[] l = new byte[16];
            for (int i = 0; i < 8; i++) l[i] = (byte) (aadLen >>> (8 * i));
            for (int i = 0; i < 8; i++) l[8 + i] = (byte) (ctLen >>> (8 * i));
            update(l, 0, 16);
        }

        void finalTag(byte[] tag, int off) {
            if (bufLen > 0) {
                byte[] tmp = new byte[16];
                System.arraycopy(buf, 0, tmp, 0, bufLen);
                tmp[bufLen] = 1;
                block(tmp, 0, false);
                bufLen = 0;
            }
            long h0 = this.h0, h1 = this.h1, h2 = this.h2, h3 = this.h3, h4 = this.h4, c;
            c = h1 >>> 26; h1 &= 0x3ffffffL;
            h2 += c; c = h2 >>> 26; h2 &= 0x3ffffffL;
            h3 += c; c = h3 >>> 26; h3 &= 0x3ffffffL;
            h4 += c; c = h4 >>> 26; h4 &= 0x3ffffffL;
            h0 += c * 5; c = h0 >>> 26; h0 &= 0x3ffffffL;
            h1 += c;

            long g0 = h0 + 5; c = g0 >>> 26; g0 &= 0x3ffffffL;
            long g1 = h1 + c; c = g1 >>> 26; g1 &= 0x3ffffffL;
            long g2 = h2 + c; c = g2 >>> 26; g2 &= 0x3ffffffL;
            long g3 = h3 + c; c = g3 >>> 26; g3 &= 0x3ffffffL;
            long g4 = h4 + c - (1L << 26);

            long mask = ~(g4 >> 63); // all ones if g4 did not underflow, 0 if it did
            g0 &= mask; g1 &= mask; g2 &= mask; g3 &= mask; g4 &= mask;
            mask = ~mask;
            h0 = (h0 & mask) | g0;
            h1 = (h1 & mask) | g1;
            h2 = (h2 & mask) | g2;
            h3 = (h3 & mask) | g3;
            h4 = (h4 & mask) | g4;

            long f0 = (h0 | (h1 << 26)) & 0xffffffffL;
            long f1 = ((h1 >>> 6) | (h2 << 20)) & 0xffffffffL;
            long f2 = ((h2 >>> 12) | (h3 << 14)) & 0xffffffffL;
            long f3 = ((h3 >>> 18) | (h4 << 8)) & 0xffffffffL;

            long acc = f0 + (ld32(pad, 0) & 0xffffffffL); f0 = acc & 0xffffffffL;
            acc = f1 + (ld32(pad, 4) & 0xffffffffL) + (acc >>> 32); f1 = acc & 0xffffffffL;
            acc = f2 + (ld32(pad, 8) & 0xffffffffL) + (acc >>> 32); f2 = acc & 0xffffffffL;
            acc = f3 + (ld32(pad, 12) & 0xffffffffL) + (acc >>> 32); f3 = acc & 0xffffffffL;

            st32(tag, off, (int) f0);
            st32(tag, off + 4, (int) f1);
            st32(tag, off + 8, (int) f2);
            st32(tag, off + 12, (int) f3);
        }
    }

    public static void poly1305(byte[] key, byte[] msg, int off, int len, byte[] tag, int tagOff) {
        Poly p = new Poly(key);
        p.update(msg, off, len);
        p.finalTag(tag, tagOff);
    }

    private static void aeadTag(byte[] key, byte[] nonce, byte[] aad, int aadOff, int aadLen,
                                byte[] ct, int ctOff, int ctLen, byte[] tag, int tagOff) {
        byte[] pk = new byte[64];
        chacha20Block(key, 0, nonce, pk, 0);
        Poly p = new Poly(pk);
        if (aadLen > 0) {
            p.update(aad, aadOff, aadLen);
            int pad = (16 - (aadLen % 16)) % 16;
            if (pad > 0) p.updateZeros(pad);
        }
        if (ctLen > 0) {
            p.update(ct, ctOff, ctLen);
            int pad = (16 - (ctLen % 16)) % 16;
            if (pad > 0) p.updateZeros(pad);
        }
        p.updateLens(aadLen, ctLen);
        p.finalTag(tag, tagOff);
        zero(pk);
    }

    public static void aeadSeal(byte[] key, byte[] nonce, byte[] aad, int aadOff, int aadLen,
                                byte[] pt, int ptOff, int ptLen, byte[] ct, int ctOff, byte[] tag, int tagOff) {
        chacha20Xor(key, nonce, 1, pt, ptOff, ct, ctOff, ptLen);
        aeadTag(key, nonce, aad, aadOff, aadLen, ct, ctOff, ptLen, tag, tagOff);
    }

    public static boolean aeadOpen(byte[] key, byte[] nonce, byte[] aad, int aadOff, int aadLen,
                                   byte[] ct, int ctOff, int ctLen, byte[] tag, int tagOff,
                                   byte[] pt, int ptOff) {
        byte[] expected = new byte[16];
        aeadTag(key, nonce, aad, aadOff, aadLen, ct, ctOff, ctLen, expected, 0);
        boolean ok = ctEqual(expected, 0, tag, tagOff, 16);
        zero(expected);
        if (!ok) return false;
        chacha20Xor(key, nonce, 1, ct, ctOff, pt, ptOff, ctLen);
        return true;
    }

    public static boolean ctEqual(byte[] a, int aOff, byte[] b, int bOff, int len) {
        int d = 0;
        for (int i = 0; i < len; i++) d |= (a[aOff + i] ^ b[bOff + i]);
        return d == 0;
    }

    public static void zero(byte[] b) {
        if (b == null) return;
        for (int i = 0; i < b.length; i++) b[i] = 0;
    }

    public static byte[] hexEncode(byte[] in) {
        char[] h = "0123456789abcdef".toCharArray();
        char[] out = new char[in.length * 2];
        for (int i = 0; i < in.length; i++) {
            out[2 * i] = h[(in[i] >> 4) & 15];
            out[2 * i + 1] = h[in[i] & 15];
        }
        return new String(out).getBytes();
    }

    public static byte[] hexDecode(String hex) {
        int n = hex.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) {
            int a = Character.digit(hex.charAt(2 * i), 16);
            int b = Character.digit(hex.charAt(2 * i + 1), 16);
            if (a < 0 || b < 0) return null;
            out[i] = (byte) ((a << 4) | b);
        }
        return out;
    }
}
