# Shiina release shrinking rules (IMP-003).
# Keep optimization on, but never rename/remove reflective or
# externally-instantiated entry points the app relies on at runtime.

# Kotlin serialization: generated serializers are looked up by name/type.
-keepattributes Signature, InnerClasses, EnclosingMethod
-keepclassmembers class **$$serializer { *; }
-keepclassmembers class **$Companion { *; }
-keepclassmembers @kotlinx.serialization.Serializable class * { *; }
-keep,allowoptimization class *$$serializer
-keep,allowoptimization class *$Companion

# JSON-driven data classes persisted through kotlinx APIs still expose
# serializer() factories; keep those factories reachable.
-keepclassmembers class * {
    public static ** serializer(...);
    public static ** Companion;
}

# Android entry points are kept by manifest rules, but keep Shiina's named
# app/service/receiver/activity classes safe under R8.
-keep class com.example.shiina.MainActivity { *; }
-keep class com.example.shiina.ShiinaApplication { *; }
-keep class * extends android.app.Service { *; }
-keep class * extends android.content.BroadcastReceiver { *; }
-keep class * extends android.content.ContentProvider { *; }
-keep class * extends android.app.Activity { *; }

# JNI / native libraries (sherpa-onnx, proot, shiinarun): keep native methods.
-keepclasseswithmembernames class * {
    native <methods>;
}

# WebView JavaScript bridges are invoked by name from injected JS.
-keepclassmembers class * {
    @android.webkit.JavascriptInterface <methods>;
}

# Shizuku UserService is instantiated by reflection inside the privileged
# process (see ShizukuShellUserService). Keep its constructor + methods.
-keep class com.example.shiina.cap.phone.shell.ShizukuShellUserService { *; }
-keep class com.example.shiina.cap.phone.shell.ShellService { *; }

# Hidden-API reflection helpers in the shell package wrap framework classes
# by name; keep their member names stable.
-keep class com.example.shiina.cap.phone.shell.** { *; }

# Enum value/valueOf are used by persisted string ids.
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Protobuf generated lite classes (OTLP export) use reflection internally.
-keep class com.google.protobuf.** { *; }
-keep class io.opentelemetry.proto.** { *; }
-dontwarn com.google.protobuf.**
-dontwarn io.opentelemetry.proto.**

# OkHttp / Okio ship their own consumer rules; silence optional-platform warns.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn javax.annotation.**
-dontwarn kotlin.**
