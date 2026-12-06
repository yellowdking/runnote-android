# RunNote Android ProGuard / R8 rules

# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.yellowdking.runnote.**$$serializer { *; }
-keepclassmembers class com.yellowdking.runnote.** {
    *** Companion;
}
-keepclasseswithmembers class com.yellowdking.runnote.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.yellowdking.synctool.**$$serializer { *; }
-keepclassmembers class com.yellowdking.synctool.** {
    *** Companion;
}
-keepclasseswithmembers class com.yellowdking.synctool.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepattributes Signature, Exceptions

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**

# BouncyCastle (if bundled)
-dontwarn org.bouncycastle.**

# Sherpa-ONNX JNI & ML Kit
-keep class com.k2fsa.sherpa.onnx.** { *; }
-dontwarn com.google.mlkit.**
