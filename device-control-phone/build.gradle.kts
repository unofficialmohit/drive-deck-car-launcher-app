import java.util.Properties

// Device Control, phone app: view/control a DriveDeck unit, or share this
// phone's screen to one, over the LAN. Standalone — not a DriveDeck plugin,
// installed directly on the phone.
plugins {
    id("com.android.application")
}

val appVersionCode = 1
val appVersionName = "1.0.0"

// Reuses the project's signing config for convenience (not required: this app
// isn't loaded through DriveDeck's signature-trust plugin system).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.drivedeck.devicecontrol.phone"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.drivedeck.devicecontrol.phone"
        minSdk = 26 // modern Wireless-Debugging-era phones only; MediaProjection/AccessibilityService need 24+ anyway
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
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
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/*.version", "kotlin/**")
    }

    androidResources {
        localeFilters += listOf("en")
    }
}

base {
    archivesName.set("DriveDeck-DeviceControl-$appVersionName")
}

dependencies {
    implementation(project(":device-control-protocol"))
}

tasks.register("printVersionName") {
    val v = appVersionName
    doLast { println(v) }
}
