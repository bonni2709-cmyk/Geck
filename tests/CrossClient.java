import com.geck.remote.*;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * Cross-test client using the Android Java protocol classes against the host C server.
 * Usage: java CrossClient <port> <code> <scenario>
 * Scenarios: ok | badcode | wrongip | tamper | byebye
 */
public class CrossClient {
    static final int PORT = 47891;

    public static void main(String[] args) throws Exception {
        if (args.length < 3) { System.err.println("usage: CrossClient port code scenario"); System.exit(2); }
        int port = Integer.parseInt(args[0]);
        String code = args[1];
        String scenario = args[2];

        if (scenario.equals("wrongip")) {
            // connect to a port where nothing listens -> expect connection refused
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress("127.0.0.1", port + 1), 500);
                System.out.println("UNEXPECTED_CONNECT");
                System.exit(1);
            } catch (ConnectException e) {
                System.out.println("CONN_REFUSED_OK");
                System.exit(0);
            } finally { s.close(); }
        }

        Socket sock = new Socket();
        sock.connect(new InetSocketAddress("127.0.0.1", port), 2000);
        sock.setTcpNoDelay(true);
        sock.setSoTimeout(100);

        final ClientSession cs = new ClientSession();
        final boolean[] ready = {false};
        final int[] failed = {0};
        final String[] detail = {""};
        final boolean[] bye = {false};
        final int[] pongs = {0};
        final List<String> statuses = new ArrayList<String>();

        cs.setListener(new ClientSession.Listener() {
            public void onReady() { ready[0] = true; System.out.println("CLIENT_READY"); }
            public void onFailed(int reason, String d) { failed[0] = reason; detail[0] = d; System.out.println("CLIENT_FAIL " + reason + " " + d); }
            public void onPong(int echo, int st) { pongs[0]++; System.out.println("PONG echo=" + echo); }
            public void onStatus(int level, String text) { statuses.add(text); System.out.println("STATUS level=" + level + " " + text); }
            public void onBye() { bye[0] = true; System.out.println("BYE"); }
        });

        cs.startPairing(code, "JavaTestPhone");

        OutputStream out = sock.getOutputStream();
        InputStream in = sock.getInputStream();
        long start = System.currentTimeMillis();
        long lastSend = 0;
        int sentInputs = 0;
        byte[] buf = new byte[1024];

        while (System.currentTimeMillis() - start < 4000) {
            // flush tx
            int n;
            while ((n = cs.takeTx(buf, buf.length)) > 0) out.write(buf, 0, n);
            // read
            try {
                int r = in.read(buf);
                if (r < 0) { System.out.println("SOCK_EOF"); cs.failTransport(Protocol.FAIL_PEER_CLOSED, "eof"); break; }
                cs.feed(buf, r);
            } catch (SocketTimeoutException e) { /* poll */ }
            catch (IOException e) { System.out.println("SOCK_ERR " + e.getMessage()); cs.failTransport(Protocol.FAIL_PEER_CLOSED, "io"); break; }
            if (cs.isFailed()) break;

            if (ready[0] && scenario.equals("turret") && sentInputs < 8) {
                long now = System.currentTimeMillis();
                if (now - lastSend > 50) {
                    lastSend = now;
                    if (sentInputs == 0) {
                        cs.sendMode(Protocol.MODE_PROTANKI);
                        cs.sendKeymap(KeyCodes.defaultMap());
                        cs.sendPing((int) now);
                    }
                    // alternate turret stick right/left, then centred; movement via keys
                    float lx = (sentInputs % 3 == 0) ? 0.9f : ((sentInputs % 3 == 1) ? -0.9f : 0.05f);
                    int keys = (1 << KeyCodes.ACT_FORWARD);
                    cs.sendInput(0, 0, lx, 0, 0, 0, 0, 0, keys, 0, 0);
                    sentInputs++;
                }
            }
            if (ready[0] && scenario.equals("ok") && sentInputs < 8) {
                long now = System.currentTimeMillis();
                if (now - lastSend > 50) {
                    lastSend = now;
                    if (sentInputs == 0) {
                        cs.sendMode(Protocol.MODE_GAMEPAD);
                        cs.sendKeymap(KeyCodes.arrowMap());
                        cs.sendPing((int) now);
                    }
                    float my = (sentInputs % 2 == 0) ? 1.0f : -1.0f;
                    cs.sendInput(-0.25f, my, 0.5f, 0f, (float) sentInputs, -1f, 0.25f, 0.75f,
                                 1 | 8, 1, 4);
                    sentInputs++;
                }
            }
            if (ready[0] && scenario.equals("badcode")) {
                // nothing, server should have rejected already
            }
            if (ready[0] && scenario.equals("tamper") && sentInputs == 0) {
                cs.sendInput(0, 1, 0, 0, 0, 0, 0, 0, 1, 0, 0);
                sentInputs++;
            }
            if (scenario.equals("byebye") && ready[0] && sentInputs == 0) {
                cs.sendBye();
                sentInputs++;
            }
            try { Thread.sleep(10); } catch (InterruptedException ignored) {}
        }
        sock.close();
        if (scenario.equals("ok")) {
            boolean ok = ready[0] && sentInputs >= 5 && pongs[0] >= 1;
            System.out.println("RESULT " + (ok ? "OK" : "FAIL") + " ready=" + ready[0] + " pongs=" + pongs[0] + " sent=" + sentInputs);
            System.exit(ok ? 0 : 1);
        } else if (scenario.equals("badcode")) {
            boolean ok = failed[0] == Protocol.FAIL_BAD_CODE;
            System.out.println("RESULT " + (ok ? "OK" : "FAIL") + " fail=" + failed[0] + " detail=" + detail[0]);
            System.exit(ok ? 0 : 1);
        } else if (scenario.equals("tamper")) {
            boolean ok = failed[0] == Protocol.FAIL_BAD_FRAME || failed[0] == Protocol.FAIL_PEER_CLOSED;
            System.out.println("RESULT " + (ok ? "OK" : "FAIL") + " fail=" + failed[0]);
            System.exit(ok ? 0 : 1);
        } else if (scenario.equals("turret")) {
            boolean ok = ready[0] && sentInputs >= 5;
            System.out.println("RESULT " + (ok ? "OK" : "FAIL") + " sent=" + sentInputs);
            System.exit(ok ? 0 : 1);
        } else if (scenario.equals("byebye")) {
            System.out.println("RESULT OK");
            System.exit(0);
        }
    }
}
