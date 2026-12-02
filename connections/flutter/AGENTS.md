# Flutter Connection (`connections/flutter/native_rpc_flutter`)

Flutter plugin providing a dedicated `BasicMessageChannel<String?>("native_rpc")` transport between Dart and standalone NativeRPC iOS (SwiftPM) and Android (`com.nativerpc`) SDKs.

## Key APIs

- **Dart**: `NativeRPCClient` (`shared`, `call`, `events`, `dispose`, `waitForUser`, `onCall`), `NativeRPCError`, `nativeRPCObject`, `nativeRPCValue`, plus `NativeRPC` convenience facade
- **iOS (Pure SwiftPM)**: `ios/native_rpc_flutter/Package.swift` + `NativeRPCFlutterPlugin` (`configureContext(in:_:)`, automatic `reset`/`close` lifecycle)
- **Android**: `com.nativerpc.flutter.NativeRPCFlutterPlugin`, `FlutterRPCHost` (permission bridge), `FlutterRPCActivityResults` (activity result registry)

## Verification

```bash
export PUB_HOSTED_URL="https://pub.flutter-io.cn"
cd connections/flutter/native_rpc_flutter
flutter pub get
flutter analyze
flutter test
```
