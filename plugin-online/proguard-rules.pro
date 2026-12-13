# DriveDeck creates this by name (manifest meta-data ENTRY).
-keep class com.drivedeck.plugin.online.OnlinePlugin { <init>(); }
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}
