# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt

-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class org.openplayer.**$$serializer { *; }
-keepclassmembers class org.openplayer.** {
    *** Companion;
}
-keepclasseswithmembers class org.openplayer.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Ktor & Coroutines
-dontwarn io.ktor.**
-dontwarn kotlinx.coroutines.**

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }

# Google Play Billing Library
-keep class com.android.billingclient.api.** { *; }

# Google Cast SDK OptionsProvider (instantiated via reflection from AndroidManifest)
-keep class org.openplayer.android.cast.OpenPlayerCastOptionsProvider {
    public <init>();
}
-keep class com.google.android.gms.cast.** { *; }
