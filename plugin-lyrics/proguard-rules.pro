# DriveDeck creates these by name (manifest meta-data ENTRY and LYRICS).
-keep class com.drivedeck.plugin.lyrics.LyricsPlugin { <init>(); }
-keep class com.drivedeck.plugin.lyrics.LyricsScreen { <init>(); }
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}
