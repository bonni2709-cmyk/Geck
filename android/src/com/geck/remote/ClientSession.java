package com.geck.remote;

import java.security.SecureRandom;
import java.util.Arrays;

/**
 * Geck Remote - client-side encrypted session state machine (mirror of pc/src/core/connection.c client role).
 * Thread-safety: all methods are synchronized.
 */
public final class ClientSession {
    public static final int ST_IDLE = 0;
    public static final int ST_HELLO_SENT = 1;
    public static final int ST_CHALLENGE_RECEIVED = 2;
    public static final int ST_AUTH_SENT = 3;
    public static final int ST_READY = 4;
    public static final int ST_FAILED = 5;

    private static final int RX_CAP = 8192;
    private static final int TX_CAP = 32768;

    private final SecureRandom rng = new SecureRandom();
    private final byte[] priv = new byte[32];
    private final byte[] pub = new byte[32];
    private final byte[] nonceOwn = new byte[16];
    private final byte[] noncePeer = new byte[16];
    private final byte[] peerPub = new byte[32];
    private final byte[] sharedTmp = new byte[32];
    private final Protocol.Keys keys = new Protocol.Keys();

    private final byte[] rx = new byte[RX_CAP];
    private int rxLen = 0;
    private final byte[] tx = new byte[TX_CAP];
    private int txLen = 0;

    private int state = ST_IDLE;
    private int failReason = Protocol.FAIL_NONE;
    private String failDetail = "";
    private String code;
    private String deviceName;
    private String serverName = "";

    public interface Listener {
        void onReady();
        void onFailed(int reason, String detail);
        void onPong(int echo, int serverTime);
        void onStatus(int level, String text);
        void onBye();
    }

    private Listener listener;

    public ClientSession() {}

    public synchronized void setListener(Listener l) { this.listener = l; }

    public synchronized int getState() { return state; }
    public synchronized boolean isReady() { return state == ST_READY; }
    public synchronized boolean isFailed() { return state == ST_FAILED; }
    public synchronized int getFailReason() { return failReason; }
    public synchronized String getFailDetail() { return failDetail; }
    public synchronized String getServerName() { return serverName; }

    /** Random client keypair + HELLO line, queues HELLO. */
    public synchronized boolean startPairing(String pairingCode, String name) { return start(pairingCode, name); }

    private boolean start(String pairingCode, String name) {
        if (state != ST_IDLE) return false;
        this.code = pairingCode == null ? "" : pairingCode.trim();
        if (this.code.length() > Protocol.PAIRING_CODE_LEN) this.code = this.code.substring(0, Protocol.PAIRING_CODE_LEN);
        this.deviceName = sanitizeName(name);

        rng.nextBytes(priv);
        rng.nextBytes(nonceOwn);
        X25519.publicKey(priv, pub);

        String line = "GECK1 HELLO v" + Protocol.VERSION + " " + deviceName + " " + new String(Crypto.hexEncode(nonceOwn)) + "\n";
        state = ST_HELLO_SENT;
        return queueBytes(line.getBytes(), 0, line.length());
    }

