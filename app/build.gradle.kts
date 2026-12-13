import com.android.build.api.variant.FilterConfiguration
import java.util.Properties

plugins {
    id("com.android.application")
}

// ---------------------------------------------------------------------------
// Versioning. Every ABI APK gets its own versionCode = base * 10 + abiCode,
// so 32-bit and 64-bit builds never clash and a 64-bit device always prefers
// the arm64 APK when several are offered (e.g. by a store).
// ---------------------------------------------------------------------------
val baseVersionCode = 2
val baseVersionName = "1.0.1"

val abiCodes = mapOf(
    "armeabi-v7a" to 1, // 32-bit ARM  (most 1–1.5 GB head units)
    "x86" to 2,         // 32-bit Intel (rare head units, emulators)
    "arm64-v8a" to 3,   // 64-bit ARM
    "x86_64" to 4,      // 64-bit Intel (emulators)
)

// Optional real release key: create keystore.properties in the project root
// (storeFile, storePassword, keyAlias, keyPassword). Without it, release
// builds are signed with the debug key so they still install for testing.
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "com.drivedeck.launcher"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.drivedeck.launcher"
        minSdk = 21
        targetSdk = 34
        versionCode = baseVersionCode
        versionName = baseVersionName
        vectorDrawables.useSupportLibrary = false
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // One APK per CPU type + one universal APK that runs everywhere.
    splits {
        abi {
            isEnable = true
            reset()
            include(*abiCodes.keys.toTypedArray())
            isUniversalApk = true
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
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = if (keystoreProps.isNotEmpty()) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        buildConfig = true
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/*.kotlin_module",
            "META-INF/*.version",
            "kotlin/**",
            "DebugProbesKt.bin",
        )
    }

    androidResources {
        // Only ship English strings; keeps the APK small.
        localeFilters += listOf("en")
    }
}

base {
    // Produces e.g. DriveDeck-1.0.0-armeabi-v7a-release.apk
    archivesName.set("DriveDeck-$baseVersionName")
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .find { it.filterType == FilterConfiguration.FilterType.ABI }
                ?.identifier
            val abiCode = abiCodes[abi] ?: 0 // universal APK = 0
            output.versionCode.set(baseVersionCode * 10 + abiCode)
        }
    }
}

dependencies {
    // Plugin contract shared with the separate plugin APKs (see :plugin-api).
    implementation(project(":plugin-api"))
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.media:media:1.7.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    // Offline vector maps. Pure Java (no native code), so every ABI APK works.
    implementation("org.mapsforge:mapsforge-map-android:0.25.0")

    // Debug builds only: reports leaked Activities/Views/Services. Never in release.
    debugImplementation("com.squareup.leakcanary:leakcanary-android:2.14")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
}

// CI reads this to name the launcher's release tag.
tasks.register("printVersionName") {
    val v = baseVersionName
    doLast { println(v) }
}
