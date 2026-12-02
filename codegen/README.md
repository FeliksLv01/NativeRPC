# nativerpc-codegen

Contract-first TypeScript code generator for **NativeRPC**. Generates strongly typed Dart clients, Swift protocols/bindings, Kotlin interfaces/bindings (`kotlinx.serialization`), and a JSON manifest from a single TypeScript contract source.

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

Each target in `targets` (`dart`, `swift`, `kotlin`, `typescript`) may be a path string, an object `{ path, services?, kotlinPackage?, swiftAccess? }`, or an array of objects to split services across multiple modules.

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
