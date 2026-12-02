# ProGuard rules for NativeRPC Android SDK
-keepattributes *Annotation*

-keep class com.nativerpc.core.** { *; }
-keep class com.nativerpc.dsl.** { *; }
-keep class com.nativerpc.connection.** { *; }
-keep class com.nativerpc.webview.** { *; }
-keep class com.nativerpc.generated.NativeRPCGeneratedServiceRegistry { *; }
-keep @com.nativerpc.core.RPCServiceRegister class * { *; }

# kotlinx.serialization
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.nativerpc.**$$serializer { *; }
-keepclassmembers class com.nativerpc.** {
    *** Companion;
}
-keepclasseswithmembers class com.nativerpc.** {
    kotlinx.serialization.KSerializer serializer(...);
}
