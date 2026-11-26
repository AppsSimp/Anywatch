# Keep kotlinx.serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.anywatch.core.**$$serializer { *; }
-keepclassmembers class com.anywatch.core.** {
    *** Companion;
}
-keepclasseswithmembers class com.anywatch.core.** {
    kotlinx.serialization.KSerializer serializer(...);
}
