# DriveDeck creates this by name (manifest meta-data ENTRY).
-keep class com.drivedeck.plugin.youtube.YouTubePlugin { <init>(); }
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}
# NewPipe engine rules come from :yt-engine (consumer-rules.pro).
