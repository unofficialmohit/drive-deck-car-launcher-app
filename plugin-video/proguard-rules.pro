# DriveDeck creates this by name (manifest meta-data ENTRY).
-keep class com.drivedeck.plugin.video.VideoPlugin { <init>(); }
# libVLC's native code calls back into these classes by name.
-keep class org.videolan.libvlc.** { *; }
-keep class org.videolan.medialibrary.** { *; }
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}

# Other plugins get VLC through this (manifest meta-data VIDEO_PLAYER).
-keep class com.drivedeck.plugin.video.VlcVideoProvider { <init>(); }
