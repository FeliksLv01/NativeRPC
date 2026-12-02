# Code Generator (`codegen/`)

TypeScript contract code generator (`nativerpc-codegen`) based on `ts-gyb` + TypeScript Compiler API + Mustache.

## Files

- `bin/native-rpc-codegen.js` — CLI entrypoint (`generate`, `check`, `scan`)
- `generate.ts` — Strict AST validation, `ts-gyb` parsing, Dart/Swift/Kotlin rendering, drift checking
- `metadata.ts` — JSDoc metadata enrichment (`@platforms`, `@example`, `@deprecated`, `@internal`, `@minVersion`) and manifest builder
- `scan.ts` — Repository snapshot exporter (`Snapshot` JSON)
- `types.ts` — Contract IR, config, manifest, and snapshot types
- `build.ts` — Plain ESM JS transpiler into `dist/`
- `templates/{dart,swift,kotlin}.mustache` — Output templates (default Kotlin package `com.nativerpc.generated`, imports `com.nativerpc.*`)
- `test/{codegen,runtime}.test.ts` — Contract & Flutter runtime integration tests
- `examples/{config.json,services.ts}` — Counter contract example

## Verification

```bash
cd codegen
pnpm run typecheck
pnpm run build
NATIVE_RPC_FLUTTER_TEST=1 pnpm test
node bin/native-rpc-codegen.js generate --config examples/config.json
node bin/native-rpc-codegen.js check --config examples/config.json
```
