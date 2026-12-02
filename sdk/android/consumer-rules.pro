# Consumer ProGuard rules for NativeRPC
# These rules will be included in consuming apps

-keep class com.nativerpc.core.** { *; }
-keep class com.nativerpc.dsl.** { *; }
-keep class com.nativerpc.connection.** { *; }
-keep class com.nativerpc.webview.** { *; }
-keep class com.nativerpc.generated.NativeRPCGeneratedServiceRegistry { *; }
-keep @com.nativerpc.core.RPCServiceRegister class * { *; }
