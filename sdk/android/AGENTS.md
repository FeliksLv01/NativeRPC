# Android SDK (`sdk/android`)

Standalone Kotlin Android SDK (`com.nativerpc`) and KSP annotation processor (`com.nativerpc.processor`).

## Structure

- `build.gradle.kts` / `settings.gradle.kts` — Android library (`namespace = "com.nativerpc"`) + `:processor` subproject
- `src/main/kotlin/com/nativerpc/`:
  - `core/` — `NativeRPCServiceCenter`, `NativeRPCService`, `NativeRPCStub`, `NativeRPCContext`, `NativeRPCHost`, `NativeRPCPostResponseAction`, `NativeRPCTraceEvent`, `NativeRPCMessage`, `NativeRPCError`, `RPCServiceRegister`, `NativeRPCServiceRegistry`, `RPCServiceRegistryRoot`
  - `dsl/` — `ServiceDefinition`, `ServiceDefinitionBuilder`, `NativeRPCSerialization`
  - `connection/` — `NativeRPCConnection`, `CallbackConnection`, `InMemoryConnectionPair`
  - `event/` — `CrossPlatformEvent`
  - `webview/` — `WebViewNativeRPCBridge`
- `processor/` — KSP `NativeRPCServiceProcessor` generating `com.nativerpc.generated.NativeRPCGeneratedServiceRegistry`
- `src/test/kotlin/com/nativerpc/` — JUnit 4 + coroutine unit tests

## KSP Auto-Registration

1. Annotate service classes with `@RPCServiceRegister("serviceName")`.
2. Annotate an app-module entry class with `@RPCServiceRegistryRoot` (library modules can set KSP arg `nativeRpc.registryClassName`).
3. Call `NativeRPCGeneratedServiceRegistry.registerAll()` at startup.
