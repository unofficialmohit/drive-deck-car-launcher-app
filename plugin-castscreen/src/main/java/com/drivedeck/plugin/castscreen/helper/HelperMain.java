/*
 * Adapted from castku (https://github.com/yoelkh/castku), MIT License,
 * Copyright (c) 2026 yoelkh. Changes for DriveDeck Cast Screen: token-protected control
 * socket, advertising on/off, rename, self-restart after a plugin update, single instance.
 */
package com.drivedeck.plugin.castscreen.helper;

import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Cast Screen's privileged helper, started as the shell user (ADB, Shizuku) or root:
 * <pre>
 *   CLASSPATH=&lt;plugin apk&gt; setsid app_process / com.drivedeck.plugin.castscreen.helper.HelperMain --token T [--name N]
 * </pre>
 * Lets the head unit show up as a Miracast display, which Android allows only to system
 * apps. Runs until the unit restarts (or "quit"); idle (not advertising) unless Cast Screen
 * is open and asks for it.
 *
 * Control: a line protocol on 127.0.0.1:{@link #PORT}. The first line must be
 * "auth &lt;token&gt;" (answer "OK &lt;version&gt;", else the socket closes). Then:
 * ping, name &lt;name&gt;, advertise on|off, disconnect, restart &lt;apk path&gt;, quit.
 * Events go to every authenticated client as "EVT &lt;type&gt; &lt;json&gt;"
 * (connected, disconnected, pong, error, warn, ...).
 */
public final class HelperMain {
    public static final int PORT = 47391;
    /** Bumped when the protocol or behaviour changes: an older running helper is restarted. */
    public static final int VERSION = 3; // 3: pong says if Android refused us ("refused") and whether that is known yet ("checked")
    public static final String CLASS_NAME = "com.drivedeck.plugin.castscreen.helper.HelperMain";
    private static final String PID_FILE = "/data/local/tmp/drivedeck-cast-helper.pid";
    private static final String LOG_FILE = "/data/local/tmp/drivedeck-cast-helper.log";

    private static final List<OutputStream> clients = new CopyOnWriteArrayList<>();
    private static volatile String lastConnected;
    private static String token;
    private static String name;
    private static P2pController p2p;
    private static Handler main;

    public static void main(String[] args) throws Exception {
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--token": token = args[++i]; break;
                case "--name": name = args[++i]; break;
                default: break;
            }
        }
        openLog();
        if (token == null || token.length() < 16) {
            System.out.println("missing --token");
            return;
        }

        ServerSocket server = bindTakingOver();
        if (server == null) {
            System.out.println("EVT error {\"msg\":\"port " + PORT + " busy\"}");
            return;
        }
        writePid();

        Looper.prepareMainLooper();
        main = new Handler(Looper.getMainLooper());
        try {
            p2p = new P2pController(FakeContext.get(), Looper.getMainLooper(), HelperMain::broadcast);
        } catch (Throwable e) {
            e.printStackTrace(); // to the log file: otherwise the reason is only in logcat
            System.exit(1);
            return;
        }
        if (name != null) p2p.setName(name);

        Thread acceptor = new Thread(() -> acceptLoop(server), "control");
        acceptor.setDaemon(true);
        acceptor.start();

        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                p2p.stop();
            } catch (Throwable ignored) {
            }
        }));
        startP2p();
        broadcast("ready", "{\"pid\":" + android.os.Process.myPid() + ",\"uid\":" + android.os.Process.myUid() + "}");
        Looper.loop();
    }

    /** Wi-Fi may be off at boot: keep trying. */
    private static void startP2p() {
        try {
            p2p.start();
        } catch (Throwable e) {
            broadcast("error", P2pController.jsonMsg("Wi-Fi Direct: " + P2pController.rootCause(e)));
            main.postDelayed(HelperMain::startP2p, 5000);
        }
    }

    /** A second instance replaces the first (same user: it may signal it). */
    private static ServerSocket bindTakingOver() {
        for (int attempt = 0; attempt < 8; attempt++) {
            try {
                return new ServerSocket(PORT, 4, InetAddress.getByName("127.0.0.1"));
            } catch (IOException e) {
                if (attempt == 0) {
                    int pid = readPid();
                    if (pid > 0 && pid != android.os.Process.myPid()) {
                        try {
                            android.os.Process.sendSignal(pid, 15);
                        } catch (Throwable ignored) {
                        }
                    }
                }
                try {
                    Thread.sleep(500);
                } catch (InterruptedException ignored) {
                }
            }
        }
        return null;
    }

    private static int readPid() {
        try (BufferedReader r = new BufferedReader(new FileReader(PID_FILE))) {
            return Integer.parseInt(r.readLine().trim());
        } catch (Exception e) {
            return -1;
        }
    }

    private static void writePid() {
        try (FileOutputStream out = new FileOutputStream(PID_FILE)) {
            out.write(String.valueOf(android.os.Process.myPid()).getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) {
        }
        try {
            new File(PID_FILE).setReadable(true, false);
            new File(PID_FILE).setWritable(true, false);
        } catch (Exception ignored) {
        }
    }

    private static void openLog() {
        try {
            PrintStream log = new PrintStream(new FileOutputStream(LOG_FILE, false), true);
            System.setOut(log);
            System.setErr(log);
        } catch (Exception ignored) {
            // stdout is /dev/null then; nothing else needs it
        }
    }

    private static void acceptLoop(ServerSocket server) {
        while (true) {
            try {
                Socket s = server.accept();
                s.setTcpNoDelay(true);
                new Thread(() -> clientLoop(s), "client").start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private static void clientLoop(Socket s) {
        OutputStream out = null;
        try (BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))) {
            out = s.getOutputStream();
            s.setSoTimeout(5000);
            String first = in.readLine();
            if (first == null || !constantTimeEquals(first.trim(), "auth " + token)) {
                write(out, "ERR auth\n");
                return;
            }
            s.setSoTimeout(0);
            write(out, "OK " + VERSION + "\n");
            clients.add(out);
            String last = lastConnected;
            if (last != null) write(out, "EVT connected " + last + "\n");
            String line;
            while ((line = in.readLine()) != null) handle(line.trim(), out);
        } catch (IOException ignored) {
        } finally {
            if (out != null) clients.remove(out);
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static void handle(String line, OutputStream out) {
        int sp = line.indexOf(' ');
        String cmd = sp < 0 ? line : line.substring(0, sp);
        String arg = sp < 0 ? "" : line.substring(sp + 1).trim();
        switch (cmd) {
            case "ping":
                main.post(() -> write(out, "EVT pong " + pong() + "\n"));
                break;
            case "name":
                if (!arg.isEmpty()) {
                    name = arg;
                    main.post(() -> p2p.setName(arg));
                }
                break;
            case "advertise":
                boolean on = "on".equals(arg);
                main.post(() -> p2p.setAdvertising(on));
                break;
            case "disconnect":
                main.post(p2p::disconnect);
                break;
            case "restart":
                main.post(() -> restart(arg));
                break;
            case "quit":
                main.post(() -> {
                    p2p.stop();
                    System.exit(0);
                });
                break;
            default:
                break;
        }
    }

    private static String pong() {
        String err = p2p.lastError();
        return "{\"version\":" + VERSION + ",\"pid\":" + android.os.Process.myPid()
                + ",\"uid\":" + android.os.Process.myUid() + ",\"sdk\":" + FakeContext.sdk()
                + ",\"advertising\":" + p2p.isAdvertising() + ",\"approver\":" + p2p.isApproverAttached()
                + ",\"connected\":" + p2p.isConnected()
                + ",\"checked\":" + p2p.isChecked() + ",\"refused\":" + p2p.isRefused()
                + ",\"error\":\"" + P2pController.esc(err == null ? "" : err) + "\"}";
    }

    /** After a plugin update: start the new code (same token), then leave. */
    private static void restart(String apk) {
        if (apk.isEmpty() || !new File(apk).exists() || apk.contains("'")) return;
        String cmd = "CLASSPATH='" + apk + "' setsid /system/bin/app_process / " + CLASS_NAME
                + " --token " + token + (name != null ? " --name '" + name.replace("'", "") + "'" : "")
                + " </dev/null >/dev/null 2>&1 &";
        try {
            new ProcessBuilder("/system/bin/sh", "-c", cmd).start();
        } catch (IOException e) {
            broadcast("error", P2pController.jsonMsg("restart: " + e));
            return;
        }
        p2p.stop();
        System.exit(0); // frees the port for the new instance (it retries for a few seconds)
    }

    private static void broadcast(String type, String json) {
        if ("connected".equals(type)) lastConnected = json;
        else if ("disconnected".equals(type)) lastConnected = null;
        String line = "EVT " + type + " " + json + "\n";
        System.out.print(line);
        System.out.flush();
        for (OutputStream out : clients) {
            if (!write(out, line)) clients.remove(out);
        }
    }

    private static boolean write(OutputStream out, String line) {
        try {
            synchronized (out) {
                out.write(line.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean constantTimeEquals(String a, String b) {
        byte[] x = a.getBytes(StandardCharsets.UTF_8);
        byte[] y = b.getBytes(StandardCharsets.UTF_8);
        int diff = x.length ^ y.length;
        for (int i = 0; i < Math.min(x.length, y.length); i++) diff |= x[i] ^ y[i];
        return diff == 0;
    }
}
