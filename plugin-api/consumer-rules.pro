# Plugins call these classes by name from their own APKs: never rename or strip them.
-keep class com.drivedeck.plugin.api.** { *; }
