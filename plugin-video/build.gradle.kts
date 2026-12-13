import java.util.Properties

// DriveDeck plugin: Video player (libVLC). A separate APK that DriveDeck finds and opens inside
// its own Plugins tab. Must be signed with the same key as DriveDeck.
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
    namespace = "com.drivedeck.plugin.video"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.drivedeck.plugin.video"
        minSdk = 21
        targetSdk = 34
        versionCode = pluginVersionCode
        versionName = pluginVersionName
        // libVLC is native: only the ARM builds head units use (keeps the APK smaller).
    }

    // One APK per processor type, like DriveDeck: install the one matching DriveDeck's
    // (armeabi-v7a for 32-bit units). libVLC is ~15 MB per type.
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
        // DriveDeck loads libVLC from this plugin's installed lib folder: libraries must be extracted.
        jniLibs.useLegacyPackaging = true
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/*.version", "kotlin/**")
    }

    androidResources {
        localeFilters += listOf("en")
    }
}

base {
    // DriveDeck-Plugin-Video-1.0.0-release.apk
    archivesName.set("DriveDeck-Plugin-Video-$pluginVersionName")
}

dependencies {
    // Provided by DriveDeck at runtime; never bundled.
    compileOnly(project(":plugin-api"))
    // VLC's engine: plays almost any video/audio format, subtitles included.
    implementation("org.videolan.android:libvlc-all:3.7.8")
}

// CI reads this to name the plugin's release tag.
tasks.register("printVersionName") {
    val v = pluginVersionName
    doLast { println(v) }
}
