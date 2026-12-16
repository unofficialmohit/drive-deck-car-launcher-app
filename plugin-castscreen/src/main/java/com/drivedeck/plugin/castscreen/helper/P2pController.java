/*
 * Adapted from castku (https://github.com/yoelkh/castku), MIT License,
 * Copyright (c) 2026 yoelkh. Changes for DriveDeck Cast Screen: Android 6+ (reflection for
 * the pre-Android 11 Wi-Fi Display API, external approver only on Android 13+), advertising
 * switched on and off by the plugin, the source's own RTSP port reported.
 */
package com.drivedeck.plugin.castscreen.helper;

import android.content.Context;
import android.net.MacAddress;
import android.net.wifi.p2p.WifiP2pConfig;
import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pGroup;
import android.net.wifi.p2p.WifiP2pInfo;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.FileReader;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;

/**
 * Advertises this unit as a Wi-Fi Display (Miracast) primary sink while advertising is on,
 * keeps it discoverable, accepts phones (Android 13+; older versions show the system's own
 * "invitation to connect" prompt) and reports the source's address.
 */
final class P2pController {
    static final int RTSP_PORT = 7236;
    private static final long IDLE_REFRESH_MS = 25_000;
    private static final long WFD_CHECK_MS = 5_000;
    private static final long WFD_REAPPLY_OLD_MS = 30_000;
    private static final long POLL_MS = 1_000;

    interface Listener {
        void onEvent(String type, String json);
    }

    private final Context context;
    private final Handler handler;
    private final Listener listener;
    private WifiP2pManager manager;
    private WifiP2pManager.Channel channel;
    private boolean ready;
    private boolean advertising;
    private boolean connected;
    private boolean approverAttached;
    private String connectedSourceIp;
    /** When the current group formed (0 = no group): how long the phone's address has been missing. */
    private long groupSinceMs;
    /** Group owner and no address for the phone after this long: let the sink find it by its RTSP port. */
    private static final long PEER_IP_WAIT_MS = 2_000;
    private String deviceName;
    private String lastError;
    /** Android denied this user (no CONFIGURE_WIFI_DISPLAY: the ADB user has it from Android 14). */
    private boolean refused;

    P2pController(Context context, Looper looper, Listener listener) {
        this.context = context;
        this.handler = new Handler(looper);
        this.listener = listener;
    }

    boolean isAdvertising() {
        return advertising;
    }

    boolean isApproverAttached() {
        return approverAttached;
    }

    boolean isConnected() {
        return connected;
    }

    boolean isRefused() {
        return refused;
    }

    /** Whether Android lets us be a display is known. */
    boolean isChecked() {
        return ready || refused;
    }

    private void noteRefusal(Throwable t) {
        for (Throwable c = t; c != null; c = c.getCause()) if (c instanceof SecurityException) refused = true;
    }

    String lastError() {
        return lastError;
    }

    void start() throws Exception {
        try {
            open();
        } catch (Exception e) {
            noteRefusal(e); // Android 8.0 and older: not even Wi-Fi Direct is open to the ADB user
            throw e;
        }
    }

