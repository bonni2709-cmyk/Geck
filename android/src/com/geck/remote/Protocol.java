package com.geck.remote;

import java.util.Arrays;

/**
 * Geck Remote - wire protocol constants and frame helpers.
 * MUST stay in sync with pc/src/core/proto.h / proto.c.
 */
public final class Protocol {
    private Protocol() {}

    public static final int VERSION = 1;
    public static final int DEFAULT_PORT = 47891;
    public static final int MAX_FRAME = 1000;
    public static final int PAIRING_CODE_LEN = 8;
    public static final int MAX_NAME = 40;

    public static final int MSG_INPUT = 0x01;
    public static final int MSG_MODE = 0x02;
    public static final int MSG_PING = 0x03;
    public static final int MSG_PONG = 0x04;
    public static final int MSG_BYE = 0x05;
    public static final int MSG_SETTINGS = 0x06;
    public static final int MSG_STATUS = 0x07;
    public static final int MSG_KEYMAP = 0x08;

    public static final int MODE_PROTANKI = 0;
    public static final int MODE_MOUSE = 1;
    public static final int MODE_GAMEPAD = 2;

    public static final int PAD_A = 1 << 0;
    public static final int PAD_B = 1 << 1;
    public static final int PAD_X = 1 << 2;
    public static final int PAD_Y = 1 << 3;
    public static final int PAD_LB = 1 << 4;
    public static final int PAD_RB = 1 << 5;
    public static final int PAD_BACK = 1 << 6;
    public static final int PAD_START = 1 << 7;
    public static final int PAD_L3 = 1 << 8;
    public static final int PAD_R3 = 1 << 9;

    public static final int DPAD_UP = 1;
    public static final int DPAD_DOWN = 2;
    public static final int DPAD_LEFT = 4;
    public static final int DPAD_RIGHT = 8;

    public static final int MOUSE_BTN_LEFT = 1;
    public static final int MOUSE_BTN_RIGHT = 2;
    public static final int MOUSE_WHEEL_UP = 1 << 0;
    public static final int MOUSE_WHEEL_DOWN = 1 << 1;

    public static final int INPUT_PAYLOAD_LEN = 44;

    /* Failure reasons (mirror geck_fail_reason). */
    public static final int FAIL_NONE = 0;
    public static final int FAIL_BAD_PROTO = 1;
    public static final int FAIL_BAD_CODE = 2;
    public static final int FAIL_BAD_KEY = 3;
    public static final int FAIL_SERVER_AUTH = 4;
    public static final int FAIL_BAD_FRAME = 5;
    public static final int FAIL_TIMEOUT = 6;
    public static final int FAIL_PEER_CLOSED = 7;
    public static final int FAIL_BUSY = 8;

    public static int ld32(byte[] p, int o) {
        return (p[o] & 0xff) | ((p[o + 1] & 0xff) << 8) | ((p[o + 2] & 0xff) << 16) | ((p[o + 3] & 0xff) << 24);
    }

    public static void st32(byte[] p, int o, int v) {
        p[o] = (byte) v; p[o + 1] = (byte) (v >> 8); p[o + 2] = (byte) (v >> 16); p[o + 3] = (byte) (v >> 24);
    }

    public static int ld32be(byte[] p, int o) {
        return ((p[o] & 0xff) << 24) | ((p[o + 1] & 0xff) << 16) | ((p[o + 2] & 0xff) << 8) | (p[o + 3] & 0xff);
    }

    public static float ldf32(byte[] p, int o) {
        return Float.intBitsToFloat(ld32(p, o));
    }

    public static void stf32(byte[] p, int o, float v) {
        st32(p, o, Float.floatToIntBits(v));
    }

    /** Session keys: 32-byte key + 8-byte nonce prefix each direction. */
    public static final class Keys {
        public final byte[] txKey = new byte[32];
        public final byte[] rxKey = new byte[32];
        public final byte[] txNoncePrefix = new byte[8];
        public final byte[] rxNoncePrefix = new byte[8];
        public int txCounter;
        public int rxCounter;
    }

