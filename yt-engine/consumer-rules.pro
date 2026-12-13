# Downloaded engine packs implement this interface: keep its name and methods.
-keep interface com.drivedeck.ytengine.api.Engine { *; }
# NewPipeExtractor (same rules as the NewPipe app).
-keep class org.schabi.newpipe.extractor.timeago.patterns.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-keep class com.google.protobuf.** { *; }
-keep class org.schabi.newpipe.extractor.services.youtube.protos.** { *; }
-dontwarn org.mozilla.javascript.tools.**
-dontwarn javax.script.**
-dontwarn java.beans.**
-dontwarn jdk.dynalink.**
-dontwarn org.jspecify.**
-dontwarn com.google.re2j.**
-dontwarn javax.annotation.**
-dontwarn org.slf4j.**
-dontwarn java.lang.management.**
