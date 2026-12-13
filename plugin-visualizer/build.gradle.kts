import java.util.Properties

// DriveDeck plugin: Visualizer. A separate APK that DriveDeck finds and opens inside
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
    namespace = "com.drivedeck.plugin.visualizer"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.drivedeck.plugin.visualizer"
        minSdk = 21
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
    // DriveDeck-Plugin-Visualizer-1.0.0-release.apk
    archivesName.set("DriveDeck-Plugin-Visualizer-$pluginVersionName")
}

dependencies {
    // Provided by DriveDeck at runtime; never bundled.
    compileOnly(project(":plugin-api"))
}

// CI reads this to name the plugin's release tag.
tasks.register("printVersionName") {
    val v = pluginVersionName
    doLast { println(v) }
}
