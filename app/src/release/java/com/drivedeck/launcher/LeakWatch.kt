package com.drivedeck.launcher

/** Release build: no-op (LeakCanary is a debug-only dependency). */
object LeakWatch {
    @Suppress("UNUSED_PARAMETER")
    fun watch(obj: Any, reason: String) = Unit
}
