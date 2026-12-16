/*
 * Adapted from castku (https://github.com/yoelkh/castku), MIT License,
 * Copyright (c) 2026 yoelkh. Changes for DriveDeck Cast Screen: works as the shell
 * user or as root, on Android 6 and later.
 */
package com.drivedeck.plugin.castscreen.helper;

import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.os.Build;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * Context for a process started with app_process as the shell user (uid 2000) or root.
 * Framework services check that the calling uid owns the package it names, so everything
 * is attributed to com.android.shell (root's package name isn't checked).
 */
public final class FakeContext extends ContextWrapper {
    public static final String PACKAGE_NAME = "com.android.shell";

    private static FakeContext instance;

    public static synchronized FakeContext get() {
        if (instance == null) instance = new FakeContext(createSystemContext());
        return instance;
    }

    private FakeContext(Context base) {
        super(base);
    }

    private static Context createSystemContext() {
        try {
            Class<?> atClass = Class.forName("android.app.ActivityThread");
            Constructor<?> ctor = atClass.getDeclaredConstructor();
            ctor.setAccessible(true);
            Object thread = ctor.newInstance();
            Field current = atClass.getDeclaredField("sCurrentActivityThread");
            current.setAccessible(true);
            current.set(null, thread);
            fillConfigurationController(atClass, thread);
            Method getSystemContext = atClass.getDeclaredMethod("getSystemContext");
            return (Context) getSystemContext.invoke(thread);
        } catch (ReflectiveOperationException e) {
            throw new RuntimeException("Cannot create system context", e);
        }
    }

    /**
     * Android 12+: only ActivityThread.attach() creates the ConfigurationController, and we
     * never attach. Samsung's display code asks the thread for its configuration while the
     * system context is being created, and crashes without one (same fix as scrcpy).
     */
    private static void fillConfigurationController(Class<?> atClass, Object thread) {
        if (Build.VERSION.SDK_INT < 31) return;
        try {
            Class<?> internal = Class.forName("android.app.ActivityThreadInternal");
            Constructor<?> ctor = Class.forName("android.app.ConfigurationController").getDeclaredConstructor(internal);
            ctor.setAccessible(true);
            Field field = atClass.getDeclaredField("mConfigurationController");
            field.setAccessible(true);
            field.set(thread, ctor.newInstance(thread));
        } catch (ReflectiveOperationException | RuntimeException e) {
            // Most units don't need it: carry on, and leave a trace in the log.
            System.out.println("ConfigurationController: " + e);
        }
    }

    @Override
    public String getPackageName() {
        return PACKAGE_NAME;
    }

    @Override
    public String getOpPackageName() {
        return PACKAGE_NAME;
    }

    // Android 12+ only: never called on older versions, where the class doesn't exist.
    @Override
    public AttributionSource getAttributionSource() {
        return new AttributionSource.Builder(android.os.Process.myUid()).setPackageName(PACKAGE_NAME).build();
    }

    @Override
    public Context getApplicationContext() {
        return this;
    }

    // Android 14+: WifiP2pManager builds its AttributionSource from createDeviceContext(0);
    // without this it would come from the bare system context (package "android").
    @Override
    public Context createDeviceContext(int deviceId) {
        return this;
    }

    static int sdk() {
        return Build.VERSION.SDK_INT;
    }
}
