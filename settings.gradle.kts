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
