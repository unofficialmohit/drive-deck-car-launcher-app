// The contract between DriveDeck and its plugins. DriveDeck bundles it;
// plugins use it as compileOnly, so at runtime they get DriveDeck's copy
// (one set of classes, no casting problems across class loaders).
plugins {
    id("com.android.library")
}

android {
    namespace = "com.drivedeck.plugin.api"
    compileSdk = 36
    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
