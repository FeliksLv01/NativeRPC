# AGENTS

This repository contains NativeRPC - a **protocol-first, SDK-isolated** RPC framework.

## Important Environment Note

**User Environment**: China region  
Always use: `export PUB_HOSTED_URL="https://pub.flutter-io.cn"` before Flutter commands.

## Architecture Overview

NativeRPC is a **protocol**, not just a Flutter plugin. The project is structured to:
1. Define a language-agnostic JSON protocol (simplified JSON-RPC 2.0)
2. Provide standalone iOS (pure SwiftPM + Swift Macros) and Android (Kotlin + KSP) SDKs with zero Flutter dependencies
3. Support pluggable connection layers (Flutter `BasicMessageChannel`, WebView bridge, custom)
4. Provide a TypeScript contract code generator (`codegen/`) producing Dart, Swift, Kotlin, and JSON manifest outputs

## Project Structure

```text
NativeRPC/
├── Package.swift                       # Root SwiftPM package (NativeRPCKit + NativeRPCKitMacros)
├── sdk/
│   ├── ios/                            # Standalone Swift SDK + SwiftSyntax Macros (pure SwiftPM)
│   └── android/                        # Standalone Kotlin SDK (`com.nativerpc`)
│       └── processor/                  # KSP processor (`com.nativerpc.processor`)
├── connections/
│   ├── flutter/
│   │   └── native_rpc_flutter/         # Flutter plugin (Dart + SwiftPM iOS + Android + example)
│   └── web/                            # WebView bridge client (`@nativerpc/web`)
├── codegen/                            # TypeScript contract code generator (`nativerpc-codegen`)
├── examples/
│   └── web-counter/                    # React + Vite WebView counter demo
└── docs/                               # Architecture and codegen documentation
```

## Key Areas

### Native SDKs (Standalone)

- **iOS SDK (`sdk/ios/` + root `Package.swift`)**: Pure SwiftPM, Swift 6.0, no Flutter or CocoaPods dependencies
  - Core: `NativeRPCServiceCenter`, `NativeRPCService`, `NativeRPCStub`, `NativeRPCContext`, `NativeRPCConnection`, `NativeRPCInterceptor`, `NativeRPCLoggingInterceptor`, `NativeRPCLog`, `NativeRPCMessage`, `NativeRPCError`, `RPCAnyCodable`
  - Macros: `@RPCServiceRegister("name")` (`NativeRPCKitMacros` `MemberMacro` + `PeerMacro`) + Mach-O section scanning (`NativeRPCServiceCenter.shared.autoScan()`)
  - DSL: `ServiceDefinitionBuilder`, `Function`, `AsyncFunction`, `BackgroundAsyncFunction`, `Events`, `OnStartObserving`, `OnStopObserving`, `OnCreate`, `OnDestroy`
  - WebView: `WebViewNativeRPCConnection`

- **Android SDK (`sdk/android/`)**: Pure Kotlin (`com.nativerpc`), no Flutter dependencies
  - Core: `NativeRPCServiceCenter`, `NativeRPCService`, `NativeRPCStub`, `NativeRPCContext`, `NativeRPCHost`, `NativeRPCPostResponseAction`, `NativeRPCTraceEvent`, `NativeRPCConnection`, `NativeRPCMessage`, `NativeRPCError`
  - KSP: `@RPCServiceRegister`, `@RPCServiceRegistryRoot`, `NativeRPCServiceRegistry`, and KSP processor in `sdk/android/processor` generating `com.nativerpc.generated.NativeRPCGeneratedServiceRegistry`
  - DSL: `serviceDefinition { }`, `NativeRPCSerialization` (`kotlinx.serialization`), `ReplyBeforeActionAsyncFunction`
  - WebView: `WebViewNativeRPCBridge`

### Connection Layers

- **Flutter Plugin (`connections/flutter/native_rpc_flutter/`)**:
  - Dedicated `BasicMessageChannel<String?>("native_rpc")` with `reset`/`close` handshake, ref-counted `events()`, `waitForUser()`, `onCall` observer, and `NativeRPC` convenience facade
  - iOS: Pure SwiftPM (`ios/native_rpc_flutter/Package.swift`), `NativeRPCFlutterPlugin`
  - Android: `com.nativerpc.flutter.NativeRPCFlutterPlugin`, `FlutterRPCHost`, `FlutterRPCActivityResults`
  - Example app: `connections/flutter/native_rpc_flutter/example/`

- **Web SDK (`connections/web/`)**:
  - Package `@nativerpc/web`, direct WebView bridge (`window.webkit.messageHandlers.nativeRPC` / `window.NativeRPC`) with iframe `frameId` routing

### Code Generator (`codegen/`)

- Package `nativerpc-codegen` (ESM, Node 22.16+ / 24+)
- Commands: `generate`, `check`, `scan`
- Default Kotlin package: `com.nativerpc.generated`
- Config example: `codegen/examples/config.json`

## Common Workflows

### iOS (SwiftPM)

```bash
swift test
# or inside sdk/ios:
cd sdk/ios && swift test
```

### Code Generator

```bash
cd codegen
pnpm run typecheck
pnpm run build
pnpm test
NATIVE_RPC_FLUTTER_TEST=1 pnpm test
node bin/native-rpc-codegen.js generate --config examples/config.json
node bin/native-rpc-codegen.js check --config examples/config.json
```

### Web SDK & Web Counter

```bash
pnpm install
pnpm --filter @nativerpc/web test
pnpm --filter web-counter build
```

### Flutter Plugin & Example

```bash
export PUB_HOSTED_URL="https://pub.flutter-io.cn"
cd connections/flutter/native_rpc_flutter
flutter pub get
flutter analyze
flutter test
```

## Design Principles

1. **Protocol-First**: The core is a JSON message protocol, independent of any platform
2. **SDK Isolation**: iOS and Android SDKs have zero Flutter dependencies
3. **Pluggable Connections**: Connection layer is abstracted (`BasicMessageChannel`, WebView, WebSocket, custom)
4. **Single Channel**: All RPC calls share one connection/channel per engine or WebView
5. **Type Safety**: Contract codegen produces type-safe Dart, Swift, and Kotlin code from TypeScript interfaces
6. **Pure Open-Source Hygiene**: No internal/enterprise prefixes, registries, auth/upload endpoints, or proprietary bridge layers

## File Paths Reference

All file operations **MUST use absolute paths** because the IDE working directory may differ.
