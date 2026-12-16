pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // NewPipeExtractor (YouTube plugin) is published on JitPack only.
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.TeamNewPipe.*") } }
    }
}
rootProject.name = "DriveDeck"
include(":app")
include(":plugin-api")
// Sample plugins: each builds its own APK.
include(":plugin-compass")
include(":plugin-stopwatch")
include(":plugin-visualizer")
include(":plugin-lyrics")
include(":plugin-pattern")
include(":plugin-online")
include(":plugin-video")
include(":plugin-youtube")
// The YouTube plugin's NewPipe engine (bundled, and built as a downloadable pack).
include(":yt-engine")
// Device Control: a plugin (head unit) and a standalone companion app (phone)
// that share a screen and touch-control protocol over the LAN.
include(":device-control-protocol")
include(":plugin-devicecontrol")
include(":device-control-phone")
// Cast Screen: AirPlay / Miracast / DLNA receiver (GPL-3.0).
include(":plugin-castscreen")
