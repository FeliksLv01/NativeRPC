# nativerpc-codegen

Contract-first TypeScript code generator for **NativeRPC**. Generates strongly typed Dart clients, Swift protocols/bindings, Kotlin interfaces/bindings (`kotlinx.serialization`), React Native TypeScript clients, optional C++17 JSI schema descriptors (`cpp`), and a JSON manifest from a single TypeScript contract source. Positional binary codecs (`binaryCodec`) are enabled by default for Dart, Swift, and Kotlin (opt out via `"binaryCodec": false`).

## Requirements

- Node.js `^22.16.0 || >=24.0.0`
- Optional: Dart SDK (only when `--format-dart` / `formatDart: true` is enabled)

## Commands

```bash
pnpm install
pnpm run typecheck
pnpm run build
pnpm test

# Generate targets and manifest
node bin/native-rpc-codegen.js generate --config examples/config.json

# Verify committed outputs match contracts (CI drift check; does not write files)
node bin/native-rpc-codegen.js check --config examples/config.json

# Export a JSON contract snapshot with git metadata
node bin/native-rpc-codegen.js scan --config examples/config.json
```

## Generate clients from native services

For a service already implemented in Swift or Kotlin, list its source files in `source`. See [the native example](examples/native/config.json).

```bash
node bin/native-rpc-codegen.js generate --config examples/native/config.json
node bin/native-rpc-codegen.js check --config examples/native/config.json
```

```swift
@RPCServiceRegister("math")
final class MathService: NativeRPCService {
    override func definition() -> ServiceDefinition {
        Function("sum") { (a: Int32, b: Int32) in a + b }
    }
}
```

```kotlin
@RPCServiceRegister("math")
class MathService : NativeRPCService() {
    override fun definition() = serviceDefinition {
        Function("sum") { a: Int, b: Int -> a + b }
    }
}
```

In React Native, prewarm the service with `openNativeRPC(viewTag, ['math'])` and call `new MathRPCService(client).sum(2, 3)`. In Flutter use `MathRPCService.sumSync(2, 3)` with FFI or `await MathRPCService.sum(2, 3)` for async dispatch. Synchronous calls run the handler on the calling thread. Service creation may require the main thread. Use `AsyncFunction` for UI work.

- Native input generates Dart, TypeScript, optional C++ descriptors and a manifest. The parser reads the service identifier from the string literal in `@RPCServiceRegister("math")` and the methods from direct DSL entries in `definition()`. Renaming the class preserves the RPC paths. A single platform produces guarded clients. With both platforms present the services, methods, argument names and order, types, integer widths and sync flags must agree.
- Use up to eight required scalar arguments and a scalar or `Void` / `Unit` result. Supported scalars are strings, booleans, `Double`, 32-bit `Int` / `Int32` and 64-bit `Int64` / `Long`. Stay within the JavaScript safe integer range for JSON clients. The `cpp` target rejects 64-bit integers.
- The syntax tree parser infers simple literals, parameter references and simple arithmetic between parameters of the same type. Declare other results explicitly, e.g. Swift `Function("read") { () -> Int in store.read() }` or Kotlin `Function<Int>("read") { store.read() }`. Lifecycle hooks and constants do not produce client methods.
- Use a separate TypeScript contract for DTOs, events, platform differences or custom bindings.

### Positional arguments in TypeScript contracts

A service method such as `sum(a: number, b: number): number` generates native `Function` bindings. `echo(text: string): Promise<string>` generates `AsyncFunction` bindings. Use one to eight required `number`, `boolean` or `string` parameters. TypeScript `number` maps to `Double`. Arguments travel in declaration order as a JSON array or sequential binary values. Manifest parameters use `tuple` and `@example` takes a JSON array. Single DTO arguments retain their object representation.

## Configuration (`config.json`)

```json
{
  "source": ["./services.ts"],
  "kotlinPackage": "com.nativerpc.example.generated",
  "manifest": "./generated/native-rpc.manifest.json",
  "formatDart": false,
  "targets": {
    "dart": "./generated/counter_rpc.dart",
    "swift": {
      "path": "./generated/CounterRPCContract.swift",
      "swiftAccess": "internal"
    },
    "kotlin": "./generated/CounterRPCContract.kt"
  }
}
```

### Target Options

Each target in `targets` (`dart`, `swift`, `kotlin`, `typescript`, `cpp`) may be a path string, an object `{ path, services?, kotlinPackage?, swiftAccess?, binaryCodec?, platform? }`, or an array of objects to split services across multiple modules.

- `binaryCodec`: Defaults to `true` for `dart`, `swift`, and `kotlin` (emits `NativeRPCBinaryCodable` / `BINARY_CODEC` / `NativeRPCFFIClient` fast-path + `*Sync()` Dart methods). Set `"binaryCodec": false` to emit JSON-only bindings.
- `cpp`: Optional C++17 schema descriptor header with per-method 64-bit FNV-1a `layoutHash` for React Native's single-channel C++ JSI binary bridge (`platform`: `'ios'` | `'android'`).

## Contract Syntax

- Mark RPC service interfaces with `@shouldExport true` and `@serviceName <name>`.
- Use `Promise<T>` for async dispatch. Returning `T` generates a caller-thread native handler and a synchronous method on the React Native TypeScript client. Caller-thread methods must be thread-safe and may not declare a thread hop.
- Declare events in a companion interface marked with `@shouldExport true`, `@serviceName <name>`, and `@rpcKind events`, with zero-arg synchronous methods returning the payload type.
- Supported types: `string`, `number`, `boolean`, string `enum`, `T[]`, optional (`?` / `T | null | undefined`), and named DTO interfaces.
- Platform scoping: `@platforms ios`, `@platforms android`, or `@platforms ios android` on services, methods, events, or DTO fields.
- Execution hints:
  - `@iosExecution main | background` (default `main`; `background` emits `BackgroundAsyncFunction` + `Sendable` background protocol)
  - `@androidExecution main | background` (wraps Kotlin call in `withContext(Dispatchers.Main.immediate)` or `withContext(Dispatchers.Default)`)
- Documentation & catalog metadata: JSDoc descriptions, `@example <json>` (type-checked against every supported platform), `@deprecated`, `@internal`, `@minVersion <ios|android> <X.Y.Z>`.

## Flutter Runtime Integration Test

```bash
NATIVE_RPC_FLUTTER_TEST=1 pnpm test
```
