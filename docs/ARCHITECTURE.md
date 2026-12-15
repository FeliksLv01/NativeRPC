# NativeRPC Architecture

NativeRPC is a **protocol-first, SDK-isolated RPC framework** designed to share a single native service layer across Flutter, WebView, and custom transports.

## Layered Overview

```mermaid
flowchart LR
  subgraph Clients
    F["Flutter (Dart)<br/>NativeRPCClient / NativeRPC"]
    W["WebView (JS/TS)<br/>@nativerpc/web"]
    C["Custom Client<br/>WebSocket / IPC"]
  end

  subgraph Connections
    FC["NativeRPCFlutterPlugin<br/>BasicMessageChannel ('native_rpc')"]
    WC["WebViewNativeRPCConnection (iOS)<br/>WebViewNativeRPCBridge (Android)"]
    CC["Custom NativeRPCConnection"]
  end

  subgraph Core["Standalone Native SDKs"]
    STUB["NativeRPCStub<br/>(per-connection)"]
    CENTER["NativeRPCServiceCenter<br/>(global registry)"]
    SVC["NativeRPCService instances<br/>(lazy, per-connection)"]
  end

  F <--> FC
  W <--> WC
  C <--> CC
  FC --> STUB
  WC --> STUB
  CC --> STUB
  STUB --> CENTER
  STUB --> SVC
```

## Core Concepts

### 1. Global Registration vs. Per-Connection Instances

- `NativeRPCServiceCenter` stores **service types / factories** globally (never shared mutable service instances).
- Each `NativeRPCConnection` owns a dedicated `NativeRPCStub` and `NativeRPCContext`.
- Services are lazily instantiated on first RPC call or event subscription for that connection, and destroyed automatically when `connection.close()` runs.
- On iOS (`NativeRPCKit`), `NativeRPCStub` owns both the `NativeRPCService` instance and its `ServiceDefinition` inside `ServiceHolder` (tree ownership), preventing retain cycles so DSL closures can safely capture `self`.

### 2. Compile-Time Auto-Registration

- **iOS (Pure SwiftPM + Swift Macros)**:
  - Annotate a `NativeRPCService` subclass with `@RPCServiceRegister("serviceName")`.
  - `RPCServiceRegisterMacro` (`MemberMacro` + `MemberAttributeMacro` + `PeerMacro`) synthesizes `serviceName`, `required init(context:)` (when omitted), a `@used @section("__DATA_CONST,__nrpc_service")` function pointer entry, and a `@_cdecl` getter.
  - `NativeRPCServiceCenter.shared.autoScan()` scans loaded 64-bit Mach-O images and registers all discovered services once.
- **Android (Kotlin + KSP)**:
  - Annotate a `NativeRPCService` subclass with `@RPCServiceRegister("serviceName")` (with optional `connections = [...]`).
  - Annotate an app entry class with `@RPCServiceRegistryRoot`.
  - `NativeRPCServiceProcessor` (`sdk/android/processor`) generates `com.nativerpc.generated.NativeRPCGeneratedServiceRegistry`, aggregating local and dependency module registries into `registerAll()`.

### 3. Transport Connections

- **Flutter (`native_rpc_flutter`)**:
  - Uses a single `BasicMessageChannel<String?>` named `"native_rpc"` with `StringCodec`.
  - Control protocol:
    - Dart -> Native: `{"control":"reset"}` -> `"ready"`, `{"control":"close"}` -> `"closed"`, RPC JSON -> `"accepted"` / `"closed"` / `"invalid"`.
    - Native -> Dart: `{"control":"closed"}` on engine detach.
  - Supports concurrent request correlation, `NativeRPCClient.waitForUser(...)`, ref-counted `events(path)`, `NativeRPCClient.onCall` telemetry hooks, and Android `NativeRPCHost` (permission requests + `ActivityResultRegistry`).
- **WebView (`@nativerpc/web` + `WebViewNativeRPCConnection` / `WebViewNativeRPCBridge`)**:
  - Speaks pure NativeRPC JSON directly over `WKScriptMessageHandler` (`nativeRPC`) on iOS and `@JavascriptInterface` (`NativeRPC`) on Android.
  - Supports iframe routing via `frameId` tracking and readiness notification via `window.__nativeRPCBridgeReady` / `nativeRPCBridgeReady`.

### 4. Wire Protocol

Simplified JSON-RPC 2.0 (without the `jsonrpc` field):

- Request: `{"id":"0","method":"service.method","params":{...}}`
- Success response: `{"id":"0","result":...}`
- Error response: `{"id":"0","error":{"code":-32601,"message":"...","data":...}}`
- Subscribe / Unsubscribe: `{"id":"1","method":"rpc.subscribe","params":{"event":"service.event"}}` / `"rpc.unsubscribe"`
- Event notification (no `id`): `{"method":"service.event","params":...}`
