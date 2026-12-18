package com.geck.remote;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Full-screen remote control surface. Landscape is the primary orientation
 * (no orientation lock: the layout adapts to both).
 */
public class RemoteActivity extends Activity implements ConnectionService.Observer {
    private RemoteView remote;
    private TextView statusBar, modeChip, backChip, sensChip;
    private DeviceConfig cfg;
    private boolean finishedForDisconnect = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = DeviceConfig.get(this);
        Ui.applyWindow(this, true);
        Ui.immersive(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF12161A);

        remote = new RemoteView(this);
        remote.setSensitivity(cfg.sensitivity());
        int m = cfg.mode();
        ConnectionService svc = ConnectionService.instance();
        if (svc != null && svc.state() == ConnectionService.ST_READY) m = svc.currentMode();
        remote.setMode(m);
        root.addView(remote, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Top overlay bar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));

        statusBar = Ui.text(this, "Подключение…", 13f, Ui.TEXT, true);
        statusBar.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        statusBar.setBackground(Ui.pill(0xB01A222B, 0xFF2C3A48, this));
        bar.addView(statusBar);

        View gap = new View(this);
        bar.addView(gap, Ui.lpm(0, 1, 1f));

        sensChip = chip("Чувств. " + cfg.sensitivity() + "%", Ui.BLUE, new View.OnClickListener() {
            public void onClick(View v) { cycleSensitivity(); }
        });
        bar.addView(sensChip);

        modeChip = chip("Режим", Ui.ACCENT, new View.OnClickListener() {
            public void onClick(View v) { cycleMode(); }
        });
        LinearLayout.LayoutParams mp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mp.leftMargin = Ui.dp(this, 8);
        bar.addView(modeChip, mp);

        backChip = chip("Выход", Ui.TEXT_DIM, new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        LinearLayout.LayoutParams bp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.leftMargin = Ui.dp(this, 8);
        bar.addView(backChip, bp);

        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.TOP;
        root.addView(bar, barLp);

        setContentView(root);
        updateModeChip();
    }

    private TextView chip(String text, int color, View.OnClickListener l) {
        TextView t = Ui.text(this, text, 12f, color, true);
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        t.setBackground(Ui.pill(0xB01A222B, 0xFF2C3A48, this));
        t.setClickable(true);
        t.setOnClickListener(l);
        return t;
    }

    private void updateModeChip() {
        int m = remote.getMode();
        if (m == Protocol.MODE_PROTANKI) modeChip.setText("ProTanki");
        else if (m == Protocol.MODE_MOUSE) modeChip.setText("Мышь");
        else modeChip.setText("Геймпад");
        boolean mouse = m == Protocol.MODE_MOUSE;
        sensChip.setVisibility(mouse ? View.VISIBLE : View.GONE);
    }

    private void cycleMode() {
        int m = remote.getMode();
        int next = m == Protocol.MODE_PROTANKI ? Protocol.MODE_MOUSE : (m == Protocol.MODE_MOUSE ? Protocol.MODE_GAMEPAD : Protocol.MODE_PROTANKI);
        remote.setMode(next);
        cfg.setMode(next);
        ConnectionService s = ConnectionService.instance();
        if (s != null) {
            s.releaseAllInput();
            s.setMode(next);
        }
        updateModeChip();
    }

    private void cycleSensitivity() {
        int v = cfg.sensitivity();
        v += 25;
        if (v > 300) v = 25;
        cfg.setSensitivity(v);
        remote.setSensitivity(v);
        sensChip.setText("Чувств. " + v + "%");
    }

    @Override
    protected void onResume() {
        super.onResume();
        Ui.immersive(this);
        ConnectionService.addObserver(this);
        ConnectionService s = ConnectionService.instance();
        boolean ready = s != null && s.state() == ConnectionService.ST_READY;
        remote.setConnected(ready);
        if (s != null) {
            int m = cfg.mode();
            if (s.currentMode() != m) {
                remote.setMode(m);
                updateModeChip();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        ConnectionService.removeObserver(this);
        remote.releaseAll();
        ConnectionService s = ConnectionService.instance();
        if (s != null) s.releaseAllInput();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) Ui.immersive(this);
    }

    @Override
    public void onBackPressed() {
        finish();
    }

    @Override
    public void onConnState(int state, String host, int port, String message, int failReason, int rtt) {
        final int st = state;
        final String msg = message;
        final int r = rtt;
        runOnUiThread(new Runnable() {
            public void run() {
                boolean ready = st == ConnectionService.ST_READY;
                remote.setConnected(ready);
                if (ready) {
                    statusBar.setText("● " + (r > 0 ? r + " мс" : "Подключено"));
                    statusBar.setTextColor(Ui.ACCENT);
                } else if (st == ConnectionService.ST_FAILED) {
                    remote.releaseAll();
                    statusBar.setText("✕ " + msg);
                    statusBar.setTextColor(0xFFD8DEE4);
                    statusBar.setBackground(Ui.pill(0xD03A1E20, Ui.DANGER, RemoteActivity.this));
                    if (!finishedForDisconnect) {
                        finishedForDisconnect = true;
                        showFailure(msg);
                    }
                } else {
                    remote.releaseAll();
                    statusBar.setText(msg);
                    statusBar.setTextColor(Ui.WARN);
                }
            }
        });
    }

    @Override
    public void onServerStatus(final int level, final String text) {
        if (text == null || text.length() == 0) return;
        runOnUiThread(new Runnable() {
            public void run() {
                if (isFinishing()) return;
                new android.app.AlertDialog.Builder(RemoteActivity.this)
                        .setTitle(level == 1 ? "Сообщение с ПК" : "ПК")
                        .setMessage(text)
                        .setPositiveButton("Понятно", null)
                        .show();
            }
        });
    }

    private void showFailure(String msg) {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Соединение потеряно")
                .setMessage(msg + "\n\nВсе зажатые кнопки отпущены. Вернуться к экрану подключения?")
                .setPositiveButton("К подключению", new android.content.DialogInterface.OnClickListener() {
                    public void onClick(android.content.DialogInterface d, int w) {
                        Intent i = new Intent(RemoteActivity.this, MainActivity.class);
                        i.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        startActivity(i);
                        finish();
                    }
                })
                .setNegativeButton("Остаться", null)
                .setCancelable(true)
                .show();
    }
}
