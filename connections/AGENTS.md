# Connection Layers (`connections/`)

Pluggable transport implementations built on top of the standalone NativeRPC iOS and Android SDKs:

- `connections/flutter/native_rpc_flutter/` — Flutter plugin using a dedicated `BasicMessageChannel<String?>("native_rpc")` (Dart client + pure SwiftPM iOS plugin + Android plugin with `FlutterRPCHost` & `FlutterRPCActivityResults`)
- `connections/web/` — `@nativerpc/web` browser/WebView bridge client (`window.webkit.messageHandlers.nativeRPC` on iOS, `window.NativeRPC` on Android, with iframe `frameId` routing)
