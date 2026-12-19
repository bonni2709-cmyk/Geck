package com.geck.remote;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.NoRouteToHostException;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * Background connection service: owns the TCP socket and the encrypted ClientSession.
 * Runs a dedicated I/O thread; all state changes are delivered on the main thread.
 */
public class ConnectionService extends Service {
    public static final String ACTION_STOP = "com.geck.remote.action.STOP";

    /** Connection states surfaced to the UI. */
    public static final int ST_IDLE = 0;
    public static final int ST_CONNECTING = 1;   /* socket connect in progress */
    public static final int ST_HANDSHAKING = 2;  /* connected, pairing in progress */
    public static final int ST_READY = 3;        /* encrypted session established */
    public static final int ST_FAILED = 4;       /* error, see failReason / detail */
    public static final int ST_CLOSED = 5;       /* disconnected by user */

    /** Local (non-protocol) failure reason: TCP connect failed before any handshake. */
    public static final int FAIL_CONNECT = 100;

    public interface Observer {
        void onConnState(int state, String host, int port, String message, int failReason, int rttMs);
        void onServerStatus(int level, String text);
    }

    private static final String CHANNEL_ID = "geck_connection";
    private static final int NOTIF_ID = 42;

    private static volatile ConnectionService sInstance;
    private static final List<Observer> sObservers = new ArrayList<Observer>();
    private static volatile int sLastRttMs = 0;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    // latest desired input state, written by UI thread
    private final float[] axes = new float[6];   // moveX, moveY, lookX, lookY, mouseDx, mouseDy
    private final float[] triggers = new float[2];
    private int keys, buttons, dpad, mode = Protocol.MODE_PROTANKI;
    private boolean inputDirty = true;

    // connection state (written by IO thread, read by UI thread)
    private volatile int state = ST_IDLE;
    private volatile int failReason = Protocol.FAIL_NONE;
    private volatile String failDetail = "";
    private volatile String host = "";
    private volatile int port = DeviceConfig.GECK_DEFAULT_PORT;
    private volatile String code = "";
    private volatile String deviceName = "Android";
    private volatile boolean stopRequested = false;
    private volatile long lastPingSent = 0;
    private volatile int lastServerLevel = 0;
    private volatile String lastServerStatus = null;

    private Thread ioThread;
    private Thread writeThread;
    private Socket socket;
    /** Wakes the writer thread immediately: new bytes are queued for the socket. */
    private final Object txSignal = new Object();
    private volatile boolean txWake = false;

    // Static accessors for activities (no binding ceremony needed) ----------------

    public static ConnectionService instance() { return sInstance; }

    public static void addObserver(Observer o) {
        synchronized (sObservers) {
            if (o != null && !sObservers.contains(o)) sObservers.add(o);
        }
        ConnectionService s = sInstance;
        if (s != null) {
            o.onConnState(s.state, s.host, s.port, s.statusText(), s.failReason, sLastRttMs);
            if (s.lastServerStatus != null) o.onServerStatus(s.lastServerLevel, s.lastServerStatus);
        }
    }

    public static void removeObserver(Observer o) {
        synchronized (sObservers) {
            sObservers.remove(o);
        }
    }

