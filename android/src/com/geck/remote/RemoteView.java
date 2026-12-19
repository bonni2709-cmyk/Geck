package com.geck.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Full-screen multitouch remote surface for all three control profiles:
 *  - ProTanki (keys): left stick = WASD, second (turret) stick = rotate turret,
 *    center C, fire, supplies 1-5, extras (camera, stats, chat, ...)
 *  - Mouse: touchpad with L/R buttons, wheel, sensitivity
 *  - Gamepad: two sticks, D-pad, ABXY, LB/RB, triggers, SEL/START, L3/R3
 *
 * Every control is a movable, resizable item: in edit mode the user drags
 * controls to any position and changes sizes; the layout is persisted per
 * mode + orientation in DeviceConfig.
 *
 * Every pointer is tracked independently by id so several controls can be held
 * at once (fixed: pointer slots used to be zero-initialised instead of -1,
 * which silently disabled every finger beyond the first).
 */
public class RemoteView extends View {
    public interface Listener {
        void onTouchPulse();
    }

    /** Notified when edit-mode selection / sizes change so the host can refresh labels. */
    public interface LayoutListener {
        void onLayoutChanged();
    }

    // ---- palette ----
    private static final int COL_BG_TOP = 0xFF0A0F14;
    private static final int COL_BG_BOT = 0xFF121C25;
    private static final int COL_PANEL = 0xFF1C2733;
    private static final int COL_PANEL_HI = 0xFF2B3A4A;
    private static final int COL_ACCENT = 0xFF3DDC97;
    private static final int COL_ACCENT_DIM = 0x553DDC97;
    private static final int COL_TEXT = 0xFFEAF1F7;
    private static final int COL_TEXT_DIM = 0xFF8FA1B3;
    private static final int COL_FIRE = 0xFFB5303D;
    private static final int COL_SUPPLY = 0xFF1F5C46;
    private static final int COL_BLUE = 0xFF2F6FA8;
    private static final int COL_AMBER = 0xFF8C6A1E;
    private static final int COL_VIOLET = 0xFF5A3E8C;

    // ---- control kinds ----
    private static final int K_ACTION = 1;    // ProTanki action bit
    private static final int K_PAD = 2;       // Gamepad PAD bit
    private static final int K_STICK_L = 3;
    private static final int K_STICK_R = 4;   // gamepad right stick / protanki turret stick
    private static final int K_DPAD = 5;
    private static final int K_TRIG_L = 6;
    private static final int K_TRIG_R = 7;
    private static final int K_PADAREA = 8;   // mouse touchpad surface
    private static final int K_MOUSE_L = 9;
    private static final int K_MOUSE_R = 10;
    private static final int K_WHEEL_UP = 11;
    private static final int K_WHEEL_DOWN = 12;

    // ---- pointer targets ----
    private static final int T_NONE = 0;
    private static final int T_CTL = 1;        // button / pad key (ptrIdx = control index)
    private static final int T_STICK_L = 2;
    private static final int T_STICK_R = 3;
    private static final int T_DPAD = 4;
    private static final int T_TRIG_L = 5;
    private static final int T_TRIG_R = 6;
    private static final int T_PAD = 7;
    private static final int T_EDIT = 8;
    private static final int T_PINCH = 9;       // ProTanki pinch-to-camera-zoom; never drives a stick

    private static final int MAX_PTR = 12;
    private static final float TOPBAR_DP = 50f;   // top overlay bar kept clear of controls

    private int mode = Protocol.MODE_PROTANKI;
    private boolean connected = false;
    private boolean editMode = false;
    private float density = 2.0f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dashStroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF tmpRect = new RectF();

    // ---- geometry ----
    private float w, h;
    private float usableTop, usableH;
    private float bottomReserve = 0f;   // pixels covered by the edit panel
    private float globalScale = 1f;
    private final List<Ctl> controls = new ArrayList<Ctl>();
    private String selectedId = null;

    private final Map<String, Float[]> savedLayout = new HashMap<String, Float[]>();

    // ---- per-pointer state (MUST start as -1 / T_NONE) ----
    private final int[] ptrId = new int[MAX_PTR];
    private final int[] ptrTarget = new int[MAX_PTR];
    private final float[] ptrStartX = new float[MAX_PTR];
    private final float[] ptrStartY = new float[MAX_PTR];
    private final float[] ptrLastX = new float[MAX_PTR];
    private final float[] ptrLastY = new float[MAX_PTR];
    private final float[] ptrX = new float[MAX_PTR];
    private final float[] ptrY = new float[MAX_PTR];
    private final int[] ptrIdx = new int[MAX_PTR];

    // ---- input state ----
    private float leftStickX = 0, leftStickY = 0;
    private float rightStickX = 0, rightStickY = 0;
    private int heldKeys = 0;           // action bits (ProTanki) or PAD bits (Gamepad)
    private int heldMouseButtons = 0;
    private int heldDpad = 0;
    private float trigLX = 0, trigRX = 0;
    private float mouseAccumX = 0, mouseAccumY = 0;
    private float mouseSensitivity = 1.0f;
    private boolean wheelSentUp = false, wheelSentDown = false;
    private int pinchA = -1, pinchB = -1;
    private float pinchLastDistance = 0f;
    private float pinchAccum = 0f;
    private int pinchDirection = 0;
    private final Runnable releasePinchZoom = new Runnable() {
        public void run() {
            int bit = pinchDirection > 0 ? (1 << KeyCodes.ACT_CAM_DOWN)
                    : (pinchDirection < 0 ? (1 << KeyCodes.ACT_CAM_UP) : 0);
            if (bit != 0) {
                heldKeys &= ~bit;
                pinchDirection = 0;
                pushState();
            }
        }
    };

    private Listener listener;
    private LayoutListener layoutListener;

    private final Runnable ticker = new Runnable() {
        public void run() {
            tick();
            if (isAttachedToWindow()) postDelayed(this, 8);
        }
    };

    /** A single on-screen control (button, stick, d-pad, trigger, touchpad). */
    private static final class Ctl {
        String id;
        int kind;
        int bit;          // action bit or pad bit
        String text;
        boolean latch;    // tap-style button (supplies, extras) - no slide-off
        int color;
        float lx, ly;     // default normalised position, landscape
        float px, py;     // default normalised position, portrait
        float baseR;      // base radius in dp
        // runtime geometry (pixels)
        float cx, cy, r;
        float nx, ny;     // current normalised position (usable area)
        float scale = 1f; // per-control size multiplier
        boolean down;
        Shader shader;
        Shader knobShader;
        Ctl(String id, int kind, int bit, String text, int color, boolean latch,
            float lx, float ly, float px, float py, float baseR) {
            this.id = id; this.kind = kind; this.bit = bit; this.text = text;
            this.color = color; this.latch = latch;
            this.lx = lx; this.ly = ly; this.px = px; this.py = py; this.baseR = baseR;
        }
    }