    /** Derive 40 bytes: ChaCha20(blockKey, nonce=fold(label,code,nc,ns)). */
    private static void expandNamed(byte[] shared, String code, byte[] nc, byte[] ns, String label, byte[] out, int outLen) {
        byte[] mix = new byte[16];
        for (int i = 0; i < 16; i++) mix[i] = (byte) (nc[i] ^ ns[i]);
        byte[] bk = new byte[32];
        Crypto.hchacha20(shared, mix, bk, 0);

        int h1 = (int) 2166136261L;
        int h2 = 0x811c9dc5;
        for (int i = 0; i < label.length(); i++) { h1 ^= (label.charAt(i) & 0xff); h1 *= 16777619; }
        int codeLen = Math.min(PAIRING_CODE_LEN, code.length());
        for (int i = 0; i < codeLen; i++) {
            int ch = code.charAt(i) & 0xff;
            h1 ^= ch; h1 *= 16777619;
            h2 ^= ch; h2 *= 16777619;
        }
        for (int i = 0; i < 16; i++) {
            h1 ^= (nc[i] & 0xff); h1 *= 16777619;
            h2 ^= (ns[i] & 0xff); h2 *= 16777619;
        }
        byte[] nonce = new byte[12];
        Crypto.st32le(nonce, 0, h1);
        Crypto.st32le(nonce, 4, h2);
        int h3 = 0;
        for (int i = 0; i < label.length(); i++) h3 = h3 * 131 + (label.charAt(i) & 0xff);
        for (int i = 0; i < 16; i++) h3 = h3 * 131 + (nc[i] & 0xff) * 3 + (ns[i] & 0xff) * 5;
        Crypto.st32le(nonce, 8, h3);

        int done = 0, counter = 0;
        byte[] block = new byte[64];
        while (done < outLen) {
            Crypto.chacha20Block(bk, counter++, nonce, block, 0);
            int n = Math.min(64, outLen - done);
            System.arraycopy(block, 0, out, done, n);
            done += n;
        }
        Crypto.zero(bk);
        Crypto.zero(block);
    }

    private static void authTag(byte[] shared, String code, byte[] nc, byte[] ns, String label, String msg, byte[] tag, int tagOff) {
        byte[] key = new byte[32];
        expandNamed(shared, code, nc, ns, label, key, 32);
        byte[] nonce = new byte[12];
        byte[] m = msg.getBytes();
        byte[] dummy = new byte[m.length + 1];
        Crypto.aeadSeal(key, nonce, null, 0, 0, m, 0, m.length, dummy, 0, tag, tagOff);
        Crypto.zero(key);
    }

    public static void tagClient(byte[] shared, String code, byte[] nc, byte[] ns, byte[] tag, int off) {
        authTag(shared, code, nc, ns, "GECK-AUTH-CLIENT", "GECK-AUTH-C", tag, off);
    }

    public static void tagServer(byte[] shared, String code, byte[] nc, byte[] ns, byte[] tag, int off) {
        authTag(shared, code, nc, ns, "GECK-AUTH-SERVER", "GECK-AUTH-S", tag, off);
    }

    /** Client-side key derivation (isServer = false). */
    public static void deriveKeys(Keys k, byte[] shared, String code, byte[] nc, byte[] ns) {
        byte[] clientTx = new byte[40];
        byte[] serverTx = new byte[40];
        expandNamed(shared, code, nc, ns, "CLIENT->", clientTx, 40);
        expandNamed(shared, code, nc, ns, "SERVER->", serverTx, 40);
        System.arraycopy(clientTx, 0, k.txKey, 0, 32);
        System.arraycopy(clientTx, 32, k.txNoncePrefix, 0, 8);
        System.arraycopy(serverTx, 0, k.rxKey, 0, 32);
        System.arraycopy(serverTx, 32, k.rxNoncePrefix, 0, 8);
        k.txCounter = 0;
        k.rxCounter = 0;
        Crypto.zero(clientTx);
        Crypto.zero(serverTx);
    }

