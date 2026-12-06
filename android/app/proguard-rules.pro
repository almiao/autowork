-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

# Keep kotlinx.serialization serializers
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.autowork.voice.data.remote.**$$serializer { *; }
-keepclassmembers class com.autowork.voice.data.remote.** {
    *** Companion;
}
-keepclasseswithmembers class com.autowork.voice.data.remote.** {
    kotlinx.serialization.KSerializer serializer(...);
}
