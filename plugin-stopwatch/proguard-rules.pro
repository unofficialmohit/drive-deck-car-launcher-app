# DriveDeck creates the entry class by name (manifest meta-data).
-keep class com.drivedeck.plugin.stopwatch.StopwatchPlugin { <init>(); }
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}
