# Codegen Architecture

`nativerpc-codegen` compiles strongly typed TypeScript service contracts into Dart, Swift, and Kotlin code plus a schema manifest (`schemaVersion: 1`).

## Pipeline

```mermaid
flowchart LR
  TS["TypeScript Contracts<br/>(@shouldExport, @serviceName)"] --> AST["Strict TS AST Pre-Validator<br/>(generate.ts)"]
  AST --> GYB["ts-gyb Parser<br/>(parser-tsconfig.json)"]
  GYB --> META["Metadata Enrichment<br/>(metadata.ts)"]
  META --> RENDER["Mustache Renderers<br/>(dart / swift / kotlin)"]
  META --> MANIFEST["Manifest / Snapshot<br/>(manifest.json / scan.ts)"]
```

## Stages

1. **Strict TypeScript Pre-Validation (`generate.ts`)**:
   - Runs full TypeScript type checking (`strict: true`, `noEmit: true`).
   - Rejects constructs that cannot be represented cleanly across Dart/Swift/Kotlin (`any`, `unknown`, index signatures, type aliases, heritage clauses, function types, generics, multi-type unions).
   - Extracts `@platforms`, `@iosExecution`, `@androidExecution`, `@rpcKind events`, and named parameter DTO names.
2. **Parsing & Metadata Enrichment (`ts-gyb` + `metadata.ts`)**:
   - Parses exported interfaces, methods, DTOs, and string enums.
   - Walks the TypeScript `TypeChecker` across imported files to attach JSDoc descriptions, `@deprecated`, `@example` (validated against every supported platform), `@internal`, and `@minVersion`.
3. **Target Rendering (`templates/{dart,swift,kotlin}.mustache`)**:
   - **Dart**: `abstract final class <Name>RPCService` calling `NativeRPCClient.shared.call(...)` / `.events(...)`, strict decoders (`nativeRPCObject`, `nativeRPCValue<T>`), platform guards (`kIsWeb`, `defaultTargetPlatform`), and per-platform DTO field validation.
   - **Swift**: `Codable & Sendable` DTOs/enums, `<Name>RPCDefinition` (`@MainActor`) + optional `<Name>RPCBackgroundDefinition` (`Sendable`), and `<Name>RPCBinding` (`definition`, `elements`, `emit<Event>`).
   - **Kotlin**: `kotlinx.serialization` `@Serializable` DTOs/enums, `<Name>RPCDefinition` (`suspend fun`), and `<Name>RPCBinding` using `com.nativerpc.dsl.NativeRPCSerialization` and explicit `KSerializer` overloads.
4. **CLI Commands (`bin/native-rpc-codegen.js`)**:
   - `generate`: writes all configured language targets and `native-rpc.manifest.json`.
   - `check`: verifies committed targets match generated output with zero drift (read-only).
   - `scan`: outputs a `Snapshot` JSON envelope with Git metadata (`repo`, `sourceId`, `branch`, `commit`, `dirty`, `manifest`).
