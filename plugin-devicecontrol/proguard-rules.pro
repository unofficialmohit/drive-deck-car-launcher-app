# DriveDeck loads the entry class by name, and the OS starts the manifest
# components (services, activities) by name too: keep them all.
-keep class com.drivedeck.plugin.devicecontrol.DeviceControlPlugin { public *; }
-keep class com.drivedeck.plugin.devicecontrol.DeviceControlService { *; }
-keep class com.drivedeck.plugin.devicecontrol.CaptureRequestActivity { *; }
-keep class com.drivedeck.plugin.devicecontrol.DisplayActivity { *; }
-keep class com.drivedeck.plugin.devicecontrol.ControlAccessibilityService { *; }
-keep class com.drivedeck.devicecontrol.protocol.** { *; }