    /** Seal one frame into out[0..]; returns length. */
    public static int seal(Keys k, int type, byte[] payload, int payloadOff, int payloadLen, byte[] out, int outOff) {
        int ctLen = payloadLen + 1;
        out[outOff] = (byte) (ctLen >> 8);
        out[outOff + 1] = (byte) ctLen;
        out[outOff + 2] = (byte) (k.txCounter >>> 24);
        out[outOff + 3] = (byte) (k.txCounter >>> 16);
        out[outOff + 4] = (byte) (k.txCounter >>> 8);
        out[outOff + 5] = (byte) k.txCounter;

        byte[] nonce = new byte[12];
        System.arraycopy(k.txNoncePrefix, 0, nonce, 0, 8);
        nonce[8] = out[outOff + 2]; nonce[9] = out[outOff + 3];
        nonce[10] = out[outOff + 4]; nonce[11] = out[outOff + 5];

        byte[] plain = new byte[ctLen];
        plain[0] = (byte) type;
        if (payloadLen > 0) System.arraycopy(payload, payloadOff, plain, 1, payloadLen);

        byte[] ct = new byte[ctLen];
        byte[] tag = new byte[16];
        Crypto.aeadSeal(k.txKey, nonce, out, outOff, 6, plain, 0, ctLen, ct, 0, tag, 0);
        System.arraycopy(ct, 0, out, outOff + 6, ctLen);
        System.arraycopy(tag, 0, out, outOff + 6 + ctLen, 16);
        k.txCounter++;
        return 6 + ctLen + 16;
    }

    /** Result holder for openFrame. */
    public static final class Frame {
        public int type;
        public byte[] payload;
        public int payloadLen;
        public int consumed;
    }

    /** Try to parse one frame from buf. Returns Frame or null if incomplete/invalid. */
    public static Frame openFrame(Keys k, byte[] buf, int len) {
        if (len < 6) return null;
        int ctLen = ((buf[0] & 0xff) << 8) | (buf[1] & 0xff);
        if (ctLen < 1 || ctLen > MAX_FRAME) return null;
        int total = 6 + ctLen + 16;
        if (len < total) return null;
        int counter = ld32be(buf, 2);
        if (counter != k.rxCounter) return null;

        byte[] nonce = new byte[12];
        System.arraycopy(k.rxNoncePrefix, 0, nonce, 0, 8);
        nonce[8] = buf[2]; nonce[9] = buf[3]; nonce[10] = buf[4]; nonce[11] = buf[5];

        byte[] ct = new byte[ctLen];
        System.arraycopy(buf, 6, ct, 0, ctLen);
        byte[] tag = new byte[16];
        System.arraycopy(buf, 6 + ctLen, tag, 0, 16);
        byte[] plain = new byte[ctLen];
        boolean ok = Crypto.aeadOpen(k.rxKey, nonce, buf, 0, 6, ct, 0, ctLen, tag, 0, plain, 0);
        if (!ok) return null;
        k.rxCounter++;
        Frame f = new Frame();
        f.type = plain[0] & 0xff;
        f.payloadLen = ctLen - 1;
        f.payload = new byte[f.payloadLen];
        System.arraycopy(plain, 1, f.payload, 0, f.payloadLen);
        f.consumed = total;
        return f;
    }

    public static byte[] encodeInput(float moveX, float moveY, float lookX, float lookY,
                                     float mouseDx, float mouseDy, float trigL, float trigR,
                                     int keys, int mouseButtons, int dpad) {
        byte[] out = new byte[INPUT_PAYLOAD_LEN];
        stf32(out, 0, moveX);
        stf32(out, 4, moveY);
        stf32(out, 8, lookX);
        stf32(out, 12, lookY);
        stf32(out, 16, mouseDx);
        stf32(out, 20, mouseDy);
        stf32(out, 24, trigL);
        stf32(out, 28, trigR);
        st32(out, 32, keys);
        st32(out, 36, mouseButtons);
        st32(out, 40, dpad);
        return out;
    }

    public static String failText(int reason) {
        switch (reason) {
            case FAIL_NONE: return "нет ошибки";
            case FAIL_BAD_PROTO: return "несовместимая версия или повреждённые данные";
            case FAIL_BAD_CODE: return "неверный код подключения или адрес";
            case FAIL_BAD_KEY: return "ошибка обмена ключами";
            case FAIL_SERVER_AUTH: return "не удалось проверить подлинность ПК";
            case FAIL_BAD_FRAME: return "повреждённый или подделанный пакет";
            case FAIL_TIMEOUT: return "связь потеряна (тайм-аут)";
            case FAIL_PEER_CLOSED: return "ПК закрыл соединение";
            case FAIL_BUSY: return "ПК занят: слишком много подключений";
            default: return "неизвестная ошибка";
        }
    }
}
