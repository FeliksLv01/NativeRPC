# React Native

The New Architecture adapter binds a mounted React view to the native service registry. A page owns a connection, service instances, event subscriptions and pending calls. Register services with the same Swift macros or Kotlin KSP registry used by the Flutter and WebView transports.

## Install from a checkout

Add `connections/react-native` as a local npm dependency of your RN app. The JavaScript package name is `@nativerpc/react-native`. The native module name is `NativeRPC`. The example uses React Native 0.88.1.

**iOS (SwiftPM).** Add the repository root as a Swift package and link the `NativeRPCKit` product to the app target. Add `ios/RCTNativeRPC.mm` from this adapter to that target's Compile Sources. Add `$(OBJROOT)/GeneratedModuleMaps-$(PLATFORM_NAME)` to the target's Header Search Paths, keeping `$(inherited)`. This lets Objective-C++ import the Swift package's generated compatibility header.

For a pure SwiftPM RN host, include the spec in the app's RN Codegen inputs. If the app has no other specs, this app-level package.json configuration is sufficient:

```json
{
  "codegenConfig": {
    "name": "NativeRPCSpec",
    "type": "modules",
    "jsSrcsDir": "node_modules/@nativerpc/react-native/src"
  }
}
```

Run the RN SwiftPM setup or update for your app and build the app scheme. The adapter imports the resulting `NativeRPCSpec/NativeRPCSpec.h`. At startup, call `NativeRPCServiceCenter.shared.autoScan()` after linking the macro-registered services. Targets that declare a macro-registered service need `-enable-experimental-feature SymbolLinkageMarkers` in Other Swift Flags.

**Android.** Follow the [Android SDK setup](../../README.md#android-gradle--ksp) to include `:nativerpc-sdk`, the Kotlin serialization Gradle plugin and the KSP processor. RN CLI autolinking includes `NativeRPCPackage` and Codegen generates the Java base class and JNI bindings. Register the host's generated service registry before opening the first page.

## Calls and events

Generate the example client from the repository root:

```sh
node codegen/generate.ts --config connections/react-native/example/codegen.json
```

In a mounted, non-collapsible view, open a connection with its React tag. List services that expose caller-thread methods so their instances can be created on the UI thread before the first synchronous call.

```ts
const client = await openNativeRPC(viewTag, ['counter']);
const counter = new CounterRPCService(client);
try {
  const version = counter.getVersion();
  const unsubscribe = await counter.onCountChanged(({count}) => console.log(count));
  await counter.increment();
  await unsubscribe();
} finally {
  await client.close();
}
```

A contract method returning `T` generates a synchronous TypeScript method. Implement it with `CallerFunction` and keep the handler short and thread-safe. It runs on the calling JS thread. A contract returning `Promise<T>` uses async dispatch and can use the normal UI-thread or background execution policy. Both paths use the service instance for the page. Data travels as JSON. Closing the page rejects outstanding JS calls and releases its subscriptions. Close the client during unmount, including when opening finishes after unmount.

[CounterScreen.tsx](example/CounterScreen.tsx) handles mounting, cleanup and event delivery. To run it in a host, link the existing [Swift counter and DTOs](../flutter/native_rpc_flutter/example/ios/Runner/) or [Kotlin counter](../flutter/native_rpc_flutter/example/android/app/src/main/kotlin/com/nativerpc/native_rpc_example/CounterService.kt), register the service, and render the screen. Within an app, import the adapter from `@nativerpc/react-native`.
