package com.geck.remote;

/** X25519 (Curve25519 ECDH) - port of the TweetNaCl-derived reference logic. */
public final class X25519 {
    private X25519() {}

    private static final long[] C121665 = new long[16];

    static {
        C121665[0] = 0xDB41;
        C121665[1] = 1;
    }

    private static void car25519(long[] o) {
        for (int i = 0; i < 16; i++) {
            o[i] += (1L << 16);
            long c = o[i] >> 16;
            o[(i + 1) * (i < 15 ? 1 : 0)] += c - 1 + 37 * (c - 1) * (i == 15 ? 1 : 0);
            o[i] -= c << 16;
        }
    }

    private static void sel25519(long[] p, long[] q, int b) {
        long c = ~(b - 1);
        for (int i = 0; i < 16; i++) {
            long t = c & (p[i] ^ q[i]);
            p[i] ^= t;
            q[i] ^= t;
        }
    }

    private static void pack25519(byte[] o, long[] n) {
        long[] m = new long[16];
        long[] t = n.clone();
        int b;
        car25519(t);
        car25519(t);
        car25519(t);
        for (int j = 0; j < 2; j++) {
            m[0] = t[0] - 0xffed;
            for (int i = 1; i < 15; i++) {
                m[i] = t[i] - 0xffff - ((m[i - 1] >> 16) & 1);
                m[i - 1] &= 0xffff;
            }
            m[15] = t[15] - 0x7fff - ((m[14] >> 16) & 1);
            b = (int) ((m[15] >> 16) & 1);
            m[14] &= 0xffff;
            sel25519(t, m, 1 - b);
        }
        for (int i = 0; i < 16; i++) {
            o[2 * i] = (byte) (t[i] & 0xff);
            o[2 * i + 1] = (byte) ((t[i] >> 8) & 0xff);
        }
    }

    private static void unpack25519(long[] o, byte[] n) {
        for (int i = 0; i < 16; i++) o[i] = (n[2 * i] & 0xff) + (((long) (n[2 * i + 1] & 0xff)) << 8);
        o[15] &= 0x7fff;
    }

    private static void A(long[] o, long[] a, long[] b) { for (int i = 0; i < 16; i++) o[i] = a[i] + b[i]; }
    private static void Z(long[] o, long[] a, long[] b) { for (int i = 0; i < 16; i++) o[i] = a[i] - b[i]; }

    private static void M(long[] o, long[] a, long[] b) {
        long[] t = new long[31];
        for (int i = 0; i < 16; i++)
            for (int j = 0; j < 16; j++)
                t[i + j] += a[i] * b[j];
        for (int i = 0; i < 15; i++) t[i] += 38 * t[i + 16];
        for (int i = 0; i < 16; i++) o[i] = t[i];
        car25519(o);
        car25519(o);
    }

    private static void S(long[] o, long[] a) { M(o, a, a); }

    private static void inv25519(long[] o, long[] i) {
        long[] c = i.clone();
        for (int a = 253; a >= 0; a--) {
            S(c, c);
            if (a != 2 && a != 4) M(c, c, i);
        }
        System.arraycopy(c, 0, o, 0, 16);
    }

    public static void scalarMult(byte[] out, int outOff, byte[] scalar, int scalarOff, byte[] point, int pointOff) {
        byte[] z = new byte[32];
        System.arraycopy(scalar, scalarOff, z, 0, 31);
        z[31] = (byte) ((scalar[scalarOff + 31] & 127) | 64);
        z[0] &= (byte) 248;

        byte[] pt = new byte[32];
        System.arraycopy(point, pointOff, pt, 0, 32);
        long[] x = new long[16];
        unpack25519(x, pt);
        long[] a = new long[16], b = x.clone(), c = new long[16], d = new long[16];
        long[] e = new long[16], f = new long[16];
        a[0] = 1; d[0] = 1;

        for (int i = 254; i >= 0; i--) {
            int r = (z[i >> 3] >> (i & 7)) & 1;
            sel25519(a, b, r);
            sel25519(c, d, r);
            A(e, a, c);
            Z(a, a, c);
            A(c, b, d);
            Z(b, b, d);
            S(d, e);
            S(f, a);
            M(a, c, a);
            M(c, b, e);
            A(e, a, c);
            Z(a, a, c);
            S(b, a);
            Z(c, d, f);
            M(a, c, C121665);
            A(a, a, d);
            M(c, c, a);
            M(a, d, f);
            M(d, b, x);
            S(b, e);
            sel25519(a, b, r);
            sel25519(c, d, r);
        }
        inv25519(c, c);
        M(a, a, c);
        pack25519(out, a);
        java.util.Arrays.fill(z, (byte) 0);
        java.util.Arrays.fill(pt, (byte) 0);
    }

    public static byte[] publicKey(byte[] scalar) {
        byte[] base = new byte[32];
        base[0] = 9;
        byte[] out = new byte[32];
        scalarMult(out, 0, scalar, 0, base, 0);
        return out;
    }

    public static void publicKey(byte[] scalar, byte[] out) {
        byte[] base = new byte[32];
        base[0] = 9;
        scalarMult(out, 0, scalar, 0, base, 0);
    }

    public static boolean isZero(byte[] v) {
        int d = 0;
        for (int i = 0; i < 32; i++) d |= v[i];
        return d == 0;
    }
}
