# DriveDeck R8 rules

# Strip all android.util.Log calls from release builds.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
    public static int w(...);
    public static int e(...);
    public static boolean isLoggable(java.lang.String, int);
}

# Kotlin null-check intrinsics carry parameter names; drop them.
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
    public static void checkParameterIsNotNull(...);
    public static void checkExpressionValueIsNotNull(...);
}

# Custom views are referenced from XML by class name (AGP keeps these
# automatically via aapt rules; listed here for clarity).
-keep class com.drivedeck.launcher.ui.** extends android.view.View {
    public <init>(android.content.Context, android.util.AttributeSet);
}

# Mapsforge: keep the render-theme classes and androidsvg intact (cheap insurance;
# re-check with the release build on the head unit).
-keep class org.mapsforge.map.rendertheme.** { *; }
-keep class com.caverock.androidsvg.** { *; }
-dontwarn com.caverock.androidsvg.**
-dontwarn org.mapsforge.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**

# MapEngine.releaseTileBitmaps() reads this field by name.
-keepclassmembers class org.mapsforge.map.android.graphics.AndroidTileBitmap {
    private static final java.util.Map reusableTileBitmaps;
}
