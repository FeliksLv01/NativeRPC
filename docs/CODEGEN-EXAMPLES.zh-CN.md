# 契约代码生成示例

完整可运行的示例位于 [`codegen/examples/`](../codegen/examples/)。

## 1. 编写 TypeScript 契约（`codegen/examples/services.ts`）

```ts
export enum CounterOperation {
  increment = 'increment',
  decrement = 'decrement',
  add = 'add',
  reset = 'reset',
}

export interface CountChangedPayload {
  count: number;
  previousCount: number;
  operation: CounterOperation;
}

/**
 * @shouldExport true
 * @serviceName counter
 */
export interface Counter {
  getCount(): Promise<number>;
  increment(): Promise<number>;
  add(params: { value: number }): Promise<number>;
  reset(): Promise<void>;
}

/**
 * @shouldExport true
 * @serviceName counter
 * @rpcKind events
 */
export interface CounterEvents {
  countChanged(): CountChangedPayload;
}
```

## 2. 配置 `codegen/examples/config.json`

```json
{
  "source": ["./services.ts"],
  "kotlinPackage": "com.nativerpc.example.generated",
  "manifest": "./generated/native-rpc.manifest.json",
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

## 3. 生成与漂移校验

```bash
cd codegen
pnpm run build
node bin/native-rpc-codegen.js generate --config examples/config.json
node bin/native-rpc-codegen.js check --config examples/config.json
```

## 4. 在原生端接入生成的绑定

- **iOS（Swift + `@RPCServiceRegister`）**：让服务类继承 `NativeRPCService`、加上 `@RPCServiceRegister("counter")`、实现 `CounterRPCDefinition`，在 `definition()` 中返回 `CounterRPCBinding.definition(self)`。
- **Android（Kotlin + KSP `@RPCServiceRegister`）**：让服务类继承 `NativeRPCService`、加上 `@RPCServiceRegister("counter")`、实现 `CounterRPCDefinition`，在 `definition()` 中返回 `CounterRPCBinding.definition(this)`。
- **Flutter（Dart）**：直接调用 `CounterRPCService.increment()` 与监听 `CounterRPCService.countChanged`。
