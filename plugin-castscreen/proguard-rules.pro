# DriveDeck creates this by name (manifest meta-data ENTRY).
-keep class com.drivedeck.plugin.castscreen.CastScreenPlugin { <init>(); }
-keep class com.drivedeck.plugin.castscreen.PluginService { *; }

# The Miracast helper is started by name with app_process (shell / root user).
-keep class com.drivedeck.plugin.castscreen.helper.HelperMain { public static void main(java.lang.String[]); }

# Miracast setup: started by the system by name (bound from DriveDeck).
-keep class com.drivedeck.plugin.castscreen.setup.ShizukuStarterService { <init>(); }
# Shizuku.newProcess is hidden: called by reflection.
-keepclassmembers class rikka.shizuku.Shizuku { *** newProcess(...); }
# Conscrypt (Android 11 pairing only) loads its JNI and calls back into Java by name.
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**

# The AirPlay engine's native code calls back into these classes by name (JNI):
# keep their package, names and members exactly.
-keep class io.github.jqssun.airplay.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNull(...);
    public static void checkNotNullParameter(...);
    public static void checkNotNullExpressionValue(...);
}
