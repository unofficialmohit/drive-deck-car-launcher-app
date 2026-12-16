import java.util.Properties

// DriveDeck plugin: Cast Screen. A separate APK that DriveDeck finds and opens in
// its Plugins tab. Turns the head unit into a receiver for AirPlay (iPhone screen
// mirroring and video), Miracast ("Cast" / "Smart View" on Android phones and
// Windows) and DLNA (video links from apps). Must be signed with the same key as
// DriveDeck.
//
// Licence: GPL-3.0 (see LICENSE). The AirPlay part links UxPlay, which is GPL-3.0;
// the Miracast and DLNA parts are adapted from MIT-licensed projects (see NOTICE.md).
plugins {
    id("com.android.application")
}

val pluginVersionCode = 1
val pluginVersionName = "1.0.0"

// Same signing as the launcher (keystore.properties in the project root, else the debug key).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.drivedeck.plugin.castscreen"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.drivedeck.plugin.castscreen"
        minSdk = 23 // the AirPlay engine (UxPlay) needs API 23+
        targetSdk = 34
        versionCode = pluginVersionCode
        versionName = pluginVersionName
    }

    // The AirPlay engine ships native code per ABI: one APK per head-unit CPU.
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a")
            isUniversalApk = false
        }
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        // DriveDeck loads the plugin's native libraries from its installed lib folder.
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/*.version", "kotlin/**")
    }

    androidResources {
        localeFilters += listOf("en")
    }
}

base {
    // DriveDeck-Plugin-CastScreen-1.0.0-arm64-v8a-release.apk
    archivesName.set("DriveDeck-Plugin-CastScreen-$pluginVersionName")
}

dependencies {
    // Provided by DriveDeck at runtime; never bundled.
    compileOnly(project(":plugin-api"))

    // Built-in player for links (DLNA, AirPlay video) when VLC isn't chosen / installed.
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")

    // Miracast setup: Shizuku path (MIT) and TLS exporter for Wireless debugging pairing on
    // Android 11 (Apache-2.0; Android 12+ uses the platform's own TLS).
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    implementation("org.conscrypt:conscrypt-android:2.5.3")
}

// CI reads this to name the plugin's release tag.
tasks.register("printVersionName") {
    val v = pluginVersionName
    doLast { println(v) }
}
