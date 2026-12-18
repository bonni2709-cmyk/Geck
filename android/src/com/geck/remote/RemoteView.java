package com.geck.remote;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.os.Build;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Full-screen multitouch remote surface for all three control profiles:
 *  - ProTanki (keys): left stick = WASD, turret Z/X, center C, fire, supplies 1-5, extras
 *  - Mouse: touchpad with L/R buttons, hold-and-drag, wheel, sensitivity
 *  - Gamepad: two sticks, D-pad, ABXY, LB/RB, triggers
 *
 * Every pointer is tracked independently by id so several controls can be held at once.
 */
public class RemoteView extends View {
    public interface Listener {
        void onTouchPulse();
    }

    private static final int COL_BG = 0xFF12161A;
    private static final int COL_PANEL = 0xFF1C232A;
    private static final int COL_PANEL_HI = 0xFF2B3742;
    private static final int COL_ACCENT = 0xFF3DDC97;
    private static final int COL_ACCENT_DIM = 0x553DDC97;
    private static final int COL_TEXT = 0xFFE6EDF3;
    private static final int COL_TEXT_DIM = 0xFF8B98A5;
    private static final int COL_WARN = 0xFFFFB454;
    private static final int COL_DANGER = 0xFFFF6B6B;

    private int mode = Protocol.MODE_PROTANKI;
    private boolean connected = false;
    private float density = 2.0f;

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();

    // ---- geometry (recomputed in onSizeChanged) ----
    private float w, h;
    // left stick
    private float lsCx, lsCy, lsR;
    // turret / right controls
    private final List<RoundBtn> buttons = new ArrayList<RoundBtn>();
    private final List<RectBtn> rects = new ArrayList<RectBtn>();
    // mouse
    private final RectF padArea = new RectF();
    private final RectF lmb = new RectF();
    private final RectF rmb = new RectF();
    private final RectF wheelUp = new RectF();
    private final RectF wheelDown = new RectF();
    // gamepad
    private float rsCx, rsCy, rsR;
    private final RectF trigL = new RectF();
    private final RectF trigR = new RectF();
    private final RectF dpadArea = new RectF();

    // ---- per-pointer state ----
    private static final int MAX_PTR = 12;
    private final int[] ptrId = new int[MAX_PTR];
    private final int[] ptrTarget = new int[MAX_PTR];
    private final float[] ptrStartX = new float[MAX_PTR];
    private final float[] ptrStartY = new float[MAX_PTR];
    private final float[] ptrLastX = new float[MAX_PTR];
    private final float[] ptrLastY = new float[MAX_PTR];
    private final float[] ptrX = new float[MAX_PTR];
    private final float[] ptrY = new float[MAX_PTR];

    private static final int T_NONE = 0;
    private static final int T_LEFT_STICK = 1;
    private static final int T_RIGHT_STICK = 2;
    private static final int T_DYNAMIC_STICK = 3;   // ProTanki: stick only while finger in left zone
    private static final int T_BUTTON = 4;          // buttons[] index stored in ptrStart? use ptrAux
    private static final int T_RECT = 5;
    private static final int T_PAD = 6;             // mouse touchpad
    private static final int T_LMB = 7;
    private static final int T_RMB = 8;
    private static final int T_WHEEL_UP = 9;
    private static final int T_WHEEL_DOWN = 10;
    private static final int T_TRIG_L = 11;
    private static final int T_TRIG_R = 12;
    private static final int T_DPAD = 13;
    private final int[] ptrIdx = new int[MAX_PTR];

    // input state
    private float leftStickX = 0, leftStickY = 0;
    private float rightStickX = 0, rightStickY = 0;
    private float dynOriginX = 0, dynOriginY = 0;
    private int heldKeys = 0;           // action bits (ProTanki) or PAD bits (Gamepad)
    private int heldMouseButtons = 0;
    private int heldDpad = 0;
    private float trigLX = 0, trigRX = 0;
    private float mouseAccumX = 0, mouseAccumY = 0;
    private float mouseSensitivity = 1.0f;
    private float lastTouchTime = 0;
    private boolean wheelSentUp = false, wheelSentDown = false;

    private Listener listener;
    private final Runnable ticker = new Runnable() {
        public void run() {
            tick();
            if (isAttachedToWindow()) postDelayed(this, 16);
        }
    };

