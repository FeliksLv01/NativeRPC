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
