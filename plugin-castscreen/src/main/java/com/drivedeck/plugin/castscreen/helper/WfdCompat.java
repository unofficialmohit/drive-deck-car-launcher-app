package com.drivedeck.plugin.castscreen.helper;

import android.net.wifi.p2p.WifiP2pDevice;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Wi-Fi Display info across Android versions. WifiP2pWfdInfo became public in Android 11
 * (API 30); before that the class existed hidden, with older method names
 * (setWfdEnabled / isWfdEnabled, WifiP2pManager.setWFDInfo, WifiP2pDevice.wfdInfo).
 * The helper runs outside any app, so hidden APIs are reachable by reflection.
 */
final class WfdCompat {
    static final int DEVICE_TYPE_WFD_SOURCE = 0;
    static final int DEVICE_TYPE_PRIMARY_SINK = 1;
    static final int DEVICE_TYPE_SECONDARY_SINK = 2;
    static final int DEVICE_TYPE_SOURCE_OR_PRIMARY_SINK = 3;

    private WfdCompat() {
    }

    static Object newInfo(boolean enabled, boolean sessionAvailable, int port, int maxMbps) throws Exception {
        Class<?> c = Class.forName("android.net.wifi.p2p.WifiP2pWfdInfo");
        Object info = c.getConstructor().newInstance();
        invokeFirst(info, new String[]{"setEnabled", "setWfdEnabled"}, boolean.class, enabled);
        if (enabled) {
            invokeFirst(info, new String[]{"setDeviceType"}, int.class, DEVICE_TYPE_PRIMARY_SINK);
            invokeFirst(info, new String[]{"setSessionAvailable"}, boolean.class, sessionAvailable);
            invokeFirst(info, new String[]{"setControlPort"}, int.class, port);
            invokeFirst(info, new String[]{"setMaxThroughput"}, int.class, maxMbps);
            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    invokeFirst(info, new String[]{"setContentProtectionSupported"}, boolean.class, false);
                } catch (Exception ignored) {
                }
            }
        }
        return info;
    }

    static void set(WifiP2pManager m, WifiP2pManager.Channel ch, Object info, WifiP2pManager.ActionListener l) throws Exception {
        Class<?> c = Class.forName("android.net.wifi.p2p.WifiP2pWfdInfo");
        for (String name : new String[]{"setWfdInfo", "setWFDInfo"}) {
            try {
                Method method = WifiP2pManager.class.getMethod(name, WifiP2pManager.Channel.class, c, WifiP2pManager.ActionListener.class);
                method.invoke(m, ch, info, l);
                return;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException("setWfdInfo");
    }

    /** The device's current WFD info, or null. */
    static Object of(WifiP2pDevice d) {
        if (d == null) return null;
        try {
            Method m = WifiP2pDevice.class.getMethod("getWfdInfo");
            return m.invoke(d);
        } catch (Exception ignored) {
        }
        try {
            Field f = WifiP2pDevice.class.getField("wfdInfo");
            return f.get(d);
        } catch (Exception ignored) {
        }
        return null;
    }

    static boolean isEnabled(Object info) {
        if (info == null) return false;
        Object v = callFirst(info, "isEnabled", "isWfdEnabled");
        return v instanceof Boolean && (Boolean) v;
    }

    static int deviceType(Object info) {
        Object v = callFirst(info, "getDeviceType");
        return v instanceof Integer ? (Integer) v : -1;
    }

    static int controlPort(Object info) {
        Object v = callFirst(info, "getControlPort");
        return v instanceof Integer ? (Integer) v : -1;
    }

    static boolean isSessionAvailable(Object info) {
        Object v = callFirst(info, "isSessionAvailable");
        return v instanceof Boolean && (Boolean) v;
    }

    private static Object callFirst(Object target, String... names) {
        if (target == null) return null;
        for (String n : names) {
            try {
                return target.getClass().getMethod(n).invoke(target);
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static void invokeFirst(Object target, String[] names, Class<?> type, Object arg) throws Exception {
        for (String n : names) {
            try {
                target.getClass().getMethod(n, type).invoke(target, arg);
                return;
            } catch (NoSuchMethodException ignored) {
            }
        }
        throw new NoSuchMethodException(names[0]);
    }
}
