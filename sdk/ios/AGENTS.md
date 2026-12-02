# iOS SDK (`sdk/ios`)

Pure SwiftPM package providing `NativeRPCKit` and `NativeRPCKitMacros` (Swift 6.0, strict concurrency).

## Structure

- `Package.swift` (mirrored by root `Package.swift`)
- `Sources/NativeRPCKit/`:
  - `RPCServiceRegister.swift` — `@RPCServiceRegister` macro declaration (`MemberMacro` + `PeerMacro`)
  - `Core/` — `NativeRPCServiceCenter`, `NativeRPCService`, `NativeRPCStub`, `NativeRPCContext`, `NativeRPCError`, `NativeRPCMessage`, `NativeRPCInterceptor`, `NativeRPCLoggingInterceptor`, `NativeRPCLog`, `NativeRPCServiceAutoRegistrar`, `NativeRPCServiceScanner`, `Convertible`
  - `DSL/` — `ServiceDefinition`, `ServiceDefinitionBuilder`, `DSLFactories`
  - `Connection/` — `NativeRPCConnection`, `CallbackConnection`, `InMemoryConnectionPair`
  - `Codable/` — `RPCAnyCodable`
  - `WebView/` — `WebViewNativeRPCBridge` (`WebViewNativeRPCConnection`)
- `Sources/NativeRPCKitMacros/`: `NativeRPCKitPlugin`, `RPCServiceRegisterMacro`
- `Tests/NativeRPCKitTests/` & `Tests/NativeRPCKitMacrosTests/`

## Verification

```bash
swift test
```

## Notes

- Pure SwiftPM only (no CocoaPods `.podspec` or prebuilt macro binaries).
- Targets invoking `@RPCServiceRegister` require `.enableExperimentalFeature("SymbolLinkageMarkers")`.
- `NativeRPCServiceScanner` scans all loaded 64-bit Mach-O images for `__DATA_CONST,__nrpc_service` so app binaries, dynamic frameworks, and XCTest bundles all resolve cleanly.