    // Service lifecycle -----------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            disconnect();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        disconnect();
        if (sInstance == this) sInstance = null;
        super.onDestroy();
    }

    // Public API (callable from UI, any thread) -----------------------------------

    public int state() { return state; }
    public int failReason() { return failReason; }
    public String failDetail() { return failDetail; }
    public String currentHost() { return host; }
    public int currentPort() { return port; }

    public String statusText() {
        int s = state;
        if (s == ST_IDLE) return "Не подключено";
        if (s == ST_CONNECTING) return "Подключение к " + host + ":" + port + "…";
        if (s == ST_HANDSHAKING) return "Обмен ключами и проверка кода…";
        if (s == ST_READY) return "Подключено (шифрование ChaCha20-Poly1305)";
        if (s == ST_CLOSED) return "Отключено";
        // FAILED
        String t = Protocol.failText(failReason);
        if (failReason == FAIL_CONNECT) return connectErrorText(failDetail);
        return t;
    }

    private String connectErrorText(String detail) {
        if ("timeout".equals(detail)) return "ПК не найден: нет ответа от " + host + ":" + port + ". Проверьте Wi-Fi и IP-адрес на ПК.";
        if ("refused".equals(detail)) return "Подключение отклонено: на " + host + ":" + port + " никто не слушает. Запущен ли Geck Remote на ПК?";
        if ("noroute".equals(detail)) return "Нет сети до " + host + ". Телефон и ПК в одной Wi-Fi сети?";
        if ("unknown_host".equals(detail)) return "Не удалось разобрать адрес «" + host + "».";
        return "Ошибка сети: " + detail;
    }

    public void connect(String h, int p, String c, String name) {
        disconnect();
        synchronized (lock) {
            host = h;
            port = p;
            code = c == null ? "" : c;
            deviceName = (name == null || name.length() == 0) ? "Android" : name;
            stopRequested = false;
            failReason = Protocol.FAIL_NONE;
            failDetail = "";
            sLastRttMs = 0;
            lastServerLevel = 0;
            lastServerStatus = null;
            resetInputLocked();
        }
        setStateInternal(ST_CONNECTING, "Подключение…");
        startForegroundNotification();
        ioThread = new Thread(new Runnable() {
            public void run() { runConnection(); }
        }, "geck-io");
        ioThread.setDaemon(true);
        ioThread.start();
    }

    public void disconnect() {
        stopRequested = true;
        Socket s = socket;
        if (s != null) {
            try { s.close(); } catch (IOException ignored) { }
        }
        Thread t = ioThread;
        ioThread = null;
        if (t != null && t != Thread.currentThread()) {
            try { t.join(800); } catch (InterruptedException ignored) { }
        }
        socket = null;
        if (state != ST_IDLE) setStateInternal(ST_CLOSED, "Отключено");
    }

    public void sendByeAndDisconnect() {
        final Socket s = socket;
        final ClientSession cs = session;
        stopRequested = true;
        if (cs != null && s != null) {
            try {
                cs.sendBye();
                flushSession(cs, s);
            } catch (Exception ignored) { }
        }
        disconnect();
    }

    // Input API (UI thread) -------------------------------------------------------

    /** Immediately wakes the socket writer so queued bytes go out without delay. */
    private void notifyTx() {
        synchronized (txSignal) {
            txWake = true;
            txSignal.notifyAll();
        }
    }

    public void setMode(int m) {
        synchronized (lock) {
            mode = m;
            inputDirty = true;
        }
        ClientSession cs = session;
        if (cs != null) cs.sendMode(m);
        notifyTx();
    }

    public void setMove(float x, float y) {
        synchronized (lock) { axes[0] = x; axes[1] = y; inputDirty = true; }
        if (x != 0 || y != 0) notifyTx();
    }

    public void setLook(float x, float y) {
        synchronized (lock) { axes[2] = x; axes[3] = y; inputDirty = true; }
        if (x != 0 || y != 0) notifyTx();
    }

    public void setMouseDelta(float dx, float dy) {
        synchronized (lock) { axes[4] += dx; axes[5] += dy; inputDirty = true; }
        notifyTx();
    }

    public void setKeys(int k) {
        synchronized (lock) { keys = k; inputDirty = true; }
        notifyTx();
    }

    public void setButtons(int b) {
        synchronized (lock) { buttons = b; inputDirty = true; }
        notifyTx();
    }

    public void setTriggers(float l, float r) {
        synchronized (lock) { triggers[0] = l; triggers[1] = r; inputDirty = true; }
        notifyTx();
    }

    public void setDpad(int d) {
        synchronized (lock) { dpad = d; inputDirty = true; }
        notifyTx();
    }

    /** Releases every key/button/stick. Called on link loss and when leaving remote screen. */
    public void releaseAllInput() {
        synchronized (lock) { resetInputLocked(); }
        ClientSession cs = session;
        if (cs != null && cs.isReady()) {
            cs.sendInput(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        }
        notifyTx();
    }

    private void resetInputLocked() {
        for (int i = 0; i < axes.length; i++) axes[i] = 0;
        triggers[0] = triggers[1] = 0;
        keys = buttons = dpad = 0;
        inputDirty = true;
    }

    public int currentMode() { return mode; }
    public int lastRttMs() { return sLastRttMs; }

    // Internal connection loop ----------------------------------------------------

    private volatile ClientSession session;

    private void setStateInternal(int newState, String message) {
        state = newState;
        final int s = newState;
        final int fr = failReason;
        final String msg = message;
        final String h = host;
        final int p = port;
        final int rtt = sLastRttMs;
        mainHandler.post(new Runnable() {
            public void run() {
                Observer[] arr;
                synchronized (sObservers) { arr = sObservers.toArray(new Observer[sObservers.size()]); }
                for (int i = 0; i < arr.length; i++) arr[i].onConnState(s, h, p, msg, fr, rtt);
            }
        });
        updateNotification();
    }

    private void fail(int reason, String detail) {
        failReason = reason;
        failDetail = detail == null ? "" : detail;
        state = ST_FAILED;
        setStateInternal(ST_FAILED, statusText());
    }

    private void runConnection() {
        Socket sock = new Socket();
        try {
            InetSocketAddress addr = new InetSocketAddress(host, port);
            if (addr.isUnresolved()) {
                fail(FAIL_CONNECT, "unknown_host");
                setStateInternal(ST_FAILED, statusText());
                return;
            }
            try {
                sock.connect(addr, 4000);
            } catch (SocketTimeoutException e) {
                fail(FAIL_CONNECT, "timeout");
                return;
            } catch (ConnectException e) {
                fail(FAIL_CONNECT, "refused");
                return;
            } catch (NoRouteToHostException e) {
                fail(FAIL_CONNECT, "noroute");
                return;
            } catch (UnknownHostException e) {
                fail(FAIL_CONNECT, "unknown_host");
                return;
            } catch (IOException e) {
                fail(FAIL_CONNECT, "io");
                return;
            }
            sock.setTcpNoDelay(true);
            sock.setKeepAlive(true);
            sock.setSoTimeout(250);
            socket = sock;
            if (stopRequested) { closeQuietly(sock); return; }

            final ClientSession cs = new ClientSession();
            session = cs;
            cs.setListener(new ClientSession.Listener() {
                public void onReady() {
                    setStateInternal(ST_READY, statusText());
                    cs.sendMode(mode);
                    cs.sendKeymap(currentKeymap());
                    cs.sendPing((int) System.currentTimeMillis());
                    notifyTx();
                }
                public void onFailed(int reason, String detail) {
                    failReason = reason;
                    failDetail = detail == null ? "" : detail;
                }
                public void onPong(int echo, int serverTime) {
                    long nowLow = System.currentTimeMillis() & 0xffffffffL;
                    long echoLow = echo & 0xffffffffL;
                    long elapsed = (nowLow - echoLow) & 0xffffffffL;
                    if (elapsed < 60000L) {
                        sLastRttMs = (int) elapsed;
                    }
                }
                public void onStatus(final int level, final String text) {
                    lastServerLevel = level;
                    lastServerStatus = text;
                    mainHandler.post(new Runnable() {
                        public void run() {
                            Observer[] arr;
                            synchronized (sObservers) { arr = sObservers.toArray(new Observer[sObservers.size()]); }
                            for (int i = 0; i < arr.length; i++) arr[i].onServerStatus(level, text);
                        }
                    });
                }
                public void onBye() { stopRequested = true; }
            });
            cs.startPairing(code, deviceName);
            setStateInternal(ST_HANDSHAKING, statusText());

            final OutputStream out = sock.getOutputStream();
            final InputStream in = sock.getInputStream();

            /*
             * Two dedicated threads:
             *  - reader: blocks on in.read() (returns as soon as bytes arrive) and
             *    feeds the session; it never delays outgoing input.
             *  - writer: coalesces the latest input state every few ms and writes
             *    immediately, waking up on txSignal instead of sleeping.
             * Previously both directions shared one loop that slept in read() for up
             * to 100 ms per iteration, which added up to ~100 ms of input lag.
             */
            final long[] lastRxRef = new long[]{System.currentTimeMillis()};
            writeThread = new Thread(new Runnable() {
                public void run() {
                    try {
                        runWriter(cs, out);
                    } catch (IOException e) {
                        cs.failTransport(Protocol.FAIL_PEER_CLOSED, "socket");
                    }
                }
            }, "geck-tx");
            writeThread.setDaemon(true);
            writeThread.start();

            byte[] buf = new byte[4096];
            while (!stopRequested) {
                try {
                    int r;
                    try {
                        r = in.read(buf);
                    } catch (SocketTimeoutException te) {
                        r = 0;
                    }
                    if (r < 0) {
                        cs.failTransport(Protocol.FAIL_PEER_CLOSED, "eof");
                        break;
                    }
                    if (r > 0) {
                        lastRxRef[0] = System.currentTimeMillis();
                        cs.feed(buf, r);
                    }
                } catch (IOException e) {
                    cs.failTransport(Protocol.FAIL_PEER_CLOSED, "socket");
                    break;
                }
                if (cs.isFailed()) break;
                long now = System.currentTimeMillis();
                if (cs.isReady()) {
                    if (now - lastRxRef[0] > 6000) {
                        cs.failTransport(Protocol.FAIL_TIMEOUT, "idle_timeout");
                        break;
                    }
                } else if (now - lastRxRef[0] > 5000) {
                    // handshake stalled
                    cs.failTransport(Protocol.FAIL_TIMEOUT, "handshake_timeout");
                    break;
                }
            }
            txWake = true;
            synchronized (txSignal) { txSignal.notifyAll(); }
            Thread wt = writeThread;
            writeThread = null;
            if (wt != null && wt != Thread.currentThread()) {
                try { wt.join(400); } catch (InterruptedException ignored) { }
            }

            // flush any final bytes (e.g. BYE) before closing
            try { flushSession(cs, sock); } catch (Exception ignored) { }

            if (cs.isFailed()) {
                failReason = cs.getFailReason();
                failDetail = cs.getFailDetail();
                final int fr = failReason;
                final String fd = failDetail;
                fail(fr, fd);
            } else if (stopRequested) {
                // user-initiated close
            } else {
                fail(Protocol.FAIL_PEER_CLOSED, "closed");
            }
        } catch (Exception e) {
            if (!stopRequested) fail(FAIL_CONNECT, e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            closeQuietly(sock);
            if (socket == sock) socket = null;
            synchronized (lock) { resetInputLocked(); }
            releaseAllInput();
            if (state != ST_CLOSED && state != ST_FAILED) {
                setStateInternal(ST_CLOSED, "Отключено");
            }
            mainHandler.post(new Runnable() {
                public void run() { stopForegroundIfIdle(); }
            });
        }
    }

    /** Dedicated socket writer: wakes on txSignal, coalesces input, sends it at once. */
    private void runWriter(ClientSession cs, OutputStream out) throws IOException {
        byte[] buf = new byte[4096];
        long lastSend = 0;
        long lastPing = System.currentTimeMillis();
        while (!stopRequested && !cs.isFailed()) {
            // 1. always drain queued handshake / control bytes first
            int n;
            while ((n = cs.takeTx(buf, buf.length)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }

            long now = System.currentTimeMillis();
            if (cs.isReady()) {
                if (now - lastPing >= 1000) {
                    lastPing = now;
                    cs.sendPing((int) now);
                }
                float mx, my, lx, ly, mdx, mdy, tl, tr;
                int k, b, d;
                boolean dirty;
                synchronized (lock) {
                    mx = axes[0]; my = axes[1]; lx = axes[2]; ly = axes[3];
                    mdx = axes[4]; mdy = axes[5];
                    axes[4] = 0; axes[5] = 0;
                    tl = triggers[0]; tr = triggers[1];
                    k = keys; b = buttons; d = dpad;
                    dirty = inputDirty;
                    inputDirty = false;
                }
                // Send as soon as the state changed (no artificial 20 ms cadence);
                // repeat a keepalive every 250 ms when idle.
                if (dirty || mdx != 0 || mdy != 0 || now - lastSend >= 250) {
                    lastSend = now;
                    cs.sendInput(mx, my, lx, ly, mdx, mdy, tl, tr, k, b, d);
                    while ((n = cs.takeTx(buf, buf.length)) > 0) {
                        out.write(buf, 0, n);
                        out.flush();
                    }
                }
                // Wait for a nudge from the UI thread or until the next 5 ms tick.
                synchronized (txSignal) {
                    if (!txWake) {
                        try { txSignal.wait(5); } catch (InterruptedException ignored) { break; }
                    }
                    txWake = false;
                }
            } else {
                // handshake phase: push bytes as they appear, poll every 2 ms
                synchronized (txSignal) {
                    if (!txWake) {
                        try { txSignal.wait(2); } catch (InterruptedException ignored) { break; }
                    }
                    txWake = false;
                }
            }
        }
        // final flush
        try {
            int n;
            while ((n = cs.takeTx(buf, buf.length)) > 0) { out.write(buf, 0, n); }
            out.flush();
        } catch (IOException ignored) { }
    }

    private static void flushSession(ClientSession cs, Socket sock) throws IOException {
        byte[] b = new byte[2048];
        OutputStream out = sock.getOutputStream();
        int n;
        while ((n = cs.takeTx(b, b.length)) > 0) out.write(b, 0, n);
    }

    private int[] currentKeymap() {
        if (sInstance == null) return KeyCodes.defaultMap();
        int[] map = new int[KeyCodes.ACTION_COUNT];
        DeviceConfig.get(sInstance).keymap(map);
        return map;
    }

    /** Sends a freshly edited keymap to the PC (effective immediately if connected). */
    public void pushKeymap(int[] map) {
        ClientSession cs = session;
        if (cs != null && cs.isReady()) { cs.sendKeymap(map); notifyTx(); }
    }

    private static void closeQuietly(Socket s) {
        try { s.close(); } catch (IOException ignored) { }
    }

    // Foreground notification -----------------------------------------------------

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "Подключение к ПК", NotificationManager.IMPORTANCE_LOW);
                ch.setDescription("Состояние подключения Geck Remote");
                ch.setShowBadge(false);
                nm.createNotificationChannel(ch);
            }
        }
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) piFlags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, piFlags);
        Intent stop = new Intent(this, ConnectionService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent sp = PendingIntent.getService(this, 1, stop, piFlags);

        Notification.Builder b;
        int icon = R.drawable.ic_stat_geck;
        if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(this, CHANNEL_ID);
        else b = new Notification.Builder(this);
        b.setSmallIcon(icon)
                .setContentTitle("Geck Remote")
                .setContentText(statusText())
                .setContentIntent(pi)
                .setOngoing(true)
                .addAction(0, "Отключить", sp);
        if (Build.VERSION.SDK_INT >= 21) b.setVisibility(Notification.VISIBILITY_PUBLIC);
        return b.build();
    }

    private boolean foreground = false;

    private void startForegroundNotification() {
        try {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE);
            } else {
                startForeground(NOTIF_ID, n);
            }
            foreground = true;
        } catch (Exception ignored) {
            // If the platform refuses foreground (e.g. background start restrictions), connection still runs.
            foreground = false;
        }
    }

    private void updateNotification() {
        if (!foreground) return;
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Exception ignored) { }
    }

    private void stopForegroundIfIdle() {
        if (state == ST_FAILED || state == ST_CLOSED) {
            if (foreground) {
                stopForeground(true);
                foreground = false;
            }
        }
    }
}
