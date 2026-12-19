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
 *
 * Includes "Настроить" (layout edit mode): drag any control to move it, use
 * «− / +» to resize the selected control and «Все: − / +» for the global size.
 */
public class RemoteActivity extends Activity implements ConnectionService.Observer, RemoteView.LayoutListener {
    private RemoteView remote;
    private TextView statusBar, modeChip, backChip, sensChip, editChip, globalSizeChip;
    private LinearLayout editBar;
    private TextView editSelected, selSizeLabel, globalSizeLabel;
    private DeviceConfig cfg;
    private boolean finishedForDisconnect = false;
    private final android.os.Handler rttHandler = new android.os.Handler();
    private final Runnable rttUpdater = new Runnable() {
        public void run() {
            ConnectionService s = ConnectionService.instance();
            if (s != null && s.state() == ConnectionService.ST_READY && statusBar != null) {
                int rtt = s.lastRttMs();
                if (rtt > 0) {
                    statusBar.setText("● " + rtt + " мс");
                    statusBar.setTextColor(Ui.ACCENT);
                }
            }
            if (!isFinishing()) rttHandler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = DeviceConfig.get(this);
        Ui.applyWindow(this, true);
        Ui.immersive(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0A0F14);

        remote = new RemoteView(this);
        remote.setSensitivity(cfg.sensitivity());
        int m = cfg.mode();
        ConnectionService svc = ConnectionService.instance();
        if (svc != null && svc.state() == ConnectionService.ST_READY) m = svc.currentMode();
        remote.setMode(m);
        remote.setLayoutListener(this);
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

        editChip = chip("Настроить", Ui.TEXT_DIM, new View.OnClickListener() {
            public void onClick(View v) { toggleEditMode(); }
        });
        LinearLayout.LayoutParams ep = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ep.leftMargin = Ui.dp(this, 8);
        bar.addView(editChip, ep);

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

        // Layout edit panel (bottom overlay, visible only in edit mode): two rows
        editBar = new LinearLayout(this);
        editBar.setOrientation(LinearLayout.VERTICAL);
        editBar.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        editBar.setBackground(Ui.round(0xF21A2430, 0xFF2C3A48, 16, this));
        editBar.setVisibility(View.GONE);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        globalSizeChip = editButton("Все −", new View.OnClickListener() {
            public void onClick(View v) { remote.adjustGlobalScale(-5); }
        });
        row1.addView(globalSizeChip);
        globalSizeLabel = Ui.text(this, "100%", 13f, Ui.ACCENT, true);
        globalSizeLabel.setGravity(Gravity.CENTER);
        globalSizeLabel.setMinWidth(Ui.dp(this, 46));
        row1.addView(globalSizeLabel);
        TextView gPlus = editButton("Все +", new View.OnClickListener() {
            public void onClick(View v) { remote.adjustGlobalScale(5); }
        });
        row1.addView(gPlus);

        View sp = new View(this);
        row1.addView(sp, Ui.lpm(0, 1, 1f));

        TextView resetChip = editButton("Сброс", new View.OnClickListener() {
            public void onClick(View v) { remote.resetLayout(); }
        });
        LinearLayout.LayoutParams rlp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = Ui.dp(this, 8);
        row1.addView(resetChip, rlp);

        TextView doneChip = editButton("Готово", new View.OnClickListener() {
            public void onClick(View v) { toggleEditMode(); }
        });
        doneChip.setTextColor(Ui.ACCENT);
        LinearLayout.LayoutParams dlp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = Ui.dp(this, 6);
        row1.addView(doneChip, dlp);
        editBar.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams r2p = Ui.matchWrap(0, 0);
        r2p.topMargin = Ui.dp(this, 8);
        editBar.addView(row2, r2p);

        editSelected = Ui.text(this, "Коснитесь элемента", 12f, Ui.TEXT_DIM, false);
        editSelected.setSingleLine(true);
        editSelected.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row2.addView(editSelected, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView selMinus = editButton("−", new View.OnClickListener() {
            public void onClick(View v) { remote.adjustSelectedScale(-10); }
        });
        LinearLayout.LayoutParams smp = Ui.lp(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        smp.leftMargin = Ui.dp(this, 8);
        row2.addView(selMinus, smp);
        selSizeLabel = Ui.text(this, "—", 13f, Ui.TEXT, true);
        selSizeLabel.setGravity(Gravity.CENTER);
        selSizeLabel.setMinWidth(Ui.dp(this, 44));
        row2.addView(selSizeLabel);
        TextView selPlus = editButton("+", new View.OnClickListener() {
            public void onClick(View v) { remote.adjustSelectedScale(10); }
        });
        row2.addView(selPlus);

        FrameLayout.LayoutParams elp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.gravity = Gravity.BOTTOM;
        elp.setMargins(Ui.dp(this, 8), 0, Ui.dp(this, 8), Ui.dp(this, 8));
        root.addView(editBar, elp);
        editBar.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            public void onLayoutChange(View v, int l, int t, int r, int b, int ol, int ot, int or, int ob) {
                int hgt = b - t;
                if (hgt > 0) remote.setEditPanelHeight(hgt);
            }
        });

        setContentView(root);
        updateModeChip();
    }

    private TextView editButton(String text, View.OnClickListener l) {
        TextView t = Ui.text(this, text, 13f, Ui.TEXT, true);
        t.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        t.setBackground(Ui.round(0xFF243040, 0xFF2C3A48, 10, this));
        t.setClickable(true);
        t.setOnClickListener(l);
        return t;
    }

    private TextView chip(String text, int color, View.OnClickListener l) {
        TextView t = Ui.text(this, text, 12f, color, true);
        t.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 8));
        t.setBackground(Ui.pill(0xB01A222B, 0xFF2C3A48, this));
        t.setClickable(true);
        t.setOnClickListener(l);
        return t;
    }

    private void toggleEditMode() {
        boolean on = !remote.isEditMode();
        remote.setEditMode(on);
        editBar.setVisibility(on ? View.VISIBLE : View.GONE);
        editChip.setText(on ? "Готово" : "Настроить");
        editChip.setTextColor(on ? Ui.ACCENT : Ui.TEXT_DIM);
        modeChip.setVisibility(on ? View.GONE : View.VISIBLE);
        sensChip.setVisibility(on ? View.GONE : (remote.getMode() == Protocol.MODE_MOUSE ? View.VISIBLE : View.GONE));
        if (on) {
            ConnectionService s = ConnectionService.instance();
            if (s != null) s.releaseAllInput();
            remote.releaseAll();
        }
        onLayoutChanged();
    }

    private void updateModeChip() {
        int m = remote.getMode();
        if (m == Protocol.MODE_PROTANKI) modeChip.setText("ProTanki");
        else if (m == Protocol.MODE_MOUSE) modeChip.setText("Мышь");
        else modeChip.setText("Геймпад");
        boolean mouse = m == Protocol.MODE_MOUSE;
        sensChip.setVisibility(mouse && !remote.isEditMode() ? View.VISIBLE : View.GONE);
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
        onLayoutChanged();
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
        rttHandler.removeCallbacks(rttUpdater);
        rttHandler.post(rttUpdater);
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
        rttHandler.removeCallbacks(rttUpdater);
        remote.setEditMode(false);
        editBar.setVisibility(View.GONE);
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
        if (remote.isEditMode()) {
            toggleEditMode();
            return;
        }
        finish();
    }

    /** RemoteView reports selection / size changes here. */
    @Override
    public void onLayoutChanged() {
        final String name = remote.selectedName();
        final int selPct = remote.selectedScalePercent();
        final int globPct = remote.globalScalePercent();
        runOnUiThread(new Runnable() {
            public void run() {
                if (editBar == null) return;
                globalSizeLabel.setText(globPct + "%");
                if (name == null) {
                    selSizeLabel.setText("—");
                    editSelected.setText("Коснитесь элемента и перетащите его");
                } else {
                    selSizeLabel.setText(selPct + "%");
                    editSelected.setText("Выбрано: " + name);
                }
            }
        });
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