    private static String sanitizeName(String name) {
        if (name == null || name.trim().isEmpty()) return "Android";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < name.length() && sb.length() < Protocol.MAX_NAME; i++) {
            char c = name.charAt(i);
            if (c > ' ' && c <= '~' && c != ' ') sb.append(c);
            else sb.append('_');
        }
        return sb.length() == 0 ? "Android" : sb.toString();
    }

    private boolean queueBytes(byte[] data, int off, int len) {
        if (txLen + len > TX_CAP) {
            failLocal(Protocol.FAIL_BAD_FRAME, "tx_overflow");
            return false;
        }
        System.arraycopy(data, off, tx, txLen, len);
        txLen += len;
        return true;
    }

    private boolean queueFrame(int type, byte[] payload, int len) {
        byte[] frame = new byte[6 + len + 1 + 16];
        int n = Protocol.seal(keys, type, payload, 0, len, frame, 0);
        return queueBytes(frame, 0, n);
    }

    public synchronized int takeTx(byte[] out, int cap) {
        int n = Math.min(txLen, cap);
        if (n > 0) System.arraycopy(tx, 0, out, 0, n);
        if (n < txLen) System.arraycopy(tx, n, tx, 0, txLen - n);
        txLen -= n;
        return n;
    }

    public synchronized int txPending() { return txLen; }

    /** Feed bytes received from the socket. */
    public synchronized void feed(byte[] data, int len) {
        if (state == ST_FAILED) return;
        if (len <= 0) return;
        if (rxLen + len > RX_CAP) {
            failLocal(Protocol.FAIL_BAD_FRAME, "rx_overflow");
            return;
        }
        System.arraycopy(data, 0, rx, rxLen, len);
        rxLen += len;

        while (state != ST_FAILED) {
            if (state == ST_READY) {
                if (!processFrame()) break;
                continue;
            }
            // handshake: find '\n'
            int nl = -1;
            for (int i = 0; i < rxLen; i++) if (rx[i] == '\n') { nl = i; break; }
            if (nl < 0) {
                if (rxLen > 400) failLocal(Protocol.FAIL_BAD_PROTO, "line_too_long");
                break;
            }
            String line = new String(rx, 0, nl);
            System.arraycopy(rx, nl + 1, rx, 0, rxLen - nl - 1);
            rxLen -= nl + 1;
            boolean ok = handleLine(line);
            if (!ok) break;
        }
    }

    private boolean processFrame() {
        Protocol.Frame f = Protocol.openFrame(keys, rx, rxLen);
        if (f == null) {
            if (rxLen >= 6) {
                int ctLen = ((rx[0] & 0xff) << 8) | (rx[1] & 0xff);
                int total = 6 + ctLen + 16;
                if (ctLen < 1 || ctLen > Protocol.MAX_FRAME) {
                    failLocal(Protocol.FAIL_BAD_FRAME, "bad_length");
                    return false;
                }
                if (rxLen >= total) {
                    failLocal(Protocol.FAIL_BAD_FRAME, "auth_failed");
                    return false;
                }
            }
            return false;
        }
        System.arraycopy(rx, f.consumed, rx, 0, rxLen - f.consumed);
        rxLen -= f.consumed;
        Listener l = listener;
        switch (f.type) {
            case Protocol.MSG_PING:
                if (f.payloadLen >= 4) {
                    byte[] pong = new byte[8];
                    System.arraycopy(f.payload, 0, pong, 0, 4);
                    Protocol.st32(pong, 4, (int) System.currentTimeMillis());
                    queueFrame(Protocol.MSG_PONG, pong, 8);
                }
                break;
            case Protocol.MSG_PONG:
                if (f.payloadLen >= 8 && l != null) l.onPong(Protocol.ld32(f.payload, 0), Protocol.ld32(f.payload, 4));
                break;
            case Protocol.MSG_STATUS:
                if (f.payloadLen > 1 && l != null) l.onStatus(f.payload[0] & 0xff, new String(f.payload, 1, f.payloadLen - 1));
                break;
            case Protocol.MSG_BYE:
                if (l != null) l.onBye();
                failLocal(Protocol.FAIL_PEER_CLOSED, "bye");
                return false;
            default:
                break;
        }
        return true;
    }

    private String nextToken(String[] rest) {
        String s = rest[0];
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') i++;
        if (i >= s.length()) { rest[0] = ""; return ""; }
        int j = i;
        while (j < s.length() && s.charAt(j) != ' ' && s.charAt(j) != '\r' && s.charAt(j) != '\n') j++;
        String tok = s.substring(i, j);
        rest[0] = s.substring(j);
        return tok;
    }

    private boolean handleLine(String line) {
        String[] rest = {line};
        String t0 = nextToken(rest);
        String t1 = nextToken(rest);
        if (!"GECK1".equals(t0)) {
            failLocal(Protocol.FAIL_BAD_PROTO, "bad_handshake");
            return false;
        }
        if ("AUTH_FAIL".equals(t1)) {
            String why = nextToken(rest);
            if ("BAD_CODE".equals(why)) failLocal(Protocol.FAIL_BAD_CODE, "bad_code");
            else if ("BUSY".equals(why)) failLocal(Protocol.FAIL_BUSY, "busy");
            else failLocal(Protocol.FAIL_BAD_PROTO, why.isEmpty() ? "auth_fail" : why);
            return false;
        }
        if ("CHALLENGE".equals(t1)) {
            if (state != ST_HELLO_SENT) { failLocal(Protocol.FAIL_BAD_PROTO, "challenge_state"); return false; }
            String ver = nextToken(rest);
            String nonceHex = nextToken(rest);
            String pubHex = nextToken(rest);
            if (!("v" + Protocol.VERSION).equals(ver)) { failLocal(Protocol.FAIL_BAD_PROTO, "challenge_version"); return false; }
            byte[] nn = Crypto.hexDecode(nonceHex);
            byte[] pp = Crypto.hexDecode(pubHex);
            if (nn == null || nn.length != 16 || pp == null || pp.length != 32) {
                failLocal(Protocol.FAIL_BAD_PROTO, "challenge_hex");
                return false;
            }
            System.arraycopy(nn, 0, noncePeer, 0, 16);
            System.arraycopy(pp, 0, peerPub, 0, 32);

            byte[] shared = new byte[32];
            X25519.scalarMult(shared, 0, priv, 0, peerPub, 0);
            if (X25519.isZero(shared)) {
                Arrays.fill(shared, (byte) 0);
                failLocal(Protocol.FAIL_BAD_KEY, "low_order_key");
                return false;
            }
            System.arraycopy(shared, 0, sharedTmp, 0, 32);
            Arrays.fill(shared, (byte) 0);

            byte[] tagC = new byte[16];
            Protocol.tagClient(sharedTmp, code, nonceOwn, noncePeer, tagC, 0);
            String out = "GECK1 AUTH " + new String(Crypto.hexEncode(pub)) + " " + new String(Crypto.hexEncode(tagC)) + "\n";
            state = ST_AUTH_SENT;
            return queueBytes(out.getBytes(), 0, out.length());
        }
        if ("AUTH_OK".equals(t1)) {
            if (state != ST_AUTH_SENT) { failLocal(Protocol.FAIL_BAD_PROTO, "auth_ok_state"); return false; }
            String tagHex = nextToken(rest);
            byte[] got = Crypto.hexDecode(tagHex);
            if (got == null || got.length != 16) { failLocal(Protocol.FAIL_BAD_PROTO, "auth_ok_hex"); return false; }
            byte[] expect = new byte[16];
            Protocol.tagServer(sharedTmp, code, nonceOwn, noncePeer, expect, 0);
            boolean ok = Crypto.ctEqual(expect, 0, got, 0, 16);
            Crypto.zero(expect);
            if (!ok) {
                failLocal(Protocol.FAIL_SERVER_AUTH, "server_tag_mismatch");
                return false;
            }
            Protocol.deriveKeys(keys, sharedTmp, code, nonceOwn, noncePeer);
            Crypto.zero(sharedTmp);
            state = ST_READY;
            if (listener != null) listener.onReady();
            return true;
        }
        failLocal(Protocol.FAIL_BAD_PROTO, "unknown_command");
        return false;
    }

    private void failLocal(int reason, String detail) {
        if (state == ST_FAILED) return;
        state = ST_FAILED;
        failReason = reason;
        failDetail = detail == null ? "" : detail;
        if (listener != null) listener.onFailed(reason, failDetail);
    }

    /** Transport-level failure (socket error, timeout). */
    public synchronized void failTransport(int reason, String detail) {
        failLocal(reason, detail);
    }

    // ---------------- sending ----------------

    public synchronized boolean sendInput(float moveX, float moveY, float lookX, float lookY,
                                          float mouseDx, float mouseDy, float trigL, float trigR,
                                          int keys, int mouseButtons, int dpad) {
        if (state != ST_READY) return false;
        byte[] payload = Protocol.encodeInput(moveX, moveY, lookX, lookY, mouseDx, mouseDy, trigL, trigR, keys, mouseButtons, dpad);
        return queueFrame(Protocol.MSG_INPUT, payload, payload.length);
    }

    public synchronized boolean sendMode(int mode) {
        if (state != ST_READY) return false;
        return queueFrame(Protocol.MSG_MODE, new byte[]{(byte) mode}, 1);
    }

    public synchronized boolean sendPing(int clientMs) {
        if (state != ST_READY) return false;
        byte[] p = new byte[4];
        Protocol.st32(p, 0, clientMs);
        return queueFrame(Protocol.MSG_PING, p, 4);
    }

    public synchronized boolean sendKeymap(int[] map) {
        if (state != ST_READY) return false;
        byte[] p = new byte[KeyCodes.ACTION_COUNT];
        for (int i = 0; i < KeyCodes.ACTION_COUNT; i++) p[i] = (byte) (i < map.length ? map[i] : 0);
        return queueFrame(Protocol.MSG_KEYMAP, p, p.length);
    }

    public synchronized boolean sendBye() {
        if (state != ST_READY) return false;
        return queueFrame(Protocol.MSG_BYE, null, 0);
    }
}
