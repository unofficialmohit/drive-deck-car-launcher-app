import java.util.Properties

// DriveDeck plugin: YouTube. A separate APK that DriveDeck finds and opens inside
// its own Plugins tab. Must be signed with the same key as DriveDeck.
plugins {
    id("com.android.application")
}

val pluginVersionCode = 2
val pluginVersionName = "1.1.0"

// Same signing as the launcher (keystore.properties in the project root, else the debug key).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.drivedeck.plugin.youtube"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.drivedeck.plugin.youtube"
        // NewPipeExtractor needs Java 8+ APIs (java.time…): desugared below for older units.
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
        isCoreLibraryDesugaringEnabled = true
    }

    packaging {
        resources.excludes += setOf("META-INF/*.kotlin_module", "META-INF/*.version", "kotlin/**", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }

    androidResources {
        localeFilters += listOf("en")
    }

    lint {
        // Media3 marks much of ExoPlayer "unstable API"; that's fine for a plugin.
        disable += "UnsafeOptInUsageError"
    }
}

base {
    // DriveDeck-Plugin-YouTube-1.0.0-release.apk
    archivesName.set("DriveDeck-Plugin-YouTube-$pluginVersionName")
}

dependencies {
    // Provided by DriveDeck at runtime; never bundled.
    compileOnly(project(":plugin-api"))
    // YouTube search, video details and stream links without an API key (NewPipeExtractor,
    // behind a stable interface so "Update sources" can swap in a newer engine pack).
    implementation(project(":yt-engine"))
    // Built-in player.
    implementation("androidx.media3:media3-exoplayer:1.8.0")
    implementation("androidx.media3:media3-exoplayer-dash:1.8.0")
    implementation("androidx.media3:media3-exoplayer-hls:1.8.0")
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
}

// CI reads this to name the plugin's release tag.
tasks.register("printVersionName") {
    val v = pluginVersionName
    doLast { println(v) }
}