    public RemoteView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        setBackgroundColor(COL_BG_TOP);
        setFocusable(true);
        setFocusableInTouchMode(true);
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(1.6f * density);
        dashStroke.setStyle(Paint.Style.STROKE);
        dashStroke.setStrokeWidth(1.6f * density);
        dashStroke.setPathEffect(new DashPathEffect(new float[]{dp(6), dp(5)}, 0));
        label.setColor(COL_TEXT);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));
        small.setColor(COL_TEXT_DIM);
        small.setTextAlign(Paint.Align.CENTER);
        small.setTextSize(10f * density);
        resetPointerArrays();
    }

    private void resetPointerArrays() {
        for (int i = 0; i < MAX_PTR; i++) {
            ptrId[i] = -1;
            ptrTarget[i] = T_NONE;
            ptrIdx[i] = -1;
            ptrX[i] = 0; ptrY[i] = 0;
        }
    }

    public void setListener(Listener l) { listener = l; }

    public void setLayoutListener(LayoutListener l) { layoutListener = l; }

    public void setConnected(boolean c) {
        connected = c;
        invalidate();
    }

    public void setSensitivity(int percent) {
        mouseSensitivity = Math.max(0.25f, Math.min(3.0f, percent / 100f));
    }

    public void setMode(int m) {
        if (mode == m) return;
        mode = m;
        editMode = false;
        selectedId = null;
        releasePointers();
        computeLayout();
        notifyLayout();
        invalidate();
    }

    public int getMode() { return mode; }

    // ---------------- edit mode API ----------------

    public void setEditMode(boolean on) {
        if (editMode == on) return;
        editMode = on;
        if (on) {
            releasePointers();
            bottomReserve = dp(124);
        } else {
            selectedId = null;
            saveLayout();
            bottomReserve = 0f;
        }
        resizeUsableArea();
        notifyLayout();
        invalidate();
    }

    /** Called by the activity with the edit panel height (pixels) so controls stay reachable. */
    public void setEditPanelHeight(int px) {
        float r = px > 0 ? px + dp(12) : 0f;
        if (Math.abs(r - bottomReserve) < 1f) return;
        bottomReserve = editMode ? r : 0f;
        resizeUsableArea();
    }

    private void resizeUsableArea() {
        if (w <= 0 || h <= 0) return;
        usableTop = dp(TOPBAR_DP);
        usableH = Math.max(1f, h - usableTop - bottomReserve);
        for (int i = 0; i < controls.size(); i++) {
            Ctl c = controls.get(i);
            c.cy = c.ny * h;
            clampCtl(c);
            c.shader = null;
            c.knobShader = null;
        }
        invalidate();
    }

    public boolean isEditMode() { return editMode; }

    public String selectedName() {
        Ctl c = selected();
        return c == null ? null : displayName(c);
    }

    public int globalScalePercent() { return Math.round(globalScale * 100f); }

    public int selectedScalePercent() {
        Ctl c = selected();
        return c == null ? 0 : Math.round(c.scale * 100f);
    }

    public void adjustGlobalScale(int deltaPercent) {
        float next = globalScale + deltaPercent / 100f;
        next = clampf(next, 0.60f, 1.50f);
        globalScale = next;
        applyGeometry();
        saveLayout();
        notifyLayout();
        invalidate();
    }

    public void adjustSelectedScale(int deltaPercent) {
        Ctl c = selected();
        if (c == null) return;
        c.scale = clampf(c.scale + deltaPercent / 100f, 0.60f, 1.70f);
        applyGeometry();
        saveLayout();
        notifyLayout();
        invalidate();
    }

    public void resetLayout() {
        DeviceConfig cfg = DeviceConfig.get(getContext());
        cfg.setLayoutRaw(layoutKey(true), "");
        cfg.setLayoutRaw(layoutKey(false), "");
        savedLayout.clear();
        globalScale = 1f;
        selectedId = null;
        computeLayout();
        notifyLayout();
        invalidate();
    }

    private Ctl selected() {
        if (selectedId == null) return null;
        for (int i = 0; i < controls.size(); i++) {
            Ctl c = controls.get(i);
            if (selectedId.equals(c.id)) return c;
        }
        return null;
    }

    private void notifyLayout() {
        if (layoutListener != null) layoutListener.onLayoutChanged();
    }

    private String displayName(Ctl c) {
        switch (c.kind) {
            case K_STICK_L: return mode == Protocol.MODE_PROTANKI ? "Стик хода" : "Левый стик";
            case K_STICK_R: return mode == Protocol.MODE_PROTANKI ? "Стик башни" : "Правый стик";
            case K_DPAD: return "D-pad";
            case K_TRIG_L: return "LT";
            case K_TRIG_R: return "RT";
            case K_PADAREA: return "Сенсорная панель";
            case K_MOUSE_L: return "ЛКМ";
            case K_MOUSE_R: return "ПКМ";
            case K_WHEEL_UP: return "Колесо вверх";
            case K_WHEEL_DOWN: return "Колесо вниз";
            default: return c.text;
        }
    }

    private String layoutKey(boolean land) {
        return "layout_" + mode + (land ? "_L" : "_P");
    }

    // ---------------- lifecycle ----------------

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        postDelayed(ticker, 8);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(ticker);
        super.onDetachedFromWindow();
    }

    @Override
    protected void onSizeChanged(int nw, int nh, int ow, int oh) {
        super.onSizeChanged(nw, nh, ow, oh);
        w = nw;
        h = nh;
        bgPaint.setShader(new LinearGradient(0, 0, 0, h, COL_BG_TOP, COL_BG_BOT, Shader.TileMode.CLAMP));
        computeLayout();
    }

    private float dp(float v) { return v * density; }

    private static float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

    // ---------------- layout ----------------

    private Ctl ctl(String id, int kind, int bit, String text, int color, boolean latch,
                    float lx, float ly, float px, float py, float baseR) {
        return new Ctl(id, kind, bit, text, color, latch, lx, ly, px, py, baseR);
    }

    private List<Ctl> buildDefaults(boolean land) {
        List<Ctl> out = new ArrayList<Ctl>();
        if (mode == Protocol.MODE_PROTANKI) {
            out.add(ctl("stick_l", K_STICK_L, 0, "ХОД", 0, false, 0.14f, 0.62f, 0.28f, 0.66f, land ? 76f : 62f));
            out.add(ctl("stick_r", K_STICK_R, 0, "БАШНЯ", 0, false, 0.77f, 0.60f, 0.72f, 0.62f, land ? 62f : 52f));
            out.add(ctl("fire", K_ACTION, 1 << KeyCodes.ACT_FIRE, "ОГОНЬ", COL_FIRE, false,
                    land ? 0.90f : 0.80f, land ? 0.36f : 0.88f, 0.80f, 0.88f, land ? 44f : 40f));
            // (landscape uses lx/ly above; portrait uses px/py)
            out.add(ctl("center", K_ACTION, 1 << KeyCodes.ACT_TURRET_CENTER, "C", COL_BLUE, false,
                    0.66f, 0.36f, 0.40f, 0.86f, land ? 30f : 32f));
            float[] supX = {0.60f, 0.655f, 0.71f, 0.765f, 0.82f};
            for (int i = 0; i < 5; i++) {
                out.add(ctl("sup" + (i + 1), K_ACTION, 1 << (KeyCodes.ACT_SUPPLY1 + i), String.valueOf(i + 1),
                        i == 0 ? COL_SUPPLY : COL_PANEL_HI, true,
                        supX[i], 0.07f, 0.92f, 0.10f + 0.085f * i, land ? 26f : 24f));
            }
            String[] exTxt = {"Q", "E", "TAB", "P", "DEL", "ЧАТ", "ФЛАГ", "ESC"};
            int[] exAct = {KeyCodes.ACT_CAM_UP, KeyCodes.ACT_CAM_DOWN, KeyCodes.ACT_STATS, KeyCodes.ACT_PAUSE,
                    KeyCodes.ACT_SELF_DESTRUCT, KeyCodes.ACT_CHAT, KeyCodes.ACT_DROP_FLAG, KeyCodes.ACT_ESCAPE};
            int[] exCol = {COL_PANEL_HI, COL_PANEL_HI, COL_PANEL_HI, COL_PANEL_HI, COL_AMBER, COL_AMBER, COL_VIOLET, COL_PANEL_HI};
            for (int i = 0; i < 8; i++) {
                float lx = 0.04f + 0.058f * i;
                float px, py;
                if (i < 4) { px = 0.10f + 0.22f * i; py = 0.03f; }
                else { px = 0.10f + 0.22f * (i - 4); py = 0.14f; }
                out.add(ctl("ex" + i, K_ACTION, 1 << exAct[i], exTxt[i], exCol[i], true,
                        lx, 0.07f, px, py, land ? 22f : 23f));
            }
        } else if (mode == Protocol.MODE_MOUSE) {
            out.add(ctl("pad", K_PADAREA, 0, "", 0, false, 0.50f, 0.50f, 0.50f, 0.44f, land ? 150f : 108f));
            out.add(ctl("lmb", K_MOUSE_L, 0, "ЛКМ", COL_SUPPLY, false, 0.10f, 0.78f, 0.24f, 0.84f, land ? 42f : 44f));
            out.add(ctl("rmb", K_MOUSE_R, 0, "ПКМ", COL_FIRE, false, 0.90f, 0.78f, 0.76f, 0.84f, land ? 42f : 44f));
            out.add(ctl("wheel_up", K_WHEEL_UP, 0, "▲", COL_PANEL_HI, false, 0.20f, 0.24f, 0.42f, 0.08f, land ? 22f : 24f));
            out.add(ctl("wheel_down", K_WHEEL_DOWN, 0, "▼", COL_PANEL_HI, false, 0.20f, 0.38f, 0.58f, 0.08f, land ? 22f : 24f));
        } else {
            // Gamepad
            out.add(ctl("stick_l", K_STICK_L, 0, "ЛЕВЫЙ", 0, false, 0.13f, 0.64f, 0.26f, 0.72f, land ? 70f : 60f));
            out.add(ctl("stick_r", K_STICK_R, 0, "ПРАВЫЙ", 0, false, 0.67f, 0.66f, 0.74f, 0.72f, land ? 60f : 52f));
            out.add(ctl("dpad", K_DPAD, 0, "", 0, false, 0.35f, 0.60f, 0.24f, 0.44f, land ? 54f : 54f));
            out.add(ctl("trigger_l", K_TRIG_L, 0, "LT", 0, false, 0.08f, 0.07f, 0.22f, 0.05f, land ? 30f : 33f));
            out.add(ctl("trigger_r", K_TRIG_R, 0, "RT", 0, false, 0.92f, 0.07f, 0.78f, 0.05f, land ? 30f : 33f));
            out.add(ctl("lb", K_PAD, Protocol.PAD_LB, "LB", COL_PANEL_HI, false, 0.19f, 0.07f, 0.40f, 0.06f, land ? 24f : 24f));
            out.add(ctl("rb", K_PAD, Protocol.PAD_RB, "RB", COL_PANEL_HI, false, 0.55f, 0.07f, 0.60f, 0.06f, land ? 24f : 24f));
            out.add(ctl("l3", K_PAD, Protocol.PAD_L3, "L3", COL_PANEL_HI, false, 0.27f, 0.07f, 0.30f, 0.21f, land ? 20f : 20f));
            out.add(ctl("r3", K_PAD, Protocol.PAD_R3, "R3", COL_PANEL_HI, false, 0.48f, 0.07f, 0.70f, 0.21f, land ? 20f : 20f));
            out.add(ctl("sel", K_PAD, Protocol.PAD_BACK, "SEL", COL_PANEL_HI, false, 0.34f, 0.07f, 0.44f, 0.16f, land ? 20f : 20f));
            out.add(ctl("start", K_PAD, Protocol.PAD_START, "START", COL_PANEL_HI, false, 0.41f, 0.07f, 0.56f, 0.16f, land ? 20f : 20f));
            out.add(ctl("a", K_PAD, Protocol.PAD_A, "A", 0xFF1E6B45, false, 0.88f, 0.80f, 0.76f, 0.46f, land ? 28f : 27f));
            out.add(ctl("b", K_PAD, Protocol.PAD_B, "B", 0xFF8E2F35, false, 0.94f, 0.64f, 0.90f, 0.40f, land ? 28f : 27f));
            out.add(ctl("x", K_PAD, Protocol.PAD_X, "X", 0xFF22508A, false, 0.82f, 0.64f, 0.62f, 0.40f, land ? 28f : 27f));
            out.add(ctl("y", K_PAD, Protocol.PAD_Y, "Y", 0xFF8A751E, false, 0.88f, 0.48f, 0.76f, 0.34f, land ? 28f : 27f));
        }
        return out;
    }

    private void computeLayout() {
        controls.clear();
        selectedId = null;
        savedLayout.clear();
        if (w <= 0 || h <= 0) return;
        boolean land = w > h;
        usableTop = dp(TOPBAR_DP);
        usableH = Math.max(1f, h - usableTop - bottomReserve);

        // load persisted layout for this mode + orientation
        DeviceConfig cfg = DeviceConfig.get(getContext());
        String raw = cfg.layoutRaw(layoutKey(land));
        globalScale = 1f;
        if (raw != null && raw.length() > 0) {
            String[] parts = raw.split(";");
            for (int i = 0; i < parts.length; i++) {
                String part = parts[i];
                int eq = part.indexOf('=');
                if (eq <= 0) continue;
                String k = part.substring(0, eq);
                String v = part.substring(eq + 1);
                try {
                    if ("g".equals(k)) {
                        globalScale = clampf(Float.parseFloat(v), 0.60f, 1.50f);
                    } else {
                        String[] f = v.split(",");
                        if (f.length == 3) {
                            savedLayout.put(k, new Float[]{Float.parseFloat(f[0]), Float.parseFloat(f[1]), Float.parseFloat(f[2])});
                        }
                    }
                } catch (NumberFormatException ignored) { }
            }
        }

        List<Ctl> defs = buildDefaults(land);
        for (int i = 0; i < defs.size(); i++) {
            Ctl c = defs.get(i);
            // defaults are authored against the usable area -> convert to full-screen fractions
            c.nx = land ? c.lx : c.px;
            float defNy = land ? c.ly : c.py;
            c.ny = (usableTop + defNy * usableH) / h;
            c.scale = 1f;
            Float[] sv = savedLayout.get(c.id);
            if (sv != null) {
                c.nx = clampf(sv[0], 0f, 1f);
                c.ny = clampf(sv[1], 0f, 1f);
                c.scale = clampf(sv[2], 0.60f, 1.70f);
            }
            controls.add(c);
        }
        applyGeometry();
    }

    private void applyGeometry() {
        for (int i = 0; i < controls.size(); i++) {
            Ctl c = controls.get(i);
            c.r = dp(c.baseR) * c.scale * globalScale;
            if (c.kind == K_STICK_L || c.kind == K_STICK_R) {
                c.r = Math.min(c.r, Math.min(w, h) * 0.34f);
            }
            c.cx = c.nx * w;
            c.cy = c.ny * h;
            clampCtl(c);
            c.shader = null;
            c.knobShader = null;
        }
    }

    private void clampCtl(Ctl c) {
        float minX, maxX, minY, maxY;
        float bottomLim = h - bottomReserve;
        if (bottomLim < usableTop + dp(40)) bottomLim = h;
        if (c.kind == K_PADAREA) {
            float hw = c.r * 1.3f, hh = c.r;
            minX = hw; maxX = w - hw; minY = usableTop + hh; maxY = bottomLim - hh;
        } else if (c.kind == K_TRIG_L || c.kind == K_TRIG_R) {
            float hw = c.r * 1.2f, hh = c.r * 0.62f;
            minX = hw; maxX = w - hw; minY = usableTop + hh; maxY = bottomLim - hh;
        } else if (c.kind == K_MOUSE_L || c.kind == K_MOUSE_R) {
            float hw = c.r * 0.8f, hh = c.r;
            minX = hw; maxX = w - hw; minY = usableTop + hh; maxY = bottomLim - hh;
        } else {
            minX = c.r; maxX = w - c.r; minY = usableTop + c.r; maxY = bottomLim - c.r;
        }
        if (maxX < minX) c.cx = w * 0.5f;
        else c.cx = clampf(c.cx, minX, maxX);
        if (maxY < minY) c.cy = (usableTop + h) * 0.5f;
        else c.cy = clampf(c.cy, minY, maxY);
    }

    private void setCtlCenter(Ctl c, float cx, float cy) {
        c.cx = cx; c.cy = cy;
        clampCtl(c);
        // Stored against the full screen (not the reduced usable area) so that
        // edits made while the edit panel reserves bottom space stay consistent
        // in normal play mode.
        c.nx = clampf(c.cx / Math.max(1f, w), 0f, 1f);
        c.ny = clampf(c.cy / Math.max(1f, h), 0f, 1f);
    }

    private void saveLayout() {
        if (w <= 0 || h <= 0) return;
        boolean land = w > h;
        StringBuilder sb = new StringBuilder();
        sb.append("g=").append(fmt(globalScale));
        for (int i = 0; i < controls.size(); i++) {
            Ctl c = controls.get(i);
            sb.append(';').append(c.id).append('=')
                    .append(fmt(c.nx)).append(',').append(fmt(c.ny)).append(',').append(fmt(c.scale));
        }
        DeviceConfig.get(getContext()).setLayoutRaw(layoutKey(land), sb.toString());
    }

    private static String fmt(float v) {
        return String.format(Locale.US, "%.4f", v);
    }

    /** Finds the top-most control under the point (pad area checked last). */
    private Ctl findCtlAt(float x, float y) {
        Ctl best = null;
        float bestDist = Float.MAX_VALUE;
        Ctl pad = null;
        for (int i = 0; i < controls.size(); i++) {
            Ctl c = controls.get(i);
            if (c.kind == K_PADAREA) { pad = c; continue; }
            float d;
            if (c.kind == K_TRIG_L || c.kind == K_TRIG_R) {
                float hw = c.r * 1.2f + dp(8), hh = c.r * 0.62f + dp(8);
                if (Math.abs(x - c.cx) <= hw && Math.abs(y - c.cy) <= hh) d = 0;
                else d = Float.MAX_VALUE;
            } else if (c.kind == K_MOUSE_L || c.kind == K_MOUSE_R) {
                float hw = c.r * 0.8f + dp(6), hh = c.r + dp(6);
                if (Math.abs(x - c.cx) <= hw && Math.abs(y - c.cy) <= hh) d = 0;
                else d = Float.MAX_VALUE;
            } else if (c.kind == K_DPAD) {
                float dx = x - c.cx, dy = y - c.cy;
                float rr = c.r * 1.05f + dp(8);
                d = (dx * dx + dy * dy <= rr * rr) ? (dx * dx + dy * dy) : Float.MAX_VALUE;
            } else {
                float dx = x - c.cx, dy = y - c.cy;
                float hitR = c.r + dp(c.kind == K_ACTION || c.kind == K_PAD ? 12 : 16);
                d = (dx * dx + dy * dy <= hitR * hitR) ? (dx * dx + dy * dy) : Float.MAX_VALUE;
            }
            if (d < bestDist) { bestDist = d; best = c; }
        }
        if (best != null) return best;
        if (pad != null) {
            float hw = pad.r * 1.3f, hh = pad.r;
            if (Math.abs(x - pad.cx) <= hw && Math.abs(y - pad.cy) <= hh) return pad;
        }
        return null;
    }

    private int indexOfCtl(Ctl c) {
        for (int i = 0; i < controls.size(); i++) if (controls.get(i) == c) return i;
        return -1;
    }

    // ---------------- touch handling ----------------

    private int findPtr(int id) {
        for (int i = 0; i < MAX_PTR; i++) if (ptrId[i] == id) return i;
        return -1;
    }

    private int allocPtr(int id) {
        int existing = findPtr(id);
        if (existing >= 0) return existing;
        for (int i = 0; i < MAX_PTR; i++) {
            if (ptrId[i] == -1) {
                ptrId[i] = id;
                ptrTarget[i] = T_NONE;
                ptrIdx[i] = -1;
                return i;
            }
        }
        return -1;
    }

    private void releasePtr(int slot) {
        if (slot < 0) return;
        int t = ptrTarget[slot];
        if (t == T_PINCH) {
            int other = slot == pinchA ? pinchB : pinchA;
            if (other >= 0 && other < MAX_PTR && ptrId[other] != -1) {
                ptrTarget[other] = T_NONE;
            }
            clearPinchState();
            ptrTarget[slot] = T_NONE;
            ptrId[slot] = -1;
            ptrIdx[slot] = -1;
            pushState();
            invalidate();
            return;
        }
        if (t == T_EDIT) {
            Ctl c = (ptrIdx[slot] >= 0 && ptrIdx[slot] < controls.size()) ? controls.get(ptrIdx[slot]) : null;
            if (c != null) saveLayout();
            ptrTarget[slot] = T_NONE;
            ptrId[slot] = -1;
            ptrIdx[slot] = -1;
            notifyLayout();
            invalidate();
            return;
        }
        if (t == T_CTL) {
            int idx = ptrIdx[slot];
            if (idx >= 0 && idx < controls.size()) {
                Ctl c = controls.get(idx);
                c.down = false;
                if (mode == Protocol.MODE_PROTANKI && c.kind == K_ACTION) {
                    heldKeys &= ~c.bit;
                } else if (mode == Protocol.MODE_GAMEPAD && c.kind == K_PAD) {
                    heldKeys &= ~c.bit;
                } else if (c.kind == K_MOUSE_L) {
                    heldMouseButtons &= ~Protocol.MOUSE_BTN_LEFT;
                } else if (c.kind == K_MOUSE_R) {
                    heldMouseButtons &= ~Protocol.MOUSE_BTN_RIGHT;
                } else if (c.kind == K_WHEEL_UP) {
                    wheelSentUp = false;
                } else if (c.kind == K_WHEEL_DOWN) {
                    wheelSentDown = false;
                }
            }
        } else if (t == T_STICK_L) {
            leftStickX = 0; leftStickY = 0;
            for (int i = 0; i < MAX_PTR; i++) {
                if (i != slot && ptrTarget[i] == T_STICK_L) updateStickFromPtr(i);
            }
        } else if (t == T_STICK_R) {
            rightStickX = 0; rightStickY = 0;
            for (int i = 0; i < MAX_PTR; i++) {
                if (i != slot && ptrTarget[i] == T_STICK_R) updateStickFromPtr(i);
            }
        } else if (t == T_TRIG_L) {
            trigLX = 0;
        } else if (t == T_TRIG_R) {
            trigRX = 0;
        } else if (t == T_DPAD) {
            heldDpad = 0;
        }
        ptrTarget[slot] = T_NONE;
        ptrId[slot] = -1;
        ptrIdx[slot] = -1;
        pushState();
        invalidate();
    }

    private void releasePointers() {
        for (int i = 0; i < MAX_PTR; i++) {
            if (ptrId[i] != -1) releasePtr(i);
        }
        resetPointerArrays();
        leftStickX = leftStickY = rightStickX = rightStickY = 0;
        heldKeys = 0; heldMouseButtons = 0; heldDpad = 0; trigLX = trigRX = 0;
        mouseAccumX = mouseAccumY = 0;
        wheelSentUp = wheelSentDown = false;
        clearPinchState();
        for (int i = 0; i < controls.size(); i++) controls.get(i).down = false;
        if (!editMode) pushState();
        invalidate();
    }

    /** Called by the activity when the link drops or the screen stops. */
    public void releaseAll() {
        resetPointerArrays();
        for (int i = 0; i < controls.size(); i++) controls.get(i).down = false;
        leftStickX = leftStickY = rightStickX = rightStickY = 0;
        heldKeys = 0; heldMouseButtons = 0; heldDpad = 0; trigLX = trigRX = 0;
        mouseAccumX = mouseAccumY = 0;
        wheelSentUp = wheelSentDown = false;
        clearPinchState();
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent ev) {
        if (!isEnabled()) return false;
        int action = ev.getActionMasked();
        int idx = ev.getActionIndex();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int pid = ev.getPointerId(idx);
                int slot = allocPtr(pid);
                if (slot >= 0) {
                    float x = ev.getX(idx), y = ev.getY(idx);
                    ptrStartX[slot] = x; ptrStartY[slot] = y;
                    ptrLastX[slot] = x; ptrLastY[slot] = y;
                    ptrX[slot] = x; ptrY[slot] = y;
                    pointerDown(slot, x, y);
                }
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int n = ev.getPointerCount();
                for (int p = 0; p < n; p++) {
                    int pid = ev.getPointerId(p);
                    int slot = findPtr(pid);
                    if (slot < 0) continue;
                    float x = ev.getX(p), y = ev.getY(p);
                    pointerMove(slot, x, y);
                    ptrLastX[slot] = x; ptrLastY[slot] = y;
                }
                if (!editMode) pushState();
                postInvalidateOnAnimation();
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int pid = ev.getPointerId(idx);
                int slot = findPtr(pid);
                if (slot >= 0) releasePtr(slot);
                break;
            }
            case MotionEvent.ACTION_CANCEL: {
                releasePointers();
                break;
            }
        }
        return true;
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    /** Start a two-finger zoom only when both ProTanki touches are on empty map space. */
    private void tryStartPinch(int slot) {
        if (mode != Protocol.MODE_PROTANKI || editMode || slot < 0 || ptrTarget[slot] != T_NONE
                || ptrY[slot] < usableTop + dp(TOPBAR_DP)) return;
        if (pinchA >= 0 || pinchB >= 0) return;
        for (int i = 0; i < MAX_PTR; i++) {
            if (i == slot || ptrId[i] < 0 || ptrTarget[i] != T_NONE) continue;
            if (ptrY[i] < usableTop + dp(TOPBAR_DP)) continue;
            pinchA = i;
            pinchB = slot;
            ptrTarget[i] = T_PINCH;
            ptrTarget[slot] = T_PINCH;
            pinchLastDistance = pointerDistance(i, slot);
            invalidate();
            return;
        }
    }

    private float pointerDistance(int a, int b) {
        float dx = ptrX[a] - ptrX[b];
        float dy = ptrY[a] - ptrY[b];
        return (float) Math.sqrt(dx * dx + dy * dy);
    }

    private void updatePinchGesture() {
        if (pinchA < 0 || pinchB < 0 || ptrId[pinchA] < 0 || ptrId[pinchB] < 0) return;
        float distance = pointerDistance(pinchA, pinchB);
        float delta = distance - pinchLastDistance;
        pinchLastDistance = distance;
        pinchAccum += delta;
        float threshold = dp(28);
        if (Math.abs(pinchAccum) < threshold) return;
        int direction = pinchAccum > 0 ? 1 : -1;
        pinchAccum -= direction * threshold;
        // Spread fingers (distance grows) moves camera closer; pinch inward moves it out.
        // ProTanki's default Q/E camera bindings are available even in keyboard mode.
        if (pinchDirection != 0 && pinchDirection != direction) {
            int oldBit = 1 << (pinchDirection > 0 ? KeyCodes.ACT_CAM_DOWN : KeyCodes.ACT_CAM_UP);
            heldKeys &= ~oldBit;
        }
        int action = direction > 0 ? KeyCodes.ACT_CAM_DOWN : KeyCodes.ACT_CAM_UP;
        heldKeys |= 1 << action;
        pinchDirection = direction;
        pushState();
        removeCallbacks(releasePinchZoom);
        postDelayed(releasePinchZoom, 75);
    }

    private void clearPinchState() {
        removeCallbacks(releasePinchZoom);
        if (pinchDirection != 0) {
            int bit = 1 << (pinchDirection > 0 ? KeyCodes.ACT_CAM_DOWN : KeyCodes.ACT_CAM_UP);
            heldKeys &= ~bit;
            pinchDirection = 0;
        }
        pinchA = pinchB = -1;
        pinchLastDistance = 0f;
        pinchAccum = 0f;
    }

    private void pointerDown(int slot, float x, float y) {
        if (editMode) {
            Ctl hit = findCtlAt(x, y);
            if (hit == null) {
                selectedId = null;
                ptrTarget[slot] = T_NONE;
                notifyLayout();
                invalidate();
                return;
            }
            selectedId = hit.id;
            ptrTarget[slot] = T_EDIT;
            ptrIdx[slot] = indexOfCtl(hit);
            ptrStartX[slot] = x - hit.cx;
            ptrStartY[slot] = y - hit.cy;
            notifyLayout();
            invalidate();
            return;
        }
        Ctl hit = findCtlAt(x, y);
        if (hit == null) {
            ptrTarget[slot] = T_NONE;
            tryStartPinch(slot);
            return;
        }
        int ci = indexOfCtl(hit);
        ptrIdx[slot] = ci;
        switch (hit.kind) {
            case K_ACTION:
                ptrTarget[slot] = T_CTL;
                hit.down = true;
                heldKeys |= hit.bit;
                pushState();
                invalidate();
                return;
            case K_PAD:
                ptrTarget[slot] = T_CTL;
                hit.down = true;
                heldKeys |= hit.bit;
                pushState();
                invalidate();
                return;
            case K_MOUSE_L:
                ptrTarget[slot] = T_CTL;
                hit.down = true;
                heldMouseButtons |= Protocol.MOUSE_BTN_LEFT;
                pushState();
                invalidate();
                return;
            case K_MOUSE_R:
                ptrTarget[slot] = T_CTL;
                hit.down = true;
                heldMouseButtons |= Protocol.MOUSE_BTN_RIGHT;
                pushState();
                invalidate();
                return;
            case K_WHEEL_UP:
                ptrTarget[slot] = T_CTL;
                hit.down = true;
                wheelSentUp = true;
                pushState();
                invalidate();
                return;
            case K_WHEEL_DOWN:
                ptrTarget[slot] = T_CTL;
                hit.down = true;
                wheelSentDown = true;
                pushState();
                invalidate();
                return;
            case K_STICK_L:
                ptrTarget[slot] = T_STICK_L;
                updateStickFromPtr(slot);
                pushState();
                invalidate();
                return;
            case K_STICK_R:
                ptrTarget[slot] = T_STICK_R;
                updateStickFromPtr(slot);
                pushState();
                invalidate();
                return;
            case K_DPAD:
                ptrTarget[slot] = T_DPAD;
                updateDpad(hit, x, y);
                pushState();
                invalidate();
                return;
            case K_TRIG_L:
                ptrTarget[slot] = T_TRIG_L;
                updateTrigger(hit, x, true);
                return;
            case K_TRIG_R:
                ptrTarget[slot] = T_TRIG_R;
                updateTrigger(hit, x, false);
                return;
            case K_PADAREA:
                ptrTarget[slot] = T_PAD;
                ptrLastX[slot] = x;
                ptrLastY[slot] = y;
                invalidate();
                return;
            default:
                return;
        }
    }

    private void pointerMove(int slot, float x, float y) {
        ptrX[slot] = x;
        ptrY[slot] = y;
        int t = ptrTarget[slot];
        if (t == T_EDIT) {
            int ci = ptrIdx[slot];
            if (ci >= 0 && ci < controls.size()) {
                Ctl c = controls.get(ci);
                setCtlCenter(c, x - ptrStartX[slot], y - ptrStartY[slot]);
                c.shader = null;
                c.knobShader = null;
                invalidate();
            }
        } else if (t == T_STICK_L || t == T_STICK_R) {
            updateStickFromPtr(slot);
            invalidate();
        } else if (t == T_PINCH) {
            updatePinchGesture();
            invalidate();
        } else if (t == T_PAD) {
            float dx = x - ptrLastX[slot];
            float dy = y - ptrLastY[slot];
            // accumulate every delta; sub-pixel remainders are flushed by tick()
            mouseAccumX += dx;
            mouseAccumY += dy;
        } else if (t == T_DPAD) {
            int ci = ptrIdx[slot];
            if (ci >= 0 && ci < controls.size()) updateDpad(controls.get(ci), x, y);
        } else if (t == T_TRIG_L) {
            int ci = ptrIdx[slot];
            if (ci >= 0 && ci < controls.size()) updateTrigger(controls.get(ci), x, true);
        } else if (t == T_TRIG_R) {
            int ci = ptrIdx[slot];
            if (ci >= 0 && ci < controls.size()) updateTrigger(controls.get(ci), x, false);
        } else if (t == T_CTL) {
            // slide off a hold button -> release it (prevents stuck keys)
            int ci = ptrIdx[slot];
            if (ci >= 0 && ci < controls.size()) {
                Ctl c = controls.get(ci);
                if ((c.kind == K_ACTION || c.kind == K_PAD) && !c.latch) {
                    float dx = x - c.cx, dy = y - c.cy;
                    float rr = c.r + dp(22);
                    boolean inside = dx * dx + dy * dy <= rr * rr;
                    if (inside && !c.down) {
                        c.down = true;
                        heldKeys |= c.bit;
                    } else if (!inside && c.down) {
                        c.down = false;
                        heldKeys &= ~c.bit;
                    }
                }
            }
        }
    }

    private void updateStickFromPtr(int slot) {
        int ci = ptrIdx[slot];
        Ctl c = null;
        if (ci >= 0 && ci < controls.size()) c = controls.get(ci);
        if (c == null) {
            for (int i = 0; i < controls.size(); i++) {
                Ctl k = controls.get(i);
                if ((ptrTarget[slot] == T_STICK_L && k.kind == K_STICK_L)
                        || (ptrTarget[slot] == T_STICK_R && k.kind == K_STICK_R)) { c = k; break; }
            }
        }
        if (c == null) return;
        float dx = ptrX[slot] - c.cx;
        float dy = ptrY[slot] - c.cy;
        float maxR = Math.max(c.r, dp(24));
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        // deadzone + radial clamp
        float dz = maxR * 0.10f;
        float nx = 0, ny = 0;
        if (dist > dz) {
            float scale = Math.min(1.0f, (dist - dz) / (maxR - dz));
            // Slightly softer response near center reduces jitter and makes small
            // turret/movement adjustments easier without adding input delay.
            scale = (float) Math.pow(scale, 1.12);
            float inv = dist > 0 ? 1.0f / dist : 0;
            nx = dx * inv * scale;
            ny = dy * inv * scale;
        }
        if (c.kind == K_STICK_R) {
            rightStickX = nx; rightStickY = -ny;
        } else {
            leftStickX = nx; leftStickY = -ny;
        }
        pushState();
    }

    private void updateDpad(Ctl c, float x, float y) {
        float dx = x - c.cx, dy = y - c.cy;
        float half = c.r;
        float dz = half * 0.18f;
        int d = 0;
        if (dy < -dz) d |= Protocol.DPAD_UP;
        if (dy > dz) d |= Protocol.DPAD_DOWN;
        if (dx < -dz) d |= Protocol.DPAD_LEFT;
        if (dx > dz) d |= Protocol.DPAD_RIGHT;
        heldDpad = d;
        pushState();
        invalidate();
    }

    private void updateTrigger(Ctl c, float x, boolean left) {
        float halfW = Math.max(1f, c.r * 1.2f);
        float t = (x - (c.cx - halfW)) / (halfW * 2f);
        t = clampf(t, 0f, 1f);
        if (left) trigLX = t; else trigRX = t;
        pushState();
        invalidate();
    }

    // ---------------- input pushing ----------------

    private ConnectionService svc() { return ConnectionService.instance(); }

    private void pushState() {
        if (editMode) return;
        ConnectionService s = svc();
        if (s == null) return;
        if (mode == Protocol.MODE_PROTANKI) {
            // Left stick acts as WASD: 4-way digital with small hysteresis.
            int keys = heldKeys;
            if (leftStickY > 0.35f) keys |= (1 << KeyCodes.ACT_FORWARD);
            if (leftStickY < -0.35f) keys |= (1 << KeyCodes.ACT_BACK);
            if (leftStickX > 0.35f) keys |= (1 << KeyCodes.ACT_RIGHT);
            if (leftStickX < -0.35f) keys |= (1 << KeyCodes.ACT_LEFT);
            s.setKeys(keys);
            s.setMove(0, 0);   // movement already encoded as keys (uses user's keymap)
            // Second (turret) joystick -> analog look axis. PC maps |look_x| > 0.30
            // to the TURRET_LEFT / TURRET_RIGHT actions (user's Z/X keys).
            s.setLook(rightStickX, rightStickY);
        } else if (mode == Protocol.MODE_GAMEPAD) {
            s.setMove(leftStickX, leftStickY);
            s.setLook(rightStickX, rightStickY);
            s.setKeys(heldKeys);
            s.setDpad(heldDpad);
            s.setTriggers(trigLX, trigRX);
        } else {
            // Mouse: deltas accumulated and flushed by tick()
        }
    }

    /** Periodic flush for accumulated mouse deltas and wheel taps. */
    private void tick() {
        ConnectionService s = svc();
        if (s == null) { invalidate(); return; }
        if (mode == Protocol.MODE_MOUSE && !editMode) {
            if (mouseAccumX != 0 || mouseAccumY != 0) {
                s.setMouseDelta(mouseAccumX * mouseSensitivity, mouseAccumY * mouseSensitivity);
                mouseAccumX = 0; mouseAccumY = 0;
            }
            int k = 0;
            if (wheelSentUp) k |= Protocol.MOUSE_WHEEL_UP;
            if (wheelSentDown) k |= Protocol.MOUSE_WHEEL_DOWN;
            s.setKeys(k);
            s.setButtons(heldMouseButtons);
        }
        if (!connected && !editMode) invalidate();
    }

    // ---------------- drawing ----------------

    private static int lighten(int col, int amt) {
        int r = Math.min(255, ((col >> 16) & 0xFF) + amt);
        int g = Math.min(255, ((col >> 8) & 0xFF) + amt);
        int b = Math.min(255, (col & 0xFF) + amt);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int darken(int col, int amt) {
        int r = Math.max(0, ((col >> 16) & 0xFF) - amt);
        int g = Math.max(0, ((col >> 8) & 0xFF) - amt);
        int b = Math.max(0, (col & 0xFF) - amt);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static int blend(int a, int b, float t) {
        t = clampf(t, 0f, 1f);
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int r = (int) (ar + (br - ar) * t);
        int g = (int) (ag + (bg - ag) * t);
        int bl = (int) (ab + (bb - ab) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | bl;
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (w <= 0 || h <= 0) return;
        c.drawRect(0, 0, w, h, bgPaint);

        // soft radial accent glow behind the play area
        fill.setShader(null);
        if (controls.isEmpty()) computeLayout();

        for (int i = 0; i < controls.size(); i++) {
            Ctl ctl = controls.get(i);
            if (ctl.kind == K_PADAREA) { drawPad(c, ctl); break; }
        }
        for (int i = 0; i < controls.size(); i++) {
            Ctl ctl = controls.get(i);
            if (ctl.kind == K_PADAREA) continue;
            drawCtl(c, ctl);
        }

        if (editMode) drawEditHints(c);

        if (!connected && !editMode) {
            tmpRect.set(w * 0.5f - dp(150), h * 0.5f - dp(26), w * 0.5f + dp(150), h * 0.5f + dp(26));
            fill.setShader(null);
            fill.setColor(0xE63A1D22);
            c.drawRoundRect(tmpRect, dp(16), dp(16), fill);
            stroke.setShader(null);
            stroke.setColor(0xCCFF6B6B);
            stroke.setStrokeWidth(2f * density);
            c.drawRoundRect(tmpRect, dp(16), dp(16), stroke);
            stroke.setStrokeWidth(1.6f * density);
            drawLabel(c, "Нет связи с ПК", w * 0.5f, h * 0.5f, dp(260), 15f, 0xFFFFE3E3, true);
        }
    }

    private void drawCtl(Canvas c, Ctl b) {
        boolean selected = editMode && b.id != null && b.id.equals(selectedId);
        if (b.kind == K_STICK_L || b.kind == K_STICK_R) {
            drawStick(c, b, selected);
        } else if (b.kind == K_DPAD) {
            drawDpad(c, b, selected);
        } else if (b.kind == K_TRIG_L || b.kind == K_TRIG_R) {
            drawTrigger(c, b, selected);
        } else if (b.kind == K_MOUSE_L || b.kind == K_MOUSE_R) {
            drawMouseBtn(c, b, selected);
        } else {
            drawRoundBtn(c, b, selected);
        }
    }

    private void drawRoundBtn(Canvas c, Ctl b, boolean selected) {
        float r = b.r;
        // drop shadow
        fill.setShader(null);
        fill.setColor(0x59000000);
        c.drawCircle(b.cx, b.cy + dp(3), r, fill);

        if (b.shader == null) {
            int base = b.color != 0 ? b.color : COL_PANEL_HI;
            b.shader = new RadialGradient(b.cx - r * 0.32f, b.cy - r * 0.40f, r * 1.9f,
                    lighten(base, 34), darken(base, 30), Shader.TileMode.CLAMP);
        }
        fill.setShader(b.shader);
        c.drawCircle(b.cx, b.cy, r, fill);
        fill.setShader(null);

        if (b.down) {
            fill.setColor(0x5540E0A0);
            c.drawCircle(b.cx, b.cy, r * 0.96f, fill);
        }

        stroke.setShader(null);
        stroke.setStrokeWidth(1.6f * density);
        stroke.setColor(b.down ? COL_ACCENT : 0x40FFFFFF);
        c.drawCircle(b.cx, b.cy, r, stroke);
        if (b.down || selected) {
            stroke.setStrokeWidth(selected ? 3f * density : 2.4f * density);
            stroke.setColor(selected ? 0xFFFFFFFF : COL_ACCENT);
            c.drawCircle(b.cx, b.cy, r + dp(3), stroke);
            stroke.setStrokeWidth(1.6f * density);
        }

        // inner subtle ring
        stroke.setColor(0x1AFFFFFF);
        c.drawCircle(b.cx, b.cy, r * 0.82f, stroke);

        drawLabel(c, b.text, b.cx, b.cy, r * (b.text != null && b.text.length() > 2 ? 1.62f : 1.45f),
                Math.max(10f, Math.min(14f, r / density * 0.44f)), COL_TEXT, true);
    }

    private void drawLabel(Canvas c, String text, float cx, float cy, float maxW, float sizeDp, int color, boolean bold) {
        if (text == null || text.length() == 0) return;
        label.setColor(color);
        label.setFakeBoldText(bold);
        float size = sizeDp * density;
        label.setTextSize(size);
        float tw = label.measureText(text);
        if (tw > maxW && tw > 0) {
            size = size * maxW / tw;
            label.setTextSize(Math.max(dp(7), size));
        }
        Paint.FontMetrics fm = label.getFontMetrics();
        float ty = cy - (fm.ascent + fm.descent) * 0.5f;
        c.drawText(text, cx, ty, label);
    }

    private void drawStick(Canvas c, Ctl b, boolean selected) {
        float r = b.r;
        boolean active = b.kind == K_STICK_L
                ? (leftStickX != 0 || leftStickY != 0)
                : (rightStickX != 0 || rightStickY != 0);
        float sx = b.kind == K_STICK_L ? leftStickX : rightStickX;
        float sy = b.kind == K_STICK_L ? leftStickY : rightStickY;

        // shadow
        fill.setShader(null);
        fill.setColor(0x55000000);
        c.drawCircle(b.cx, b.cy + dp(3), r, fill);

        if (b.shader == null) {
            b.shader = new RadialGradient(b.cx, b.cy, r, new int[]{0xFF233240, 0xFF15202B, 0xFF101A23},
                    new float[]{0f, 0.72f, 1f}, Shader.TileMode.CLAMP);
        }
        fill.setShader(b.shader);
        c.drawCircle(b.cx, b.cy, r, fill);
        fill.setShader(null);

        stroke.setShader(null);
        stroke.setStrokeWidth(2f * density);
        stroke.setColor(active ? COL_ACCENT : 0x334F667C);
        c.drawCircle(b.cx, b.cy, r, stroke);
        stroke.setColor(0x18FFFFFF);
        stroke.setStrokeWidth(1.2f * density);
        c.drawCircle(b.cx, b.cy, r * 0.60f, stroke);

        // direction ticks
        stroke.setStrokeWidth(2f * density);
        stroke.setColor(0x286F8BA5);
        for (int i = 0; i < 4; i++) {
            double a = Math.PI * 0.5 * i;
            float ux = (float) Math.cos(a), uy = (float) Math.sin(a);
            c.drawLine(b.cx + ux * r * 0.78f, b.cy + uy * r * 0.78f,
                    b.cx + ux * r * 0.90f, b.cy + uy * r * 0.90f, stroke);
        }

        // knob
        float travel = r - Math.max(dp(18), r * 0.42f);
        float kx = b.cx + sx * travel;
        float ky = b.cy - sy * travel;
        float kr = Math.max(dp(20), r * 0.42f);
        fill.setColor(0x66000000);
        c.drawCircle(kx, ky + dp(3), kr, fill);
        if (b.knobShader == null) {
            b.knobShader = new RadialGradient(kx - kr * 0.35f, ky - kr * 0.4f, kr * 1.8f,
                    new int[]{active ? 0xFF7BF0C2 : 0xFF5C7B96, active ? 0xFF2AA377 : 0xFF2E4257},
                    new float[]{0f, 1f}, Shader.TileMode.CLAMP);
        }
        fill.setShader(b.knobShader);
        c.drawCircle(kx, ky, kr, fill);
        fill.setShader(null);
        stroke.setColor(active ? 0xCC9CFFD6 : 0x55FFFFFF);
        stroke.setStrokeWidth(1.8f * density);
        c.drawCircle(kx, ky, kr, stroke);

        // caption below (clamped so it never leaves the screen)
        small.setColor(COL_TEXT_DIM);
        small.setTextSize(10f * density);
        small.setFakeBoldText(true);
        float capY = Math.min(b.cy + r + dp(15), h - dp(5));
        c.drawText(b.text, b.cx, capY, small);
        if (b.kind == K_STICK_R && mode == Protocol.MODE_PROTANKI) {
            // hint arrows for turret rotation
            small.setColor(0x66CFE3F5);
            c.drawText("◀", b.cx - r - dp(12), b.cy + dp(4), small);
            c.drawText("▶", b.cx + r + dp(12), b.cy + dp(4), small);
        }
        if (selected) {
            stroke.setColor(0xFFFFFFFF);
            stroke.setStrokeWidth(3f * density);
            c.drawCircle(b.cx, b.cy, r + dp(3), stroke);
            stroke.setStrokeWidth(1.6f * density);
        }
    }

    private void drawDpad(Canvas c, Ctl b, boolean selected) {
        float r = b.r;
        fill.setShader(null);
        fill.setColor(0x62000000);
        tmpRect.set(b.cx - r + dp(3), b.cy - r + dp(3), b.cx + r + dp(3), b.cy + r + dp(3));
        c.drawRoundRect(tmpRect, dp(16), dp(16), fill);

        tmpRect.set(b.cx - r, b.cy - r, b.cx + r, b.cy + r);
        fill.setColor(0xFF14202B);
        c.drawRoundRect(tmpRect, dp(16), dp(16), fill);
        stroke.setStrokeWidth(1.8f * density);
        stroke.setColor(selected ? 0xFFFFFFFF : 0x334F667C);
        c.drawRoundRect(tmpRect, dp(16), dp(16), stroke);

        float arm = r * 0.30f, len = r * 0.86f;
        int[] dirs = {Protocol.DPAD_UP, Protocol.DPAD_DOWN, Protocol.DPAD_LEFT, Protocol.DPAD_RIGHT};
        for (int i = 0; i < 4; i++) {
            boolean on = (heldDpad & dirs[i]) != 0;
            fill.setColor(on ? 0xFF2FB57F : 0xFF253545);
            RectF q = new RectF();
            if (i == 0) q.set(b.cx - arm, b.cy - len, b.cx + arm, b.cy - arm * 0.35f);
            else if (i == 1) q.set(b.cx - arm, b.cy + arm * 0.35f, b.cx + arm, b.cy + len);
            else if (i == 2) q.set(b.cx - len, b.cy - arm, b.cx - arm * 0.35f, b.cy + arm);
            else q.set(b.cx + arm * 0.35f, b.cy - arm, b.cx + len, b.cy + arm);
            c.drawRoundRect(q, dp(8), dp(8), fill);
            stroke.setColor(on ? COL_ACCENT : 0x22FFFFFF);
            c.drawRoundRect(q, dp(8), dp(8), stroke);
        }
        // centre dot
        fill.setColor(0xFF0F1821);
        c.drawCircle(b.cx, b.cy, arm * 0.26f, fill);
    }

    private void drawTrigger(Canvas c, Ctl b, boolean selected) {
        float hw = b.r * 1.2f, hh = b.r * 0.62f;
        float t = b.kind == K_TRIG_L ? trigLX : trigRX;
        tmpRect.set(b.cx - hw, b.cy - hh, b.cx + hw, b.cy + hh);
        fill.setShader(null);
        fill.setColor(0x62000000);
        c.drawRoundRect(tmpRect, dp(12), dp(12), fill);
        fill.setColor(0xFF14202B);
        c.drawRoundRect(tmpRect, dp(12), dp(12), fill);
        if (t > 0.01f) {
            RectF f = new RectF(b.cx - hw, tmpRect.bottom - (tmpRect.height() * t), b.cx + hw, tmpRect.bottom);
            fill.setColor(blend(0xFF1B3D51, COL_ACCENT, 0.35f + 0.55f * t));
            c.drawRoundRect(f, dp(12), dp(12), fill);
        }
        stroke.setStrokeWidth(1.8f * density);
        stroke.setColor(selected ? 0xFFFFFFFF : 0x405B7594);
        c.drawRoundRect(tmpRect, dp(12), dp(12), stroke);
        drawLabel(c, b.text, b.cx, b.cy, hw * 1.5f, Math.max(10f, b.r / density * 0.42f), COL_TEXT, true);
    }

    private void drawMouseBtn(Canvas c, Ctl b, boolean selected) {
        float hw = b.r * 0.8f, hh = b.r;
        boolean down = b.down;
        tmpRect.set(b.cx - hw, b.cy - hh, b.cx + hw, b.cy + hh);
        fill.setShader(null);
        fill.setColor(0x62000000);
        tmpRect.offset(dp(2), dp(3));
        c.drawRoundRect(tmpRect, dp(16), dp(16), fill);
        tmpRect.offset(-dp(2), -dp(3));
        if (b.shader == null) {
            int base = b.color != 0 ? b.color : COL_PANEL_HI;
            b.shader = new LinearGradient(b.cx, b.cy - hh, b.cx, b.cy + hh,
                    lighten(base, 20), darken(base, 26), Shader.TileMode.CLAMP);
        }
        fill.setShader(b.shader);
        c.drawRoundRect(tmpRect, dp(16), dp(16), fill);
        fill.setShader(null);
        if (down) {
            fill.setColor(0x5530FFA0);
            c.drawRoundRect(tmpRect, dp(16), dp(16), fill);
        }
        stroke.setStrokeWidth(1.8f * density);
        stroke.setColor(down || selected ? (selected ? 0xFFFFFFFF : COL_ACCENT) : 0x40FFFFFF);
        c.drawRoundRect(tmpRect, dp(16), dp(16), stroke);
        drawLabel(c, b.text, b.cx, b.cy, hw * 1.7f, 15f, COL_TEXT, true);
    }

    private void drawPad(Canvas c, Ctl b) {
        float hw = b.r * 1.3f, hh = b.r;
        tmpRect.set(b.cx - hw, b.cy - hh, b.cx + hw, b.cy + hh);
        fill.setShader(null);
        fill.setColor(0xFF14202B);
        c.drawRoundRect(tmpRect, dp(20), dp(20), fill);
        stroke.setStrokeWidth(1.8f * density);
        stroke.setColor((editMode && b.id != null && b.id.equals(selectedId)) ? 0xFFFFFFFF : 0x334F667C);
        c.drawRoundRect(tmpRect, dp(20), dp(20), stroke);
        // subtle dot grid
        fill.setColor(0x14FFFFFF);
        for (int i = 1; i <= 3; i++) {
            for (int j = 1; j <= 2; j++) {
                c.drawCircle(b.cx - hw + hw * 2f * i / 4f, b.cy - hh + hh * 2f * j / 3f, dp(2.2f), fill);
            }
        }
        small.setColor(COL_TEXT_DIM);
        small.setTextSize(11f * density);
        small.setFakeBoldText(true);
        c.drawText("СЕНСОРНАЯ ПАНЕЛЬ", b.cx, tmpRect.top + dp(22), small);
        small.setFakeBoldText(false);
        small.setTextSize(10f * density);
        small.setColor(0x8893A3B3);
        c.drawText("Движение = курсор, удержание = перетаскивание", b.cx, tmpRect.bottom - dp(14), small);
        // pointer hint dot
        fill.setColor(0x663DDC97);
        c.drawCircle(b.cx, b.cy, dp(5), fill);
        fill.setColor(COL_ACCENT);
        c.drawCircle(b.cx, b.cy, dp(2.4f), fill);
    }

    private void drawEditHints(Canvas c) {
        dashStroke.setColor(0x993DDC97);
        for (int i = 0; i < controls.size(); i++) {
            Ctl b = controls.get(i);
            boolean sel = b.id != null && b.id.equals(selectedId);
            dashStroke.setColor(sel ? 0xFFFFFFFF : 0x773DDC97);
            if (b.kind == K_PADAREA) {
                tmpRect.set(b.cx - b.r * 1.3f - dp(4), b.cy - b.r - dp(4), b.cx + b.r * 1.3f + dp(4), b.cy + b.r + dp(4));
                c.drawRoundRect(tmpRect, dp(18), dp(18), dashStroke);
            } else if (b.kind == K_TRIG_L || b.kind == K_TRIG_R) {
                tmpRect.set(b.cx - b.r * 1.2f - dp(4), b.cy - b.r * 0.62f - dp(4), b.cx + b.r * 1.2f + dp(4), b.cy + b.r * 0.62f + dp(4));
                c.drawRoundRect(tmpRect, dp(12), dp(12), dashStroke);
            } else if (b.kind == K_MOUSE_L || b.kind == K_MOUSE_R) {
                tmpRect.set(b.cx - b.r * 0.8f - dp(4), b.cy - b.r - dp(4), b.cx + b.r * 0.8f + dp(4), b.cy + b.r + dp(4));
                c.drawRoundRect(tmpRect, dp(16), dp(16), dashStroke);
            } else {
                c.drawCircle(b.cx, b.cy, b.r + dp(4), dashStroke);
            }
        }
        // drag handle dot in the selected control centre
        Ctl s = selected();
        if (s != null) {
            fill.setShader(null);
            fill.setColor(0xCCFFFFFF);
            c.drawCircle(s.cx, s.cy, dp(4), fill);
        }
    }
}
