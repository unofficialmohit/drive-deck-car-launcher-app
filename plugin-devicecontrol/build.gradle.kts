import java.util.Properties

// DriveDeck plugin: Device Control. A separate APK that DriveDeck finds and
// opens inside its own Plugins tab. Lets a phone (running the Device Control
// phone app) view and touch-control this unit's screen, or show this unit
// its own screen, over the LAN. Must be signed with the same key as DriveDeck.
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
    namespace = "com.drivedeck.plugin.devicecontrol"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.drivedeck.plugin.devicecontrol"
        minSdk = 24 // AccessibilityService.dispatchGesture needs API 24+
        targetSdk = 34
        versionCode = pluginVersionCode
        versionName = pluginVersionName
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
    // DriveDeck-Plugin-DeviceControl-1.0.0-release.apk
    archivesName.set("DriveDeck-Plugin-DeviceControl-$pluginVersionName")
}

dependencies {
    // Provided by DriveDeck at runtime; never bundled.
    compileOnly(project(":plugin-api"))
    implementation(project(":device-control-protocol"))
}

// CI reads this to name the plugin's release tag.
tasks.register("printVersionName") {
    val v = pluginVersionName
    doLast { println(v) }
}
