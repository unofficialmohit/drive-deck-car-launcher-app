# DriveDeck creates these by name (manifest meta-data ENTRY and BACKGROUND).
-keep class com.drivedeck.plugin.pattern.PatternPlugin { <init>(); }
-keep class com.drivedeck.plugin.pattern.PatternBackground { <init>(); }
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}
