# DriveDeck creates these by name (manifest meta-data ENTRY and MUSIC_VIEW).
-keep class com.drivedeck.plugin.visualizer.VisualizerPlugin { <init>(); }
-keep class com.drivedeck.plugin.visualizer.MusicVisualizer { <init>(); }
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}
