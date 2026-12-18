package com.geck.remote;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Entry screen: connect to the PC (scan QR or type address + code),
 * pick the control profile and see the live connection status.
 */
public class MainActivity extends Activity implements ConnectionService.Observer {
    private DeviceConfig cfg;
    private EditText hostEdit, portEdit, codeEdit;
    private TextView statusPill, statusDetail, connectBtn, scanBtn, modeName, sensLabel, recentBtn;
    private LinearLayout recentBox;
    private LinearLayout modeRow;
    private int selectedMode = Protocol.MODE_PROTANKI;
    private boolean remoteOpen = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        cfg = DeviceConfig.get(this);
        Ui.applyWindow(this, false);
        buildUi();
        loadFields();
        handleIntent(getIntent());
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission("android.permission.POST_NOTIFICATIONS") != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            try {
                requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, 21);
            } catch (Exception ignored) { }
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent in) {
        if (in == null) return;
        String data = in.getStringExtra("qr");
        if (data != null && data.length() > 0) applyQr(data);
        if (in.getBooleanExtra("autoconnect", false)) doConnect();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ConnectionService.addObserver(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        ConnectionService.removeObserver(this);
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18));
        scroll.addView(root);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        TextView logo = Ui.text(this, "Geck Remote", 26f, Ui.TEXT, true);
        header.addView(logo, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView settings = Ui.text(this, "⚙ Настройки", 15f, Ui.BLUE, true);
        settings.setPadding(Ui.dp(this, 10), Ui.dp(this, 8), Ui.dp(this, 10), Ui.dp(this, 8));
        settings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(MainActivity.this, SettingsActivity.class)); }
        });
        header.addView(settings);
        root.addView(header);

        TextView sub = Ui.text(this, "Пульт для Windows-ПК: ProTanki, мышь и виртуальный геймпад по Wi-Fi", 13f, Ui.TEXT_DIM, false);
        root.addView(sub, Ui.matchWrap(0, Ui.dp(this, 4)));

        // Status card
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.round(Ui.CARD, Ui.STROKE, 16, this));
        card.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        LinearLayout.LayoutParams cp = Ui.matchWrap(0, Ui.dp(this, 12));
        cp.topMargin = Ui.dp(this, 14);
        root.addView(card, cp);

        LinearLayout stRow = new LinearLayout(this);
        stRow.setOrientation(LinearLayout.HORIZONTAL);
        stRow.setGravity(Gravity.CENTER_VERTICAL);
        statusPill = Ui.text(this, "Не подключено", 14f, Ui.TEXT, true);
        statusPill.setPadding(Ui.dp(this, 12), Ui.dp(this, 6), Ui.dp(this, 12), Ui.dp(this, 6));
        statusPill.setBackground(Ui.pill(Ui.CARD_HI, Ui.STROKE, this));
        stRow.addView(statusPill);
        card.addView(stRow);

        statusDetail = Ui.text(this, "Отсканируйте QR-код на экране ПК или введите адрес вручную.", 13f, Ui.TEXT_DIM, false);
        LinearLayout.LayoutParams dp1 = Ui.matchWrap(0, Ui.dp(this, 8));
        dp1.topMargin = Ui.dp(this, 8);
        card.addView(statusDetail, dp1);

        // Connect methods
        scanBtn = Ui.button(this, "📷  Сканировать QR-код на ПК", Ui.ACCENT_DARK, 0xFFFFFFFF);
        LinearLayout.LayoutParams bp = Ui.matchWrap(0, 0);
        bp.topMargin = Ui.dp(this, 14);
        root.addView(scanBtn, bp);
        scanBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { startActivity(new Intent(MainActivity.this, ScanActivity.class)); }
        });

        TextView manualTitle = Ui.text(this, "Или вручную", 14f, Ui.TEXT_DIM, true);
        LinearLayout.LayoutParams mt = Ui.matchWrap(0, 0);
        mt.topMargin = Ui.dp(this, 18);
        root.addView(manualTitle, mt);

        hostEdit = field("IP-адрес ПК, например 192.168.1.50", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        root.addView(hostEdit, Ui.matchWrap(0, Ui.dp(this, 4)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        portEdit = field("Порт (47891)", InputType.TYPE_CLASS_NUMBER);
        codeEdit = field("Код из 8 цифр", InputType.TYPE_CLASS_NUMBER);
        LinearLayout.LayoutParams pp = Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.42f);
        pp.rightMargin = Ui.dp(this, 8);
        row.addView(portEdit, pp);
        row.addView(codeEdit, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.58f));
        root.addView(row, Ui.matchWrap(0, Ui.dp(this, 4)));

        connectBtn = Ui.button(this, "Подключиться", Ui.ACCENT, 0xFF07130E);
        LinearLayout.LayoutParams cb = Ui.matchWrap(0, 0);
        cb.topMargin = Ui.dp(this, 10);
        root.addView(connectBtn, cb);
        connectBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (ConnectionService.instance() != null &&
                        (ConnectionService.instance().state() == ConnectionService.ST_READY ||
                         ConnectionService.instance().state() == ConnectionService.ST_CONNECTING ||
                         ConnectionService.instance().state() == ConnectionService.ST_HANDSHAKING)) {
                    ConnectionService.instance().sendByeAndDisconnect();
                } else {
                    doConnect();
                }
            }
        });

        // Recent targets
        recentBox = new LinearLayout(this);
        recentBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(recentBox, Ui.matchWrap(0, Ui.dp(this, 6)));

        // Mode card
        LinearLayout mcard = new LinearLayout(this);
        mcard.setOrientation(LinearLayout.VERTICAL);
        mcard.setBackground(Ui.round(Ui.CARD, Ui.STROKE, 16, this));
        mcard.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        LinearLayout.LayoutParams mp = Ui.matchWrap(0, Ui.dp(this, 12));
        mp.topMargin = Ui.dp(this, 18);
        root.addView(mcard, mp);

        TextView mtitle = Ui.text(this, "Режим управления", 17f, Ui.TEXT, true);
        mcard.addView(mtitle);
        TextView msub = Ui.text(this, "Переключается и во время игры — кнопка «Режим» на экране пульта.", 12f, Ui.TEXT_DIM, false);
        mcard.addView(msub, Ui.matchWrap(0, Ui.dp(this, 4)));

        modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams mrw = Ui.matchWrap(0, 0);
        mrw.topMargin = Ui.dp(this, 10);
        mcard.addView(modeRow, mrw);
        addModeChip("ProTanki\n(клавиши)", Protocol.MODE_PROTANKI);
        addModeChip("Мышь", Protocol.MODE_MOUSE);
        addModeChip("Геймпад", Protocol.MODE_GAMEPAD);

        modeName = Ui.text(this, "", 13f, Ui.TEXT_DIM, false);
        LinearLayout.LayoutParams mn = Ui.matchWrap(0, Ui.dp(this, 8));
        mn.topMargin = Ui.dp(this, 10);
        mcard.addView(modeName, mn);

        // Sensitivity (mouse mode)
        LinearLayout sensRow = new LinearLayout(this);
        sensRow.setOrientation(LinearLayout.HORIZONTAL);
        sensRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView sl = Ui.text(this, "Чувствительность мыши", 14f, Ui.TEXT, false);
        sensRow.addView(sl, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView minus = Ui.text(this, "−", 24f, Ui.TEXT, true);
        minus.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 8));
        TextView plus = Ui.text(this, "+", 24f, Ui.TEXT, true);
        plus.setPadding(Ui.dp(this, 14), Ui.dp(this, 4), Ui.dp(this, 14), Ui.dp(this, 8));
        sensLabel = Ui.text(this, "100%", 15f, Ui.BLUE, true);
        sensLabel.setMinWidth(Ui.dp(this, 56));
        sensLabel.setGravity(Gravity.CENTER);
        sensRow.addView(minus);
        sensRow.addView(sensLabel);
        sensRow.addView(plus);
        LinearLayout.LayoutParams srp = Ui.matchWrap(0, 0);
        srp.topMargin = Ui.dp(this, 12);
        mcard.addView(sensRow, srp);
        minus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { changeSens(-10); }
        });
        plus.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { changeSens(10); }
        });

        // Help card
        LinearLayout help = new LinearLayout(this);
        help.setOrientation(LinearLayout.VERTICAL);
        help.setBackground(Ui.round(Ui.CARD, Ui.STROKE, 16, this));
        help.setPadding(Ui.dp(this, 16), Ui.dp(this, 14), Ui.dp(this, 16), Ui.dp(this, 14));
        LinearLayout.LayoutParams hp = Ui.matchWrap(0, Ui.dp(this, 12));
        hp.topMargin = Ui.dp(this, 14);
        root.addView(help, hp);
        TextView htitle = Ui.text(this, "Подключение защищено шифрованием", 15f, Ui.ACCENT, true);
        help.addView(htitle);
        TextView hbody = Ui.text(this,
                "Соединение идёт напрямую телефон ↔ ПК по вашей Wi-Fi сети, без интернета и аккаунтов. " +
                "Ключи обмена — X25519, трафик шифруется ChaCha20-Poly1305 с проверкой целостности.\n\n" +
                "Если ПК не отвечает: проверьте, что окно Geck Remote открыто, телефон в той же сети, " +
                "а в брандмауэре Windows разрешён порт 47891 (кнопка в окне ПК).\n\n" +
                "При обрыве связи все зажатые кнопки на ПК автоматически отпускаются.", 13f, Ui.TEXT_DIM, false);
        hbody.setLineSpacing(Ui.dp(this, 2), 1f);
        LinearLayout.LayoutParams hb = Ui.matchWrap(0, Ui.dp(this, 8));
        hb.topMargin = Ui.dp(this, 6);
        help.addView(hbody, hb);

        root.addView(new View(this), new LinearLayout.LayoutParams(1, Ui.dp(this, 24)));
        setContentView(scroll);
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setHintTextColor(0xFF6D7E8F);
        e.setTextColor(Ui.TEXT);
        e.setTextSize(16f);
        e.setInputType(inputType);
        e.setSingleLine(true);
        e.setBackground(Ui.round(0xFF141B22, Ui.STROKE, 12, this));
        e.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14));
        return e;
    }

    private void addModeChip(String label, final int m) {
        TextView chip = Ui.text(this, label, 14f, Ui.TEXT, true);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(Ui.dp(this, 4), Ui.dp(this, 12), Ui.dp(this, 4), Ui.dp(this, 12));
        LinearLayout.LayoutParams p = Ui.lpm(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        p.rightMargin = Ui.dp(this, 6);
        chip.setLayoutParams(p);
        chip.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { selectMode(m, true); }
        });
        chip.setTag(m);
        modeRow.addView(chip);
    }

    private void selectMode(int m, boolean push) {
        selectedMode = m;
        cfg.setMode(m);
        if (modeRow != null) {
            for (int i = 0; i < modeRow.getChildCount(); i++) {
                View v = modeRow.getChildAt(i);
                int cm = (Integer) v.getTag();
                TextView t = (TextView) v;
                if (cm == m) {
                    t.setBackground(Ui.round(m == Protocol.MODE_GAMEPAD ? 0xFF2F5E8E : Ui.ACCENT_DARK, Ui.ACCENT, 12, this));
                    t.setTextColor(0xFFFFFFFF);
                } else {
                    t.setBackground(Ui.round(Ui.CARD_HI, Ui.STROKE, 12, this));
                    t.setTextColor(Ui.TEXT_DIM);
                }
            }
        }
        String txt;
        if (m == Protocol.MODE_PROTANKI) {
            txt = "ProTanki: левый стик = W/A/S/D, правый стик вращает башню (аналоговый, вместо Z/X), центр C, огонь — Пробел, припасы 1–5, доп. кнопки Q/E/Tab/P/Del/F/Чат/Esc. Раскладку и размер/положение кнопок можно менять кнопкой «Настроить» на пульте. Драйвер не нужен.";
        } else if (m == Protocol.MODE_MOUSE) {
            txt = "Мышь: сенсорная панель = курсор, ЛКМ/ПКМ с удержанием и перетаскиванием, колесо. Чувствительность настраивается ниже. Драйвер не нужен.";
        } else {
            txt = "Геймпад: два стика, D-pad, A/B/X/Y, LB/RB, LT/RT, Start/Back. Windows увидит виртуальный Xbox 360 — нужен драйвер ViGEmBus (устанавливается одной кнопкой в окне ПК).";
        }
        if (modeName != null) modeName.setText(txt);
        if (push) {
            ConnectionService s = ConnectionService.instance();
            if (s != null) s.setMode(m);
        }
    }

    private void changeSens(int delta) {
        int v = Math.max(25, Math.min(300, cfg.sensitivity() + delta));
        cfg.setSensitivity(v);
        sensLabel.setText(v + "%");
    }

    private void loadFields() {
        hostEdit.setText(cfg.host());
        portEdit.setText(String.valueOf(cfg.port()));
        codeEdit.setText(cfg.code());
        sensLabel.setText(cfg.sensitivity() + "%");
        selectMode(cfg.mode(), false);
        rebuildRecent();
    }

    private void rebuildRecent() {
        recentBox.removeAllViews();
        String[] rec = cfg.recent();
        if (rec.length == 0) return;
        TextView title = Ui.text(this, "Недавние подключения", 13f, Ui.TEXT_DIM, true);
        LinearLayout.LayoutParams tp = Ui.matchWrap(0, 0);
        tp.topMargin = Ui.dp(this, 14);
        recentBox.addView(title, tp);
        for (int i = 0; i < rec.length; i++) {
            final String[] parts = rec[i].split("\\|");
            if (parts.length < 3) continue;
            final String h = parts[0];
            final int p;
            try { p = Integer.parseInt(parts[1]); } catch (NumberFormatException e) { continue; }
            final String c = parts[2];
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setBackground(Ui.round(Ui.CARD_HI, Ui.STROKE, 12, this));
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 12));
            LinearLayout.LayoutParams rp = Ui.matchWrap(0, Ui.dp(this, 3));
            rp.topMargin = Ui.dp(this, 6);
            TextView t = Ui.text(this, h + ":" + p + "   код " + c, 14f, Ui.TEXT, false);
            row.addView(t, Ui.lpm(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            TextView go = Ui.text(this, "Подключить", 13f, Ui.ACCENT, true);
            go.setPadding(Ui.dp(this, 8), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
            row.addView(go);
            row.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    hostEdit.setText(h);
                    portEdit.setText(String.valueOf(p));
                    codeEdit.setText(c);
                    cfg.setHost(h); cfg.setPort(p); cfg.setCode(c);
                    doConnect();
                }
            });
            recentBox.addView(row, rp);
        }
    }

    private boolean applyQr(String text) {
        String[] host = new String[1];
        int[] port = new int[1];
        String[] code = new String[1];
        if (!DeviceConfig.parseQr(text, host, port, code)) {
            statusDetail.setText("QR-код не распознан как адрес Geck: «" + text + "». Введите адрес вручную.");
            return false;
        }
        hostEdit.setText(host[0]);
        portEdit.setText(String.valueOf(port[0]));
        codeEdit.setText(code[0]);
        cfg.setHost(host[0]);
        cfg.setPort(port[0]);
        cfg.setCode(code[0]);
        return true;
    }

    private void doConnect() {
        String h = hostEdit.getText().toString().trim();
        int p;
        try {
            p = Integer.parseInt(portEdit.getText().toString().trim());
        } catch (NumberFormatException e) {
            p = DeviceConfig.GECK_DEFAULT_PORT;
        }
        p = DeviceConfig.clampPort(p);
        String c = DeviceConfig.normalizeCode(codeEdit.getText().toString());
        if (!DeviceConfig.isValidHost(h)) {
            statusDetail.setText("Укажите корректный IP-адрес ПК, например 192.168.1.50 (он показан в окне Geck Remote на ПК).");
            return;
        }
        if (c.length() == 0) {
            statusDetail.setText("Введите 8-значный код привязки из окна Geck Remote на ПК или отсканируйте QR-код.");
            return;
        }
        cfg.setHost(h);
        cfg.setPort(p);
        cfg.setCode(c);
        cfg.rememberTarget(h, p, c);
        rebuildRecent();
        int mode = cfg.mode();
        Intent svc = new Intent(this, ConnectionService.class);
        startService(svc);
        ConnectionService.addObserver(this);
        ConnectionService s = ConnectionService.instance();
        if (s == null) {
            // service may take a moment to create on first call
            postConnectRetry(h, p, c);
            return;
        }
        s.connect(h, p, c, Ui.deviceName());
        s.setMode(mode);
    }

    private void postConnectRetry(final String h, final int p, final String c) {
        statusDetail.setText("Запуск службы подключения…");
        new android.os.Handler(getMainLooper()).postDelayed(new Runnable() {
            public void run() {
                ConnectionService s = ConnectionService.instance();
                if (s != null) {
                    s.connect(h, p, c, Ui.deviceName());
                    s.setMode(cfg.mode());
                } else {
                    doConnect();
                }
            }
        }, 120);
    }

    @Override
    public void onServerStatus(int level, String text) {
        if (text == null || text.length() == 0) return;
        statusDetail.setText((level == 1 ? "Сообщение ПК: " : "") + text);
    }

    @Override
    public void onConnState(int state, String host, int port, String message, int failReason, int rtt) {
        if (state == ConnectionService.ST_READY) {
            statusPill.setText("● Подключено");
            statusPill.setTextColor(Ui.ACCENT);
            statusPill.setBackground(Ui.pill(0xFF163828, Ui.ACCENT, this));
            statusDetail.setText(message + (rtt > 0 ? "   Задержка ≈ " + rtt + " мс" : "") + "   ПК: " + host);
            connectBtn.setText("Отключиться");
            connectBtn.setBackground(Ui.round(0xFF3A2224, Ui.DANGER, 12, this));
            connectBtn.setTextColor(0xFFFFD7D7);
            if (!remoteOpen) {
                remoteOpen = true;
                statusDetail.setText(message + (rtt > 0 ? "   Задержка ≈ " + rtt + " мс" : "") + "   ПК: " + host + "\nНажмите на карточку, чтобы снова открыть пульт.");
                startActivity(new Intent(this, RemoteActivity.class));
            }
        } else if (state == ConnectionService.ST_CONNECTING || state == ConnectionService.ST_HANDSHAKING) {
            remoteOpen = false;
            statusPill.setText("◌ " + (state == ConnectionService.ST_CONNECTING ? "Подключение…" : "Проверка кода…"));
            statusPill.setTextColor(Ui.WARN);
            statusPill.setBackground(Ui.pill(0xFF33290F, Ui.WARN, this));
            statusDetail.setText(message);
            connectBtn.setText("Отменить");
            connectBtn.setBackground(Ui.round(Ui.CARD_HI, Ui.STROKE, 12, this));
            connectBtn.setTextColor(Ui.TEXT);
        } else if (state == ConnectionService.ST_FAILED) {
            remoteOpen = false;
            statusPill.setText("✕ Ошибка");
            statusPill.setTextColor(Ui.DANGER);
            statusPill.setBackground(Ui.pill(0xFF3A1E20, Ui.DANGER, this));
            statusDetail.setText(message + "\nHost: " + host + ":" + port);
            connectBtn.setText("Подключиться");
            connectBtn.setBackground(Ui.round(Ui.ACCENT, 0, 12, this));
            connectBtn.setTextColor(0xFF07130E);
        } else {
            remoteOpen = false;
            statusPill.setText("Не подключено");
            statusPill.setTextColor(Ui.TEXT);
            statusPill.setBackground(Ui.pill(Ui.CARD_HI, Ui.STROKE, this));
            statusDetail.setText("Отсканируйте QR-код на экране ПК или введите адрес вручную.");
            connectBtn.setText("Подключиться");
            connectBtn.setBackground(Ui.round(Ui.ACCENT, 0, 12, this));
            connectBtn.setTextColor(0xFF07130E);
        }
    }
}
