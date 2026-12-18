package com.geck.remote;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Persistent connection settings and pairing-code helpers.
 */
public final class DeviceConfig {
    private static final String PREFS = "geck_config";
    private static DeviceConfig instance;

    private final SharedPreferences sp;

    private DeviceConfig(Context ctx) {
        sp = ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static synchronized DeviceConfig get(Context ctx) {
        if (instance == null) instance = new DeviceConfig(ctx);
        return instance;
    }

    public String host() { return sp.getString("host", ""); }
    public void setHost(String h) { sp.edit().putString("host", h == null ? "" : h.trim()).apply(); }

    public int port() { return sp.getInt("port", GECK_DEFAULT_PORT); }
    public void setPort(int p) { sp.edit().putInt("port", clampPort(p)).apply(); }

    public String code() { return sp.getString("code", ""); }
    public void setCode(String c) { sp.edit().putString("code", normalizeCode(c)).apply(); }

    public int mode() { return sp.getInt("mode", Protocol.MODE_PROTANKI); }
    public void setMode(int m) { sp.edit().putInt("mode", (m < 0 || m > 2) ? 0 : m).apply(); }

    /** Mouse mode sensitivity in percent (25..300). */
    public int sensitivity() { return sp.getInt("sens", 100); }
    public void setSensitivity(int p) { sp.edit().putInt("sens", Math.max(25, Math.min(300, p))).apply(); }

    /** 1 = dark, 0 = light (currently always dark theme). */
    public int keymap(int[] out) {
        int[] def = KeyCodes.defaultMap();
        for (int i = 0; i < KeyCodes.ACTION_COUNT; i++) out[i] = def[i];
        String s = sp.getString("keymap", "");
        if (s == null || s.length() == 0) return 1;
        String[] parts = s.split(",");
        int ok = 0;
        for (int i = 0; i < KeyCodes.ACTION_COUNT && i < parts.length; i++) {
            try {
                int v = Integer.parseInt(parts[i].trim());
                if (v >= 0 && v < KeyCodes.IDS.length) { out[i] = v; ok++; }
            } catch (NumberFormatException ignored) { }
        }
        return ok > 0 ? 1 : 0;
    }

    public void setKeymap(int[] map) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < KeyCodes.ACTION_COUNT; i++) {
            if (i > 0) sb.append(',');
            sb.append(map[i]);
        }
        sp.edit().putString("keymap", sb.toString()).apply();
    }

    public void resetKeymap() { sp.edit().remove("keymap").apply(); }

    /**
     * Per-mode/orientation control layout overrides. Format: "g=<global>;id=qx,qy,size;..."
     * where qx/qy are fractions (0..1) of the usable view area and size is a radius
     * multiplier. Key is e.g. "layout_0_L" (ProTanki, landscape).
     */
    public String layoutRaw(String key) {
        return sp.getString(key, "");
    }

    public void setLayoutRaw(String key, String value) {
        sp.edit().putString(key, value == null ? "" : value).apply();
    }

    public boolean hasTarget() {
        return isValidHost(host()) && code().length() > 0;
    }

    /** Last good addresses, most recent first ("host:port|code"). */
    public String[] recent() {
        String s = sp.getString("recent", "");
        if (s == null || s.length() == 0) return new String[0];
        String[] all = s.split("\\n");
        java.util.List<String> list = new java.util.ArrayList<String>();
        for (int i = 0; i < all.length; i++) if (all[i].length() > 0 && list.size() < 6) list.add(all[i]);
        return list.toArray(new String[list.size()]);
    }

    public void rememberTarget(String host, int port, String code) {
        String line = host + "|" + port + "|" + code;
        String[] old = recent();
        StringBuilder sb = new StringBuilder(line);
        int added = 1;
        for (int i = 0; i < old.length && added < 6; i++) {
            if (old[i].equals(line)) continue;
            sb.append('\n').append(old[i]);
            added++;
        }
        sp.edit().putString("recent", sb.toString()).apply();
    }

    // ---------------- static helpers ----------------

    public static final int GECK_DEFAULT_PORT = 47891;

    public static int clampPort(int p) {
        if (p < 1) return GECK_DEFAULT_PORT;
        if (p > 65535) return GECK_DEFAULT_PORT;
        return p;
    }

    public static String normalizeCode(String c) {
        if (c == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < c.length() && sb.length() < Protocol.PAIRING_CODE_LEN; i++) {
            char ch = c.charAt(i);
            if (ch >= '0' && ch <= '9') sb.append(ch);
            else if (ch == '-' || ch == ' ') continue;
            else sb.append(ch);
        }
        return sb.toString();
    }

    /** IPv4 dotted quad or simple hostname (letters, digits, dash, dot). */
    public static boolean isValidHost(String h) {
        if (h == null) return false;
        h = h.trim();
        if (h.length() == 0 || h.length() > 63) return false;
        int dots = 0;
        boolean onlyNumeric = true;
        for (int i = 0; i < h.length(); i++) {
            char c = h.charAt(i);
            if (c == '.') dots++;
            else if (c >= '0' && c <= '9') continue;
            else if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-') onlyNumeric = false;
            else return false;
        }
        if (onlyNumeric) {
            // numeric-looking host must be a complete IPv4 dotted quad
            String[] parts = h.split("\\.");
            if (parts.length != 4) return false;
            for (int i = 0; i < 4; i++) {
                if (parts[i].length() == 0 || parts[i].length() > 3) return false;
                try {
                    int v = Integer.parseInt(parts[i]);
                    if (v < 0 || v > 255) return false;
                } catch (NumberFormatException e) { return false; }
            }
            return true;
        }
        // hostname: must not start/end with '-' or '.'
        if (h.startsWith("-") || h.endsWith("-") || h.startsWith(".") || h.endsWith(".")) return false;
        return true;
    }

    /**
     * Parses a QR payload: "geck://host:port/code" (port and code optional).
     * Returns int[]{port, 1} style? Simpler: fills out[0]=host via return String and sets fields.
     * On success writes into target and returns true.
     */
    public static boolean parseQr(String text, String[] hostOut, int[] portOut, String[] codeOut) {
        if (text == null) return false;
        text = text.trim();
        String rest;
        if (text.startsWith("geck://")) rest = text.substring(7);
        else if (text.startsWith("geck:")) rest = text.substring(5);
        else return false;
        // strip trailing slash
        while (rest.endsWith("/")) rest = rest.substring(0, rest.length() - 1);
        if (rest.length() == 0) return false;
        String host = rest;
        int port = GECK_DEFAULT_PORT;
        String code = "";
        int slash = rest.indexOf('/');
        if (slash >= 0) {
            host = rest.substring(0, slash);
            code = rest.substring(slash + 1);
        }
        int colon = host.lastIndexOf(':');
        if (colon >= 0) {
            String ps = host.substring(colon + 1);
            host = host.substring(0, colon);
            try {
                int p = Integer.parseInt(ps);
                if (p < 1 || p > 65535) return false;
                port = p;
            } catch (NumberFormatException e) { return false; }
        }
        if (!isValidHost(host)) return false;
        int q = code.indexOf('?');
        if (q >= 0) code = code.substring(0, q);
        hostOut[0] = host;
        portOut[0] = port;
        codeOut[0] = normalizeCode(code);
        return true;
    }

    public static String buildQrUri(String host, int port, String code) {
        return "geck://" + host + ":" + port + "/" + code;
    }
}
