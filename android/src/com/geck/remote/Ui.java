package com.geck.remote;

import android.app.Activity;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small UI helpers: colors, rounded backgrounds, text styles, edge-to-edge setup. */
final class Ui {
    static final int BG = 0xFF10151B;
    static final int CARD = 0xFF1A222B;
    static final int CARD_HI = 0xFF232E3A;
    static final int STROKE = 0xFF2C3A48;
    static final int TEXT = 0xFFE8EFF5;
    static final int TEXT_DIM = 0xFF93A3B3;
    static final int ACCENT = 0xFF3DDC97;
    static final int ACCENT_DARK = 0xFF1E7A55;
    static final int WARN = 0xFFFFB454;
    static final int DANGER = 0xFFFF6B6B;
    static final int BLUE = 0xFF4FA8FF;

    private Ui() {}

    static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    static GradientDrawable round(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(radiusDp * c.getResources().getDisplayMetrics().density);
        if (stroke != 0) g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    static GradientDrawable pill(int fill, int stroke, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(999 * c.getResources().getDisplayMetrics().density);
        if (stroke != 0) g.setStroke(Math.max(1, dp(c, 1)), stroke);
        return g;
    }

    static TextView text(Context c, String s, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    static TextView button(Context c, String label, int fill, int textColor) {
        TextView b = text(c, label, 16f, textColor, true);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(c, 18), dp(c, 14), dp(c, 18), dp(c, 14));
        b.setBackground(round(fill, 0, 12, c));
        b.setClickable(true);
        b.setFocusable(true);
        b.setMinHeight(dp(c, 52));
        return b;
    }

    static LinearLayout.LayoutParams lp(int w, int h) {
        return new LinearLayout.LayoutParams(w, h);
    }

    static LinearLayout.LayoutParams lpm(int w, int h, float weight) {
        return new LinearLayout.LayoutParams(w, h, weight);
    }

    static LinearLayout.LayoutParams matchWrap(int marginH, int marginV) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.setMargins(marginH, marginV, marginH, marginV);
        return p;
    }

    static View spacer(Context c, int hDp) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(c, hDp)));
        return v;
    }

    /** Full-screen dark window with dark status/nav bars (API 21+). */
    static void applyWindow(Activity a, boolean fullscreen) {
        Window w = a.getWindow();
        w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        w.setStatusBarColor(Color.parseColor("#0D1218"));
        w.setNavigationBarColor(Color.parseColor("#0D1218"));
        if (fullscreen) {
            w.setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
    }

    static void immersive(Activity a) {
        Window w = a.getWindow();
        View decor = w.getDecorView();
        decor.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LOW_PROFILE
                | View.SYSTEM_UI_FLAG_FULLSCREEN
                | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
    }

    static String deviceName() {
        String m = Build.MANUFACTURER == null ? "Android" : Build.MANUFACTURER;
        String d = Build.MODEL == null ? "" : Build.MODEL;
        String s = (m + " " + d).trim();
        if (s.length() > 40) s = s.substring(0, 40);
        if (s.length() == 0) s = "Android";
        return s;
    }
}