    private void open() throws Exception {
        manager = createManager();
        channel = manager.initialize(context, handler.getLooper(), () -> {
            emit("error", jsonMsg("channel disconnected"));
            ready = false;
            handler.removeCallbacksAndMessages(null);
            handler.postDelayed(() -> {
                try {
                    start();
                } catch (Exception e) {
                    emit("error", jsonMsg("re-init failed: " + rootCause(e)));
                }
            }, 1000);
        });
        if (channel == null) throw new IllegalStateException("WifiP2pManager.initialize returned null (Wi-Fi off?)");
        // A group left over from a previous session would look like a live connection.
        // Configure only after the removal completes: overlapping P2P commands fail with BUSY.
        manager.removeGroup(channel, new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                onReady();
            }

            @Override
            public void onFailure(int reason) {
                onReady(); // usually "no group"
            }
        });
    }

    private void onReady() {
        ready = true;
        if (deviceName != null) setDeviceName(deviceName);
        if (advertising) configure(); else applyWfdInfo(false, false);
    }

    void setName(String name) {
        if (name == null || name.isEmpty() || name.equals(deviceName)) return;
        deviceName = name;
        if (ready) setDeviceName(name);
    }

    void setAdvertising(boolean on) {
        if (on == advertising) return;
        advertising = on;
        if (!ready) return;
        if (on) {
            configure();
            emit("advertising", "{\"on\":true}");
        } else {
            pause();
            emit("advertising", "{\"on\":false}");
        }
    }

    private void configure() {
        handler.removeCallbacksAndMessages(null);
        // Android 16 creates the P2P interface on demand: the WFD info set here is stored and
        // applied when the interface comes up with the discovery request.
        applyWfdInfo(true, true);
        if (Build.VERSION.SDK_INT >= 33 && !approverAttached) addApprover();
        discover();
        if (Build.VERSION.SDK_INT >= 29) handler.postDelayed(this::syncDeviceName, 2000);
        handler.postDelayed(this::idleRefresh, IDLE_REFRESH_MS);
        handler.postDelayed(this::checkWfd, Build.VERSION.SDK_INT >= 29 ? WFD_CHECK_MS : WFD_REAPPLY_OLD_MS);
        handler.postDelayed(this::poll, POLL_MS);
    }

    /** Invisible to phones and no group, but the process (and its privileges) stays. */
    private void pause() {
        handler.removeCallbacksAndMessages(null);
        if (manager == null || channel == null) return;
        manager.stopPeerDiscovery(channel, null);
        applyWfdInfo(false, false);
        manager.removeGroup(channel, null);
        if (connected) {
            connected = false;
            connectedSourceIp = null;
            emit("disconnected", "{}");
        }
    }

    void stop() {
        handler.removeCallbacksAndMessages(null);
        if (manager == null || channel == null) return;
        try {
            manager.stopPeerDiscovery(channel, null);
            applyWfdInfo(false, false);
            manager.removeGroup(channel, null);
        } catch (Exception ignored) {
        }
    }

    void disconnect() {
        if (manager != null && channel != null) manager.removeGroup(channel, logListener("removeGroup"));
    }

    private static WifiP2pManager createManager() throws Exception {
        Class<?> sm = Class.forName("android.os.ServiceManager");
        IBinder binder = (IBinder) sm.getMethod("getService", String.class).invoke(null, "wifip2p");
        if (binder == null) throw new IllegalStateException("wifip2p service not found");
        Class<?> stub = Class.forName("android.net.wifi.p2p.IWifiP2pManager$Stub");
        IInterface service = (IInterface) stub.getMethod("asInterface", IBinder.class).invoke(null, binder);
        Class<?> iface = Class.forName("android.net.wifi.p2p.IWifiP2pManager");
        Constructor<WifiP2pManager> ctor = WifiP2pManager.class.getDeclaredConstructor(iface);
        ctor.setAccessible(true);
        return ctor.newInstance(service);
    }

    /** Renames the Wi-Fi Direct device only when it differs (the name is a system-wide setting). */
    private void syncDeviceName() {
        if (deviceName == null || deviceName.isEmpty() || Build.VERSION.SDK_INT < 29) return;
        manager.requestDeviceInfo(channel, device -> {
            if (device != null && !deviceName.equals(device.deviceName)) setDeviceName(deviceName);
        });
    }

    private void setDeviceName(String name) {
        try {
            Method m = WifiP2pManager.class.getMethod("setDeviceName",
                    WifiP2pManager.Channel.class, String.class, WifiP2pManager.ActionListener.class);
            m.invoke(manager, channel, name, logListener("setDeviceName"));
        } catch (Exception e) {
            emit("warn", jsonMsg("setDeviceName: " + rootCause(e)));
        }
    }

    private void applyWfdInfo(boolean enabled, boolean log) {
        try {
            Object info = WfdCompat.newInfo(enabled, !connected, RTSP_PORT, 300);
            WfdCompat.set(manager, channel, info, log ? logListener("setWfdInfo") : null);
        } catch (Exception e) {
            noteRefusal(e);
            lastError = "setWfdInfo: " + rootCause(e);
            emit("error", jsonMsg(lastError));
        }
    }

    /**
     * The firmware's own cast feature may overwrite the global WFD info. Re-apply ours only when
     * it actually differs (every change fires a system-wide broadcast). Before Android 10 the
     * current info can't be read: re-apply now and then.
     */
    private void checkWfd() {
        if (!advertising) return;
        if (Build.VERSION.SDK_INT >= 29) {
            manager.requestDeviceInfo(channel, device -> {
                if (device == null) return; // P2P interface down; stored info is applied when it comes up
                Object cur = WfdCompat.of(device);
                boolean ok = WfdCompat.isEnabled(cur)
                        && WfdCompat.deviceType(cur) == WfdCompat.DEVICE_TYPE_PRIMARY_SINK
                        && WfdCompat.controlPort(cur) == RTSP_PORT
                        && WfdCompat.isSessionAvailable(cur) == !connected;
                if (!ok) {
                    emit("warn", jsonMsg("WFD info was overwritten; re-applying"));
                    applyWfdInfo(true, false);
                }
            });
            handler.postDelayed(this::checkWfd, WFD_CHECK_MS);
        } else {
            if (!connected) applyWfdInfo(true, false);
            handler.postDelayed(this::checkWfd, WFD_REAPPLY_OLD_MS);
        }
    }

    // Android 13+: accept phones without the system's prompt. Kept in its own method so the
    // listener class (missing before Android 13) is only loaded there.
    private void addApprover() {
        try {
            manager.addExternalApprover(channel, MacAddress.BROADCAST_ADDRESS,
                    new WifiP2pManager.ExternalApproverRequestListener() {
                        @Override
                        public void onAttached(MacAddress deviceAddress) {
                            approverAttached = true;
                            emit("approver", "{\"state\":\"attached\"}");
                        }

                        @Override
                        public void onDetached(MacAddress deviceAddress, int reason) {
                            approverAttached = false;
                            emit("approver", "{\"state\":\"detached\",\"reason\":" + reason + "}");
                            // Detaches after each handled request (reason 0); re-arm. 1 = permanent failure.
                            if (reason != 1) handler.postDelayed(P2pController.this::rearmApprover, 500);
                        }

                        @Override
                        public void onConnectionRequested(int requestType, WifiP2pConfig config, WifiP2pDevice device) {
                            emit("request", "{\"type\":" + requestType + ",\"name\":\"" + esc(device.deviceName) + "\"}");
                            manager.setConnectionRequestResult(channel,
                                    MacAddress.fromString(device.deviceAddress),
                                    advertising ? WifiP2pManager.CONNECTION_REQUEST_ACCEPT
                                            : WifiP2pManager.CONNECTION_REQUEST_REJECT,
                                    logListener(advertising ? "accept" : "reject (not advertising)"));
                        }

                        @Override
                        public void onPinGenerated(MacAddress deviceAddress, String pin) {
                            emit("pin", "{\"pin\":\"" + esc(pin) + "\"}");
                        }
                    });
        } catch (Throwable e) {
            emit("warn", jsonMsg("addExternalApprover: " + rootCause(e)));
        }
    }

    private void rearmApprover() {
        if (Build.VERSION.SDK_INT >= 33 && !approverAttached) addApprover();
    }

    private void discover() {
        manager.discoverPeers(channel, new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
            }

            @Override
            public void onFailure(int reason) {
                // BUSY (2) happens while the framework is already discovering; harmless.
                if (reason != WifiP2pManager.BUSY) emit("warn", jsonMsg("discoverPeers failed: " + reason));
            }
        });
    }

    private void idleRefresh() {
        if (!advertising) return;
        // Discovery is what makes phones see us; it times out. Never while streaming: scans
        // steal airtime from the video.
        if (!connected) discover();
        handler.postDelayed(this::idleRefresh, IDLE_REFRESH_MS);
    }

    private void poll() {
        if (!advertising) return;
        manager.requestConnectionInfo(channel, info -> {
            if (info != null && info.groupFormed) {
                if (groupSinceMs == 0) groupSinceMs = android.os.SystemClock.elapsedRealtime();
                manager.requestGroupInfo(channel, group -> onGroup(info, group));
            } else {
                groupSinceMs = 0;
                if (connected) {
                    connected = false;
                    connectedSourceIp = null;
                    emit("disconnected", "{}");
                    applyWfdInfo(true, false);
                    discover();
                }
            }
        });
        handler.postDelayed(this::poll, POLL_MS);
    }

    private void onGroup(WifiP2pInfo info, WifiP2pGroup group) {
        if (!advertising) return;
        String iface = group != null ? group.getInterface() : null;
        String localIp = iface != null ? localIpv4(iface) : null;
        // One report per group: a second one (say the ARP entry appearing after the sink already
        // found the phone by scanning) would make the sink drop a working session.
        if (connected) return;
        String sourceIp;
        if (info.isGroupOwner) {
            sourceIp = iface != null ? findPeerIp(iface) : null;
            // The ARP table only knows the phone once it has sent us a packet, and a source
            // phone just waits for the sink to connect. Don't wait for that: report the group
            // with no address and the sink finds the phone by probing for its RTSP port.
            if (sourceIp == null) {
                if (android.os.SystemClock.elapsedRealtime() - groupSinceMs < PEER_IP_WAIT_MS) return;
                sourceIp = "";
            }
        } else {
            sourceIp = info.groupOwnerAddress != null ? info.groupOwnerAddress.getHostAddress() : null;
            if (sourceIp == null) return; // not settled yet; retry on next poll
        }
        connected = true;
        connectedSourceIp = sourceIp;
        String peerName = "";
        int port = RTSP_PORT;
        WifiP2pDevice peer = null;
        if (group != null) {
            if (info.isGroupOwner) {
                for (WifiP2pDevice d : group.getClientList()) {
                    peer = d;
                    break;
                }
            } else {
                peer = group.getOwner();
            }
        }
        if (peer != null) {
            peerName = peer.deviceName;
            int p = WfdCompat.controlPort(WfdCompat.of(peer));
            if (p > 0 && p < 65536) port = p;
        }
        manager.stopPeerDiscovery(channel, null);
        applyWfdInfo(true, false);
        emit("connected", "{\"sourceIp\":\"" + sourceIp + "\",\"localIp\":\"" + (localIp == null ? "" : localIp)
                + "\",\"iface\":\"" + esc(iface) + "\",\"go\":" + info.isGroupOwner
                + ",\"rtspPort\":" + port + ",\"peer\":\"" + esc(peerName) + "\"}");
    }

    private static String localIpv4(String iface) {
        try {
            NetworkInterface ni = NetworkInterface.getByName(iface);
            if (ni == null) return null;
            for (InetAddress a : Collections.list(ni.getInetAddresses())) {
                if (a instanceof Inet4Address) return a.getHostAddress();
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /**
     * We are group owner: the phone got its address from our DHCP server. Only a live
     * neighbour entry counts: a STALE one may be a previous phone (some units reuse the same
     * group interface name), and connecting there just times out.
     */
    private static String findPeerIp(String iface) {
        try {
            Process proc = new ProcessBuilder("ip", "neigh", "show", "dev", iface).start();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(proc.getInputStream()))) {
                String line;
                while ((line = r.readLine()) != null) {
                    String[] p = line.trim().split("\\s+");
                    if (p.length > 0 && p[0].matches("\\d+\\.\\d+\\.\\d+\\.\\d+")
                            && (line.contains("REACHABLE") || line.contains("DELAY") || line.contains("PROBE"))) return p[0];
                }
            }
            return null; // "ip" worked: no live entry yet
        } catch (Exception ignored) {
            // no "ip" tool: fall back to the ARP table below
        }
        return findPeerIpArp(iface);
    }

    private static String findPeerIpArp(String iface) {
        try (BufferedReader r = new BufferedReader(new FileReader("/proc/net/arp"))) {
            String line;
            r.readLine();
            while ((line = r.readLine()) != null) {
                String[] p = line.trim().split("\\s+");
                if (p.length >= 6 && p[5].equals(iface) && !"00:00:00:00:00:00".equals(p[3])) return p[0];
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private WifiP2pManager.ActionListener logListener(String what) {
        return new WifiP2pManager.ActionListener() {
            @Override
            public void onSuccess() {
                emit("ok", jsonMsg(what));
            }

            @Override
            public void onFailure(int reason) {
                lastError = what + " failed: " + reason;
                emit("error", jsonMsg(lastError));
            }
        };
    }

    private void emit(String type, String json) {
        listener.onEvent(type, json);
    }

    static String rootCause(Throwable t) {
        while (t.getCause() != null) t = t.getCause();
        return t.toString();
    }

    static String jsonMsg(String s) {
        return "{\"msg\":\"" + esc(s) + "\"}";
    }

    static String esc(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
    }
}
