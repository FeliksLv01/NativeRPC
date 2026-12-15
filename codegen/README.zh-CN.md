# nativerpc-codegen

面向 **NativeRPC** 的 TypeScript 契约代码生成器，从单一 TypeScript 契约同时生成强类型 Dart 客户端、Swift 协议与绑定、Kotlin 接口与绑定（`kotlinx.serialization`）、React Native TypeScript 客户端、可选 C++17 JSI Schema 描述符（`cpp`）及 JSON manifest。Dart / Swift / Kotlin 默认开启位置二进制编解码（`binaryCodec: true`，可配置 `"binaryCodec": false` 关闭）。

## 运行环境

- Node.js `^22.16.0 || >=24.0.0`
- 可选：Dart SDK（仅在显式开启 `--format-dart` / `formatDart: true` 时需要）

## 常用命令

```bash
pnpm install
pnpm run typecheck
pnpm run build
pnpm test

# 生成多端契约与 manifest
node bin/native-rpc-codegen.js generate --config examples/config.json

# CI 漂移检查（不写入文件）
node bin/native-rpc-codegen.js check --config examples/config.json

# 导出含 Git 元信息的契约快照 JSON
node bin/native-rpc-codegen.js scan --config examples/config.json
```

## 从原生服务生成客户端

已有 Swift 或 Kotlin 服务时，可直接把源码放进 `source`。示例见 [MathService.swift](examples/native/MathService.swift)、[MathService.kt](examples/native/MathService.kt) 和 [配置文件](examples/native/config.json)。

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

React Native 用 `openNativeRPC(viewTag, ['math'])` 预热服务后，直接调用 `new MathRPCService(client).sum(2, 3)`。Flutter 用 `MathRPCService.sumSync(2, 3)` 同步调用，需要 FFI。`await MathRPCService.sum(2, 3)` 可走异步通道。同步入口在调用线程执行 `Function`，首次创建服务可能需要主线程。涉及 UI 时用 `AsyncFunction`。

- 原生模式读取 `definition()` 内直接声明的方法，生成 Dart、TypeScript、可选 C++ 描述符和 manifest。服务标识只从 `@RPCServiceRegister("math")` 的字符串字面量读取，修改类名不会改变 RPC 路径。仅提供一端时，客户端会检查平台。两端都提供时，服务、方法、参数名和顺序、类型、整数位宽及同步方式必须一致。
- 支持 0 到 8 个必填标量参数，返回标量或 `Void` / `Unit`。支持字符串、布尔值、`Double`、`Int` / `Int32`（32 位）和 `Int64` / `Long`（64 位）。JavaScript 数字只能精确表示安全整数范围内的值，`cpp` 目标暂不支持 64 位整数。
- 生成器读取语法树，可推断简单字面量、参数本身及同类型参数的简单算术表达式。复杂返回值请显式标注，例如 Swift `Function("read") { () -> Int in store.read() }` 或 Kotlin `Function<Int>("read") { store.read() }`。生命周期钩子和常量不会生成方法。
- DTO、事件、平台差异和自定义绑定请使用 TypeScript 契约。两种来源分别配置。

## TypeScript 位置参数

```ts
/**
 * @shouldExport true
 * @serviceName math
 */
export interface Math {
  /** @example [2, 3] */
  sum(a: number, b: number): number;
  echo(text: string): Promise<string>;
}
```

`number` 映射为两端的 `Double`。1 到 8 个必填的 `number`、`boolean` 或 `string` 参数按声明顺序编码，JSON 使用数组，二进制逐项写入，manifest 用 `tuple` 记录参数签名。单个 DTO 继续传对象。

## 契约注解

- `@shouldExport true` + `@serviceName <name>`：声明 RPC 服务接口（返回 `Promise<T>` 声明异步方法，直接返回 `T` 声明 RN 可同步调用的方法。同步处理器须线程安全）
- `@rpcKind events`：声明对应服务的事件接口（无参同步方法返回事件负载类型）
- `@platforms ios | android | ios android`：控制平台裁剪与 Dart 端运行时守卫
- `@iosExecution main | background`、`@androidExecution main | background`：控制原生执行线程/调度器
- `@example <json>`、`@deprecated`、`@internal`、`@minVersion <ios|android> <X.Y.Z>`：文档与元信息校验

## Flutter 联调测试

```bash
NATIVE_RPC_FLUTTER_TEST=1 pnpm test
```
