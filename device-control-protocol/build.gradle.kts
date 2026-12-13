// Shared wire protocol for Device Control: used by both the head-unit plugin
// and the phone app, so the two sides can never drift apart on the format.
// Pure Kotlin/JVM (sockets and streams only) — no Android framework dependency.
plugins {
    id("com.android.library")
}

android {
    namespace = "com.drivedeck.devicecontrol.protocol"
    compileSdk = 36

    defaultConfig {
        minSdk = 21
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