    public RemoteView(Context ctx) {
        super(ctx);
        density = ctx.getResources().getDisplayMetrics().density;
        setBackgroundColor(COL_BG);
        setFocusable(true);
        setFocusableInTouchMode(true);
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2f * density);
        label.setColor(COL_TEXT);
        label.setTextAlign(Paint.Align.CENTER);
        label.setTextSize(13f * density);
        label.setFakeBoldText(true);
        small.setColor(COL_TEXT_DIM);
        small.setTextAlign(Paint.Align.CENTER);
        small.setTextSize(10f * density);
        big.setColor(COL_TEXT);
        big.setTextAlign(Paint.Align.CENTER);
        big.setTextSize(16f * density);
        big.setFakeBoldText(true);
    }

    public void setListener(Listener l) { listener = l; }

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
        releasePointers();
        computeLayout();
        invalidate();
    }

    public int getMode() { return mode; }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        postDelayed(ticker, 16);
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
        computeLayout();
    }

    private float dp(float v) { return v * density; }

    private static float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }

    // ---------------- layout ----------------

    private static final class RoundBtn {
        float cx, cy, r;
        int actionBit;     // ProTanki action bit (0 if none)
        int padBit;        // Gamepad PAD bit (0 if none)
        String text;
        boolean latch;     // tap (not hold) button: fires on down, releases on up
        boolean down;
        boolean visible;
        int color;
        RoundBtn(float cx, float cy, float r, int actionBit, int padBit, String text, boolean latch, int color) {
            this.cx = cx; this.cy = cy; this.r = r; this.actionBit = actionBit; this.padBit = padBit;
            this.text = text; this.latch = latch; this.color = color; this.visible = true;
        }
    }

    private static final class RectBtn {
        RectF rect = new RectF();
        String text;
        int tag;
        boolean down;
        boolean visible = true;
        RectBtn(int tag, String text) { this.tag = tag; this.text = text; }
    }

    private RoundBtn findButton(int actionBit, int padBit) {
        for (int i = 0; i < buttons.size(); i++) {
            RoundBtn b = buttons.get(i);
            if (actionBit != 0 && b.actionBit == actionBit) return b;
            if (padBit != 0 && b.padBit == padBit && b.actionBit == 0) return b;
        }
        return null;
    }

    private void computeLayout() {
        buttons.clear();
        rects.clear();
        if (w <= 0 || h <= 0) return;
        boolean land = w > h;
        float pad = dp(12);

        if (mode == Protocol.MODE_PROTANKI) {
            float leftW = land ? w * 0.34f : w * 0.46f;
            lsR = Math.min(leftW * 0.40f, h * 0.24f);
            lsCx = pad + lsR + dp(4);
            lsCy = h - pad - lsR - dp(4);
            if (land) {
                // Right cluster
                float baseX = w - dp(150);
                float baseY = h - dp(150);
                float r = dp(34);
                float gap = dp(78);
                addAction(baseX, baseY, r, KeyCodes.ACT_FIRE, "ОГОНЬ", COL_DANGER);
                addAction(baseX - gap, baseY + dp(10), r, KeyCodes.ACT_TURRET_LEFT, "Z ◀", COL_PANEL_HI);
                addAction(baseX + gap, baseY + dp(10), r, KeyCodes.ACT_TURRET_RIGHT, "X ▶", COL_PANEL_HI);
                addAction(baseX, baseY - gap, r * 0.82f, KeyCodes.ACT_TURRET_CENTER, "C", COL_PANEL_HI);
                // Supplies column above
                float sx = w - dp(70);
                float sy = dp(90);
                for (int i = 0; i < 5; i++) {
                    RoundBtn b = addAction(sx, sy + i * dp(56), dp(24), KeyCodes.ACT_SUPPLY1 + i, String.valueOf(i + 1),
                            i == 0 ? 0xFF22583F : COL_PANEL_HI, true);
                    b.latch = true;
                }
                // Camera / stats / extras row top-right
                float ex = sx - dp(60);
                addAction(ex, dp(46), dp(22), KeyCodes.ACT_CAM_UP, "Q", COL_PANEL_HI, true).latch = true;
                addAction(ex, dp(96), dp(22), KeyCodes.ACT_CAM_DOWN, "E", COL_PANEL_HI, true).latch = true;
                addAction(ex - dp(56), dp(46), dp(22), KeyCodes.ACT_STATS, "TAB", COL_PANEL_HI, true).latch = true;
                addAction(ex - dp(56), dp(96), dp(22), KeyCodes.ACT_PAUSE, "P", COL_PANEL_HI, true).latch = true;
                addAction(ex - dp(112), dp(46), dp(22), KeyCodes.ACT_SELF_DESTRUCT, "DEL", COL_PANEL_HI, true).latch = true;
                addAction(ex - dp(112), dp(96), dp(22), KeyCodes.ACT_CHAT, "ЧАТ", COL_PANEL_HI, true).latch = true;
                addAction(ex - dp(168), dp(46), dp(22), KeyCodes.ACT_DROP_FLAG, "FLAG", COL_PANEL_HI, true).latch = true;
                addAction(ex - dp(168), dp(96), dp(22), KeyCodes.ACT_ESCAPE, "ESC", COL_PANEL_HI, true).latch = true;
            } else {
                // Portrait: right side cluster
                float baseX = w - dp(105);
                float baseY = h - dp(190);
                float r = dp(38);
                float gap = dp(84);
                addAction(baseX, baseY, r, KeyCodes.ACT_FIRE, "ОГОНЬ", COL_DANGER);
                addAction(baseX - gap * 0.86f, baseY - gap * 0.75f, r, KeyCodes.ACT_TURRET_LEFT, "Z", COL_PANEL_HI);
                addAction(baseX + gap * 0.86f, baseY - gap * 0.75f, r, KeyCodes.ACT_TURRET_RIGHT, "X", COL_PANEL_HI);
                addAction(baseX, baseY - gap * 1.55f, r * 0.78f, KeyCodes.ACT_TURRET_CENTER, "C", COL_PANEL_HI);
                // supplies row along bottom above stick area
                float sx = dp(48);
                float sy = h - dp(40);
                for (int i = 0; i < 5; i++) {
                    addAction(sx + i * dp(56), sy, dp(24), KeyCodes.ACT_SUPPLY1 + i, String.valueOf(i + 1),
                            i == 0 ? 0xFF22583F : COL_PANEL_HI, true).latch = true;
                }
                // extras stacked top-left
                float ex = dp(48);
                float ey = dp(64);
                addAction(ex, ey, dp(26), KeyCodes.ACT_CAM_UP, "Q", COL_PANEL_HI, true).latch = true;
                addAction(ex + dp(64), ey, dp(26), KeyCodes.ACT_CAM_DOWN, "E", COL_PANEL_HI, true).latch = true;
                addAction(ex + dp(128), ey, dp(26), KeyCodes.ACT_STATS, "TAB", COL_PANEL_HI, true).latch = true;
                addAction(ex, ey + dp(64), dp(26), KeyCodes.ACT_PAUSE, "P", COL_PANEL_HI, true).latch = true;
                addAction(ex + dp(64), ey + dp(64), dp(26), KeyCodes.ACT_SELF_DESTRUCT, "DEL", COL_PANEL_HI, true).latch = true;
                addAction(ex + dp(128), ey + dp(64), dp(26), KeyCodes.ACT_CHAT, "ЧАТ", COL_PANEL_HI, true).latch = true;
                addAction(ex, ey + dp(128), dp(26), KeyCodes.ACT_DROP_FLAG, "FLAG", COL_PANEL_HI, true).latch = true;
                addAction(ex + dp(64), ey + dp(128), dp(26), KeyCodes.ACT_ESCAPE, "ESC", COL_PANEL_HI, true).latch = true;
            }
        } else if (mode == Protocol.MODE_MOUSE) {
            leftStickX = 0; leftStickY = 0;
            float top = dp(8);
            float bottomMargin = dp(8);
            float sideBtnW = Math.min(dp(84), w * 0.16f);
            float sideBtnH = Math.min(dp(120), h * 0.26f);
            lmb.set(pad, h - sideBtnH - bottomMargin, pad + sideBtnW, h - bottomMargin);
            rmb.set(w - pad - sideBtnW, h - sideBtnH - bottomMargin, w - pad, h - bottomMargin);
            padArea.set(lmb.right + dp(8), top, rmb.left - dp(8), h - bottomMargin);
            float wh = dp(30), ww = dp(64);
            wheelUp.set(padArea.left + dp(6), padArea.top + dp(8), padArea.left + dp(6) + ww, padArea.top + dp(8) + wh);
            wheelDown.set(wheelUp.left, wheelUp.bottom + dp(6), wheelUp.right, wheelUp.bottom + dp(6) + wh);
        } else {
            // Gamepad layout: shared for portrait and landscape
            float stickR = Math.min(w * (land ? 0.13f : 0.17f), h * 0.15f);
            lsR = stickR;
            rsR = stickR;
            lsCx = pad + stickR + dp(8);
            lsCy = h - pad - stickR - dp(18);
            rsCx = w - pad - stickR - dp(8);
            rsCy = h * 0.46f;
            // triggers at top corners
            trigL.set(pad, dp(8), pad + Math.min(dp(150), w * 0.30f), dp(54));
            trigR.set(w - pad - Math.min(dp(150), w * 0.30f), dp(8), w - pad, dp(54));
            float cr = dp(25);
            if (land) {
                float ax = w * 0.5f + dp(80), ay = h - dp(120);
                addPad(ax, ay, cr, Protocol.PAD_A, "A", 0xFF2E7D4F);
                addPad(ax + dp(56), ay - dp(34), cr, Protocol.PAD_B, "B", 0xFF8E3B3B);
                addPad(ax - dp(56), ay - dp(34), cr, Protocol.PAD_X, "X", 0xFF2F5E8E);
                addPad(ax, ay - dp(68), cr, Protocol.PAD_Y, "Y", 0xFF8A7A2A);
                addPad(w * 0.5f - dp(150), dp(110), dp(22), Protocol.PAD_LB, "LB", COL_PANEL_HI);
                addPad(w * 0.5f + dp(150), dp(110), dp(22), Protocol.PAD_RB, "RB", COL_PANEL_HI);
                addPad(w * 0.5f - dp(40), dp(30), dp(18), Protocol.PAD_BACK, "SEL", COL_PANEL_HI);
                addPad(w * 0.5f + dp(40), dp(30), dp(18), Protocol.PAD_START, "START", COL_PANEL_HI);
                addPad(lsCx, lsCy - lsR - dp(34), dp(20), Protocol.PAD_L3, "L3", COL_PANEL_HI);
                addPad(rsCx, rsCy - rsR - dp(34), dp(20), Protocol.PAD_R3, "R3", COL_PANEL_HI);
                dpadArea.set(w * 0.5f - dp(220), h - dp(240), w * 0.5f - dp(70), h - dp(90));
            } else {
                float ax = w * 0.5f + dp(60), ay = h - dp(160);
                addPad(ax, ay, cr, Protocol.PAD_A, "A", 0xFF2E7D4F);
                addPad(ax + dp(54), ay - dp(34), cr, Protocol.PAD_B, "B", 0xFF8E3B3B);
                addPad(ax - dp(54), ay - dp(34), cr, Protocol.PAD_X, "X", 0xFF2F5E8E);
                addPad(ax, ay - dp(68), cr, Protocol.PAD_Y, "Y", 0xFF8A7A2A);
                addPad(w * 0.5f - dp(56), dp(20), dp(20), Protocol.PAD_LB, "LB", COL_PANEL_HI);
                addPad(w * 0.5f + dp(56), dp(20), dp(20), Protocol.PAD_RB, "RB", COL_PANEL_HI);
                addPad(w * 0.5f - dp(26), dp(86), dp(17), Protocol.PAD_BACK, "SEL", COL_PANEL_HI);
                addPad(w * 0.5f + dp(26), dp(86), dp(17), Protocol.PAD_START, "START", COL_PANEL_HI);
                addPad(lsCx, lsCy - lsR - dp(30), dp(18), Protocol.PAD_L3, "L3", COL_PANEL_HI);
                addPad(rsCx, rsCy - rsR - dp(30), dp(18), Protocol.PAD_R3, "R3", COL_PANEL_HI);
                dpadArea.set(dp(20), h - dp(230), dp(160), h - dp(90));
            }
        }
    }

    private RoundBtn addAction(float cx, float cy, float r, int actionBit, String text, int color) {
        return addAction(cx, cy, r, actionBit, text, color, false);
    }

    private RoundBtn addAction(float cx, float cy, float r, int actionBit, String text, int color, boolean latch) {
        RoundBtn b = new RoundBtn(cx, cy, r, actionBit, 0, text, latch, color);
        buttons.add(b);
        return b;
    }

    private void addPad(float cx, float cy, float r, int padBit, String text, int color) {
        RoundBtn b = new RoundBtn(cx, cy, r, 0, padBit, text, false, color);
        buttons.add(b);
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
        if (t == T_BUTTON) {
            int idx = ptrIdx[slot];
            if (idx >= 0 && idx < buttons.size()) {
                RoundBtn b = buttons.get(idx);
                b.down = false;
                if (mode == Protocol.MODE_PROTANKI && b.actionBit != 0) {
                    heldKeys &= ~actionBitMask(b.actionBit);
                } else if (mode == Protocol.MODE_GAMEPAD && b.padBit != 0) {
                    heldKeys &= ~b.padBit;
                }
            }
        } else if (t == T_LMB) {
            heldMouseButtons &= ~Protocol.MOUSE_BTN_LEFT;
        } else if (t == T_RMB) {
            heldMouseButtons &= ~Protocol.MOUSE_BTN_RIGHT;
        } else if (t == T_WHEEL_UP) {
            wheelSentUp = false;
        } else if (t == T_WHEEL_DOWN) {
            wheelSentDown = false;
        } else if (t == T_LEFT_STICK || t == T_DYNAMIC_STICK) {
            leftStickX = 0; leftStickY = 0;
            // recompute if other finger still on stick
            for (int i = 0; i < MAX_PTR; i++) {
                if (i != slot && (ptrTarget[i] == T_LEFT_STICK || ptrTarget[i] == T_DYNAMIC_STICK)) updateStickFromPtr(i);
            }
        } else if (t == T_RIGHT_STICK) {
            rightStickX = 0; rightStickY = 0;
            for (int i = 0; i < MAX_PTR; i++) {
                if (i != slot && ptrTarget[i] == T_RIGHT_STICK) updateStickFromPtr(i);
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
        leftStickX = leftStickY = rightStickX = rightStickY = 0;
        heldKeys = 0; heldMouseButtons = 0; heldDpad = 0; trigLX = trigRX = 0;
        mouseAccumX = mouseAccumY = 0;
        for (int i = 0; i < buttons.size(); i++) buttons.get(i).down = false;
        pushState();
        invalidate();
    }

    /** Called by the activity when the link drops or the screen stops. */
    public void releaseAll() {
        // Reset view-side state without overwriting the service's freshly cleared input.
        for (int i = 0; i < MAX_PTR; i++) {
            ptrId[i] = -1; ptrTarget[i] = T_NONE; ptrIdx[i] = -1;
        }
        for (int i = 0; i < buttons.size(); i++) buttons.get(i).down = false;
        leftStickX = leftStickY = rightStickX = rightStickY = 0;
        heldKeys = 0; heldMouseButtons = 0; heldDpad = 0; trigLX = trigRX = 0;
        mouseAccumX = mouseAccumY = 0;
        wheelSentUp = false; wheelSentDown = false;
        invalidate();
    }

    private static int actionBitMask(int act) {
        return 1 << act;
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
                    pointerDown(slot, pid, x, y);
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
                pushState();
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

    private void pointerDown(int slot, int pid, float x, float y) {
        if (mode == Protocol.MODE_PROTANKI) {
            // Buttons first
            for (int i = 0; i < buttons.size(); i++) {
                RoundBtn b = buttons.get(i);
                if (!b.visible) continue;
                float dx = x - b.cx, dy = y - b.cy;
                if (dx * dx + dy * dy <= (b.r + dp(10)) * (b.r + dp(10))) {
                    ptrTarget[slot] = T_BUTTON;
                    ptrIdx[slot] = i;
                    b.down = true;
                    heldKeys |= actionBitMask(b.actionBit);
                    pushState();
                    invalidate();
                    return;
                }
            }
            // Left dynamic stick zone: left part of screen, below the top bar.
            float zoneW = w * 0.46f;
            if (x < zoneW && y > dp(46)) {
                ptrTarget[slot] = T_DYNAMIC_STICK;
                ptrIdx[slot] = 0;
                dynOriginX = x; dynOriginY = y;
                leftStickX = 0; leftStickY = 0;
                invalidate();
                return;
            }
            return;
        }
        if (mode == Protocol.MODE_MOUSE) {
            if (lmb.contains(x, y)) {
                ptrTarget[slot] = T_LMB;
                heldMouseButtons |= Protocol.MOUSE_BTN_LEFT;
                pushState(); invalidate(); return;
            }
            if (rmb.contains(x, y)) {
                ptrTarget[slot] = T_RMB;
                heldMouseButtons |= Protocol.MOUSE_BTN_RIGHT;
                pushState(); invalidate(); return;
            }
            if (wheelUp.contains(x, y)) {
                ptrTarget[slot] = T_WHEEL_UP;
                wheelSentUp = true;
                pushState(); invalidate(); return;
            }
            if (wheelDown.contains(x, y)) {
                ptrTarget[slot] = T_WHEEL_DOWN;
                wheelSentDown = true;
                pushState(); invalidate(); return;
            }
            if (padArea.contains(x, y)) {
                ptrTarget[slot] = T_PAD;
                ptrLastX[slot] = x; ptrLastY[slot] = y;
                invalidate();
                return;
            }
            return;
        }
        // Gamepad
        for (int i = 0; i < buttons.size(); i++) {
            RoundBtn b = buttons.get(i);
            float dx = x - b.cx, dy = y - b.cy;
            if (dx * dx + dy * dy <= (b.r + dp(10)) * (b.r + dp(10))) {
                ptrTarget[slot] = T_BUTTON;
                ptrIdx[slot] = i;
                b.down = true;
                if (b.padBit != 0) heldKeys |= b.padBit;
                pushState(); invalidate();
                return;
            }
        }
        if (mode == Protocol.MODE_GAMEPAD) {
            float dx = x - lsCx, dy = y - lsCy;
            if (dx * dx + dy * dy <= (lsR + dp(16)) * (lsR + dp(16)) && !dpadArea.contains(x, y)) {
                ptrTarget[slot] = T_LEFT_STICK;
                updateStickFromPtr(slot);
                pushState(); invalidate(); return;
            }
            dx = x - rsCx; dy = y - rsCy;
            if (dx * dx + dy * dy <= (rsR + dp(16)) * (rsR + dp(16))) {
                ptrTarget[slot] = T_RIGHT_STICK;
                updateStickFromPtr(slot);
                pushState(); invalidate(); return;
            }
            if (dpadArea.contains(x, y)) {
                ptrTarget[slot] = T_DPAD;
                updateDpad(x, y);
                pushState(); invalidate(); return;
            }
            if (trigL.contains(x, y)) {
                ptrTarget[slot] = T_TRIG_L;
                updateTrigger(slot, x, true);
                return;
            }
            if (trigR.contains(x, y)) {
                ptrTarget[slot] = T_TRIG_R;
                updateTrigger(slot, x, false);
                return;
            }
        }
    }

    private void pointerMove(int slot, float x, float y) {
        ptrX[slot] = x; ptrY[slot] = y;
        int t = ptrTarget[slot];
        if (t == T_DYNAMIC_STICK) {
            updateStickFromPtr(slot);
        } else if (t == T_LEFT_STICK || t == T_RIGHT_STICK) {
            updateStickFromPtr(slot);
        } else if (t == T_PAD) {
            float dx = x - ptrLastX[slot];
            float dy = y - ptrLastY[slot];
            // low-pass jitter filter: drop sub-pixel noise, keep responsive
            if (Math.abs(dx) < 0.6f && Math.abs(dy) < 0.6f) return;
            mouseAccumX += dx;
            mouseAccumY += dy;
            pushState();
        } else if (t == T_DPAD) {
            updateDpad(x, y);
        } else if (t == T_TRIG_L) {
            updateTrigger(slot, x, true);
        } else if (t == T_TRIG_R) {
            updateTrigger(slot, x, false);
        } else if (t == T_BUTTON && mode == Protocol.MODE_PROTANKI) {
            // slide off a hold button -> release it (prevents stuck keys)
            int i = ptrIdx[slot];
            if (i >= 0 && i < buttons.size()) {
                RoundBtn b = buttons.get(i);
                if (b.actionBit != 0 && !b.latch) {
                    float dx = x - b.cx, dy = y - b.cy;
                    boolean inside = dx * dx + dy * dy <= (b.r + dp(22)) * (b.r + dp(22));
                    if (inside && !b.down) {
                        b.down = true; heldKeys |= actionBitMask(b.actionBit); pushState();
                    } else if (!inside && b.down) {
                        b.down = false; heldKeys &= ~actionBitMask(b.actionBit); pushState();
                    }
                }
            }
        }
    }

    private void updateStickFromPtr(int slot) {
        int t = ptrTarget[slot];
        float x = ptrX[slot], y = ptrY[slot];
        float ox, oy, maxR;
        if (t == T_DYNAMIC_STICK) {
            ox = dynOriginX; oy = dynOriginY; maxR = dp(68);
        } else if (t == T_LEFT_STICK) {
            ox = lsCx; oy = lsCy; maxR = lsR;
        } else {
            ox = rsCx; oy = rsCy; maxR = rsR;
        }
        float dx = x - ox, dy = y - oy;
        float dist = (float) Math.sqrt(dx * dx + dy * dy);
        // deadzone + radial clamp
        float dz = maxR * 0.10f;
        float nx = 0, ny = 0;
        if (dist > dz) {
            float scale = Math.min(1.0f, (dist - dz) / (maxR - dz));
            float inv = dist > 0 ? 1.0f / dist : 0;
            nx = dx * inv * scale;
            ny = dy * inv * scale;
        }
        if (t == T_RIGHT_STICK) {
            rightStickX = nx; rightStickY = -ny;
        } else {
            leftStickX = nx; leftStickY = -ny;
        }
        pushState();
        invalidate();
    }

    private void updateDpad(float x, float y) {
        float cx = dpadArea.centerX(), cy = dpadArea.centerY();
        float dx = x - cx, dy = y - cy;
        float half = dpadArea.width() * 0.5f;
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

    private void updateTrigger(int slot, float x, boolean left) {
        float t = (x - trigL.left) / Math.max(1f, trigL.width());
        if (!left) t = (x - trigR.left) / Math.max(1f, trigR.width());
        t = clampf(t, 0f, 1f);
        if (left) trigLX = t; else trigRX = t;
        ptrTarget[slot] = left ? T_TRIG_L : T_TRIG_R;
        pushState();
        invalidate();
    }

    // ---------------- input pushing ----------------

    private ConnectionService svc() { return ConnectionService.instance(); }

    private void pushState() {
        ConnectionService s = svc();
        if (s == null) return;
        if (mode == Protocol.MODE_PROTANKI) {
            // Left stick acts as WASD: 4-way digital with small hysteresis.
            int keys = heldKeys;
            if (leftStickY > 0.35f) keys |= actionBitMask(KeyCodes.ACT_FORWARD);
            if (leftStickY < -0.35f) keys |= actionBitMask(KeyCodes.ACT_BACK);
            if (leftStickX > 0.35f) keys |= actionBitMask(KeyCodes.ACT_RIGHT);
            if (leftStickX < -0.35f) keys |= actionBitMask(KeyCodes.ACT_LEFT);
            s.setKeys(keys);
            s.setMove(0, 0);   // movement already encoded as keys (uses user's keymap)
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
        if (s == null) return;
        if (mode == Protocol.MODE_MOUSE) {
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
        // keep redrawing stick positions smoothly
        if (!connected) return;
        invalidate();
    }

    // ---------------- drawing ----------------

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        if (mode == Protocol.MODE_PROTANKI) drawProtanki(c);
        else if (mode == Protocol.MODE_MOUSE) drawMouse(c);
        else drawGamepad(c);
        if (!connected) {
            fill.setColor(0x66FF6B6B);
            label.setColor(0xFFFFFFFF);
            label.setTextSize(14f * density);
            c.drawRoundRect(new RectF(w * 0.5f - dp(120), h * 0.5f - dp(20), w * 0.5f + dp(120), h * 0.5f + dp(20)), dp(10), dp(10), fill);
            c.drawText("Нет подключения к ПК", w * 0.5f, h * 0.5f + dp(5), label);
        }
    }

    private void drawButton(Canvas c, RoundBtn b) {
        fill.setColor(b.down ? lighten(b.color) : b.color);
        c.drawCircle(b.cx, b.cy, b.r, fill);
        stroke.setColor(b.down ? COL_ACCENT : 0x66FFFFFF);
        c.drawCircle(b.cx, b.cy, b.r, stroke);
        label.setColor(COL_TEXT);
        label.setTextSize((b.r > dp(30) ? 12f : 10f) * density);
        float ty = b.cy + (b.r > dp(30) ? 4f : 3.5f) * density;
        c.drawText(b.text, b.cx, ty, label);
    }

    private static int lighten(int col) {
        int r = Math.min(255, ((col >> 16) & 0xFF) + 40);
        int g = Math.min(255, ((col >> 8) & 0xFF) + 40);
        int b = Math.min(255, (col & 0xFF) + 40);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private void drawStick(Canvas c, float cx, float cy, float r, float sx, float sy, String title) {
        fill.setColor(COL_PANEL);
        c.drawCircle(cx, cy, r, fill);
        stroke.setColor(0x66FFFFFF);
        c.drawCircle(cx, cy, r, stroke);
        stroke.setColor(0x33FFFFFF);
        c.drawCircle(cx, cy, r * 0.55f, stroke);
        float tx = cx + sx * (r - dp(14));
        float ty = cy - sy * (r - dp(14));
        float kr = Math.max(dp(20), r * 0.42f);
        fill.setColor(connected ? COL_ACCENT_DIM : 0x44FFFFFF);
        c.drawCircle(tx, ty, kr, fill);
        stroke.setColor(COL_ACCENT);
        c.drawCircle(tx, ty, kr, stroke);
        small.setColor(COL_TEXT_DIM);
        small.setTextSize(10f * density);
        c.drawText(title, cx, cy + r + dp(16), small);
    }

    private void drawProtanki(Canvas c) {
        // dynamic stick: draw a hint if no finger
        boolean stickActive = false;
        for (int i = 0; i < MAX_PTR; i++) if (ptrTarget[i] == T_DYNAMIC_STICK) { stickActive = true; break; }
        float ox = stickActive ? dynOriginX : lsCx + dp(20);
        float oy = stickActive ? dynOriginY : lsCy - dp(40);
        drawStick(c, ox, oy, dp(68), leftStickX, leftStickY, "Стик = W A S D");
        label.setColor(COL_TEXT_DIM);
        label.setTextSize(10f * density);
        c.drawText("Тяните палец в левой части экрана", w * 0.5f, h - dp(8), label);
        for (int i = 0; i < buttons.size(); i++) drawButton(c, buttons.get(i));
    }

    private void drawMouse(Canvas c) {
        // touchpad
        fill.setColor(COL_PANEL);
        c.drawRoundRect(padArea, dp(14), dp(14), fill);
        stroke.setColor(0x55FFFFFF);
        c.drawRoundRect(padArea, dp(14), dp(14), stroke);
        small.setColor(COL_TEXT_DIM);
        small.setTextSize(11f * density);
        c.drawText("СЕНСОРНАЯ ПАНЕЛЬ", padArea.centerX(), padArea.top + dp(22), small);
        label.setColor(COL_TEXT_DIM);
        label.setTextSize(10f * density);
        c.drawText("Движение = курсор, удержание = перетаскивание", padArea.centerX(), padArea.bottom - dp(16), label);
        // L/R buttons
        boolean ldown = (heldMouseButtons & Protocol.MOUSE_BTN_LEFT) != 0;
        boolean rdown = (heldMouseButtons & Protocol.MOUSE_BTN_RIGHT) != 0;
        fill.setColor(ldown ? 0xFF2E7D4F : COL_PANEL_HI);
        c.drawRoundRect(lmb, dp(16), dp(16), fill);
        stroke.setColor(0x66FFFFFF);
        c.drawRoundRect(lmb, dp(16), dp(16), stroke);
        big.setColor(COL_TEXT);
        c.drawText("ЛКМ", lmb.centerX(), lmb.centerY() + dp(6), big);
        fill.setColor(rdown ? 0xFF8E3B3B : COL_PANEL_HI);
        c.drawRoundRect(rmb, dp(16), dp(16), fill);
        c.drawRoundRect(rmb, dp(16), dp(16), stroke);
        c.drawText("ПКМ", rmb.centerX(), rmb.centerY() + dp(6), big);
        // wheel
        fill.setColor(wheelSentUp ? COL_ACCENT_DIM : COL_PANEL_HI);
        c.drawRoundRect(wheelUp, dp(8), dp(8), fill);
        fill.setColor(wheelSentDown ? COL_ACCENT_DIM : COL_PANEL_HI);
        c.drawRoundRect(wheelDown, dp(8), dp(8), fill);
        small.setColor(COL_TEXT);
        small.setTextSize(11f * density);
        c.drawText("Колесо ▲", wheelUp.centerX(), wheelUp.centerY() + dp(4), small);
        c.drawText("Колесо ▼", wheelDown.centerX(), wheelDown.centerY() + dp(4), small);
        // cursor indicator dot
        fill.setColor(COL_ACCENT);
        c.drawCircle(padArea.centerX(), padArea.centerY(), dp(4), fill);
    }

    private void drawGamepad(Canvas c) {
        // triggers
        fill.setColor(COL_PANEL);
        c.drawRoundRect(trigL, dp(12), dp(12), fill);
        fill.setColor(blend(COL_PANEL, COL_ACCENT, trigLX));
        RectF tl = new RectF(trigL.left, trigL.bottom - trigL.height() * trigLX, trigL.right, trigL.bottom);
        c.drawRoundRect(tl, dp(12), dp(12), fill);
        stroke.setColor(0x66FFFFFF);
        c.drawRoundRect(trigL, dp(12), dp(12), stroke);
        fill.setColor(COL_PANEL);
        c.drawRoundRect(trigR, dp(12), dp(12), fill);
        fill.setColor(blend(COL_PANEL, COL_ACCENT, trigRX));
        RectF tr = new RectF(trigR.left, trigR.bottom - trigR.height() * trigRX, trigR.right, trigR.bottom);
        c.drawRoundRect(tr, dp(12), dp(12), fill);
        c.drawRoundRect(trigR, dp(12), dp(12), stroke);
        label.setColor(COL_TEXT);
        label.setTextSize(11f * density);
        c.drawText("LT", trigL.centerX(), trigL.top - dp(4), label);
        c.drawText("RT", trigR.centerX(), trigR.top - dp(4), label);

        drawStick(c, lsCx, lsCy, lsR, leftStickX, leftStickY, "Левый стик");
        drawStick(c, rsCx, rsCy, rsR, rightStickX, rightStickY, "Правый стик");

        // D-pad cross
        fill.setColor(0xFF1B2228);
        c.drawRoundRect(dpadArea, dp(14), dp(14), fill);
        stroke.setColor(0x55FFFFFF);
        c.drawRoundRect(dpadArea, dp(14), dp(14), stroke);
        float cx = dpadArea.centerX(), cy = dpadArea.centerY();
        float arm = dpadArea.width() * 0.22f, len = dpadArea.width() * 0.34f;
        int[] dirs = {Protocol.DPAD_UP, Protocol.DPAD_DOWN, Protocol.DPAD_LEFT, Protocol.DPAD_RIGHT};
        for (int i = 0; i < 4; i++) {
            boolean on = (heldDpad & dirs[i]) != 0;
            fill.setColor(on ? COL_ACCENT_DIM : COL_PANEL_HI);
            RectF r = new RectF();
            if (i == 0) r.set(cx - arm, cy - len, cx + arm, cy - arm * 0.2f);
            else if (i == 1) r.set(cx - arm, cy + arm * 0.2f, cx + arm, cy + len);
            else if (i == 2) r.set(cx - len, cy - arm, cx - arm * 0.2f, cy + arm);
            else r.set(cx + arm * 0.2f, cy - arm, cx + len, cy + arm);
            c.drawRoundRect(r, dp(6), dp(6), fill);
            stroke.setColor(0x66FFFFFF);
            c.drawRoundRect(r, dp(6), dp(6), stroke);
        }
        for (int i = 0; i < buttons.size(); i++) drawButton(c, buttons.get(i));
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
}
