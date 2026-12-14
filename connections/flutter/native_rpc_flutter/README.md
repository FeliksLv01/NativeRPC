# native_rpc_flutter

Flutter transport plugin for [NativeRPC](https://github.com/FeliksLv01/NativeRPC).

Provides a high-performance **`dart:ffi` + Positional Binary** transport (`NativeRPCFFIClient` over 6 fixed C ABI symbols on iOS SwiftPM and Android JNI `libnative_rpc_ffi.so`, supporting both synchronous and asynchronous calls through `NativeRPCStub`) with automatic fallback to a dedicated `BasicMessageChannel<String?>("native_rpc")` (single-pass JSON parsing, `reset`/`close` handshake, ref-counted event streams, interactive `waitForUser` scoping, and Android `NativeRPCHost` adapters).

## Shared Flutter sessions

Generated calls through `NativeRPCFFIClient.shared` share one service instance per service with
`NativeRPCClient.shared`. Subscriptions and JSON calls use the message channel. The channel attaches
to the same native session using an optional `ffiScope` in the reset handshake. Await subscription
acknowledgement before relying on an event from a subsequent call.

The first synchronous call to a cold service may need the platform main thread to create it.
Use `open(syncServices: ...)` before the first call to prewarm known services. For services that
require a bound host, initialize the channel through an async call first. Use `await NativeRPC.dispose()`
to release both transports. Clients created with `NativeRPCFFIClient.tryCreate()` own separate sessions.

## Installation

```yaml
dependencies:
  native_rpc_flutter:
    git:
      url: https://github.com/FeliksLv01/NativeRPC.git
      path: connections/flutter/native_rpc_flutter
```

### iOS Setup (SwiftPM)

`native_rpc_flutter` ships `ios/native_rpc_flutter/Package.swift` which depends directly on `NativeRPCKit`. At app startup (e.g., `AppDelegate.swift`), scan `@RPCServiceRegister` services:

```swift
import NativeRPCKit

NativeRPCServiceCenter.shared.autoScan()
```

### Android Setup (Gradle + KSP)

In your host app's `android/settings.gradle.kts`, include `:nativerpc-sdk` (and `:nativerpc-processor` for KSP auto-registration):

```kotlin
include(":nativerpc-sdk")
project(":nativerpc-sdk").projectDir = file("path/to/NativeRPC/sdk/android")
include(":nativerpc-processor")
project(":nativerpc-processor").projectDir = file("path/to/NativeRPC/sdk/android/processor")
```

In `MainActivity.kt`, annotate with `@RPCServiceRegistryRoot` and call:

```kotlin
NativeRPCGeneratedServiceRegistry.registerAll()
```

## Usage

```dart
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

// Generated typed clients use NativeRPCClient.shared directly:
final count = await NativeRPCClient.shared.call('counter.increment');

// Or use the NativeRPC convenience facade:
final next = await NativeRPC.call<int>('counter.increment');

final sub = NativeRPCClient.shared.events('counter.countChanged').listen((payload) {
  print('Event: $payload');
});

await sub.cancel();
await NativeRPCClient.shared.dispose();
```

## Running Tests

```bash
export PUB_HOSTED_URL="https://pub.flutter-io.cn"
flutter pub get
flutter analyze
flutter test
```
