package com.geck.remote;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Settings: ProTanki key remapping (sent to the PC immediately on change),
 * mouse sensitivity, and reset to defaults.
 */
public class SettingsActivity extends Activity {
    private DeviceConfig cfg;
    private final int[] map = new int[KeyCodes.ACTION_COUNT];
    private final TextView[] valueViews = new TextView[KeyCodes.ACTION_COUNT];
    private TextView sensLabel;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = DeviceConfig.get(this);
        Ui.applyWindow(this, false);
        cfg.keymap(map);
        buildUi();
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 16), Ui.dp(this, 24));
        scroll.addView(root);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(this, "Настройки", 24f, Ui.TEXT, true);
        head.addView(title, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView done = Ui.text(this, "Готово", 15f, Ui.ACCENT, true);
        done.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 8));
        done.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { finish(); }
        });
        head.addView(done);
        root.addView(head);

        // Mouse sensitivity card
        LinearLayout scard = card(root);
        TextView st = Ui.text(this, "Мышь", 16f, Ui.TEXT, true);
        scard.addView(st);
        LinearLayout sensRow = new LinearLayout(this);
        sensRow.setGravity(Gravity.CENTER_VERTICAL);
        sensRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView sl = Ui.text(this, "Чувствительность", 14f, Ui.TEXT, false);
        sensRow.addView(sl, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView minus = Ui.text(this, "−", 26f, Ui.TEXT, true);
        minus.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 8));
        sensLabel = Ui.text(this, cfg.sensitivity() + "%", 15f, Ui.BLUE, true);
        sensLabel.setMinWidth(Ui.dp(this, 64));
        sensLabel.setGravity(Gravity.CENTER);
        TextView plus = Ui.text(this, "+", 26f, Ui.TEXT, true);
        plus.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 8));
        sensRow.addView(minus);
        sensRow.addView(sensLabel);
        sensRow.addView(plus);
        scard.addView(sensRow, Ui.matchWrap(0, Ui.dp(this, 6)));
        minus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { sens(-10); }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { sens(10); }
        });

        // Keymap card
        LinearLayout kcard = card(root);
        TextView kt = Ui.text(this, "Раскладка ProTanki", 16f, Ui.TEXT, true);
        kcard.addView(kt);
        TextView ks = Ui.text(this, "Нажмите на действие, чтобы выбрать клавишу. Изменения сразу отправляются на ПК (если подключено).", 12f, Ui.TEXT_DIM, false);
        LinearLayout.LayoutParams ksp = Ui.matchWrap(0, Ui.dp(this, 6));
        ksp.topMargin = Ui.dp(this, 4);
        kcard.addView(ks, ksp);

        for (int a = 0; a < KeyCodes.ACTION_COUNT; a++) {
            final int action = a;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 10));
            row.setBackground(Ui.round(Ui.CARD_HI, 0, 10, this));
            LinearLayout.LayoutParams rp = Ui.matchWrap(0, Ui.dp(this, 3));
            rp.topMargin = Ui.dp(this, 6);
            TextView name = Ui.text(this, KeyCodes.ACTION_NAMES_RU[a], 14f, Ui.TEXT, false);
            row.addView(name, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView val = Ui.text(this, KeyCodes.labelOf(map[a]), 14f, Ui.BLUE, true);
            val.setPadding(Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4));
            val.setMinWidth(Ui.dp(this, 80));
            val.setGravity(Gravity.CENTER);
            val.setBackground(Ui.round(0xFF141B22, Ui.STROKE, 8, this));
            row.addView(val);
            valueViews[a] = val;
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { pickKey(action); }
            });
            kcard.addView(row, rp);
        }

        TextView reset = Ui.button(this, "Сбросить раскладку и чувствительность", Ui.CARD_HI, Ui.TEXT);
        LinearLayout.LayoutParams rlp = Ui.matchWrap(0, Ui.dp(this, 14));
        rlp.topMargin = Ui.dp(this, 14);
        root.addView(reset, rlp);
        reset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                int[] def = KeyCodes.defaultMap();
                System.arraycopy(def, 0, map, 0, map.length);
                cfg.resetKeymap();
                cfg.setSensitivity(100);
                sensLabel.setText("100%");
                refreshValues();
                ConnectionService s = ConnectionService.instance();
                if (s != null) s.pushKeymap(map);
            }
        });

        setContentView(scroll);
    }

    private LinearLayout card(LinearLayout root) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(Ui.round(Ui.CARD, Ui.STROKE, 16, this));
        c.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        LinearLayout.LayoutParams p = Ui.matchWrap(0, Ui.dp(this, 8));
        p.topMargin = Ui.dp(this, 12);
        root.addView(c, p);
        return c;
    }

    private void sens(int delta) {
        int v = Math.max(25, Math.min(300, cfg.sensitivity() + delta));
        cfg.setSensitivity(v);
        sensLabel.setText(v + "%");
    }

    private void refreshValues() {
        for (int a = 0; a < KeyCodes.ACTION_COUNT; a++) {
            valueViews[a].setText(KeyCodes.labelOf(map[a]));
        }
    }

    private void pickKey(final int action) {
        final CharSequence[] labels = new CharSequence[KeyCodes.IDS.length];
        for (int i = 0; i < labels.length; i++) labels[i] = KeyCodes.LABELS_RU[i];
        new AlertDialog.Builder(this)
                .setTitle("Клавиша для: " + KeyCodes.ACTION_NAMES_RU[action])
                .setItems(labels, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        map[action] = which;
                        cfg.setKeymap(map);
                        refreshValues();
                        ConnectionService s = ConnectionService.instance();
                        if (s != null) s.pushKeymap(map);
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }
}
