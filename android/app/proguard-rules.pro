# Keep kotlinx.serialization serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.agymobile.app.data.**$$serializer { *; }
-keepclassmembers class com.agymobile.app.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.agymobile.app.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
