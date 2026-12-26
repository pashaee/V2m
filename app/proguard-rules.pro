# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# OPT-001: conservative first phase. App code is kept as is (Gson/reflection/JNI callbacks); only third-party
# libraries are shrunk.
-keep class com.v2ray.ang.** { *; }

# gomobile core: JNI looks these classes and their methods up by name.
-keep class go.** { *; }
-keep class libv2ray.** { *; }
-keepclasseswithmembernames class * { native <methods>; }

# MMKV is native-backed.
-keep class com.tencent.mmkv.** { *; }

# Gson reflection.
-keepattributes Signature,*Annotation*,InnerClasses,EnclosingMethod
-keep class com.google.gson.reflect.TypeToken { *; }
-keep class * extends com.google.gson.reflect.TypeToken

# WorkManager instantiates workers by class name (also in the :bg process).
-keep class * extends androidx.work.ListenableWorker { <init>(...); }
-keep class androidx.work.multiprocess.** { *; }

# Keep readable crash traces.
-keepattributes SourceFile,LineNumberTable