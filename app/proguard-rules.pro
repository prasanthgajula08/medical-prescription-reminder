-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

# Keep kotlinx.serialization serializers & models
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.rxpulse.app.model.**$$serializer { *; }
-keepclassmembers class com.rxpulse.app.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.rxpulse.app.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Keep BroadcastReceivers and WorkManager classes
-keep class com.rxpulse.app.reminder.** { *; }
-keep class * extends androidx.work.Worker { *; }
-keep class * extends androidx.work.CoroutineWorker { *; }

# ML Kit Text Recognition
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**
-dontwarn org.codehaus.mojo.animal_sniffer.IgnoreJRERequirement
