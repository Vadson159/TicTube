# TicTube R8 / ProGuard configuration

# Keep NewPipeExtractor & Mozilla Rhino JS engine (used for YouTube signature/n-param decryption)
-keep class org.schabi.newpipe.extractor.** { *; }
-dontwarn org.schabi.newpipe.extractor.**

-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.** { *; }
-dontwarn org.mozilla.javascript.**
-dontwarn org.mozilla.classfile.**
-dontwarn java.beans.**
-dontwarn javax.lang.model.**

# NanoJson & Jsoup used by NewPipeExtractor
-keep class com.grack.nanojson.** { *; }
-keep class org.jsoup.** { *; }
-dontwarn org.jsoup.**

# Protobuf / Google Play Services Auth
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.android.gms.**

# Media3 reflection entrypoints
-dontnote androidx.media3.**
-dontwarn androidx.media3.**

# Keep Kotlin Coroutines debug/internal safety
-dontwarn kotlinx.coroutines.**

# Keep AndroidViewModel constructors used via reflection by ViewModelProvider
-keepclassmembers class * extends androidx.lifecycle.AndroidViewModel {
    public <init>(android.app.Application);
}
