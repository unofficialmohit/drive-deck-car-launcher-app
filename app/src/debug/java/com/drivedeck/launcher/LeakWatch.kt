package com.drivedeck.launcher

import leakcanary.AppWatcher

/** Debug build: hand objects that should now be garbage to LeakCanary. */
object LeakWatch {
    fun watch(obj: Any, reason: String) {
        AppWatcher.objectWatcher.expectWeaklyReachable(obj, reason)
    }
}
