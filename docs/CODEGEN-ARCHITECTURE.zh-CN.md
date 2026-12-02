# 代码生成器架构

`nativerpc-codegen` 以 TypeScript 契约作为单一真相源，经严格校验与元数据增强后，同时生成 Dart、Swift、Kotlin 强类型绑定以及 `schemaVersion: 1` 的 JSON manifest。

## 处理流水线

1. **严格 TS AST 预校验（`codegen/generate.ts`）**：
   - 使用 TypeScript 编译器校验类型诊断，拒绝不可跨端表达的语法（`any`、`unknown`、索引签名、类型别名、继承、函数类型、泛型、多类型联合）。
   - 解析 `@platforms`、`@iosExecution`、`@androidExecution`、`@rpcKind events` 与具名参数 DTO。
2. **契约解析与元数据增强（`ts-gyb` + `codegen/metadata.ts`）**：
   - 解析服务、事件、DTO、字符串枚举，并跨 `import` 文件保留 JSDoc 描述、`@deprecated`、`@example`（按平台递归校验类型）、`@internal`、`@minVersion`。
3. **多端模板渲染（`codegen/templates/{dart,swift,kotlin}.mustache`）**：
   - **Dart**：生成调用 `NativeRPCClient.shared` 的静态客户端、严格解码辅助调用与单平台运行时守卫。
   - **Swift**：生成 `Codable, Sendable` DTO、`*RPCDefinition` / `*RPCBackgroundDefinition` 与 `*RPCBinding`（对接 `NativeRPCKit`）。
   - **Kotlin**：生成 `@Serializable` DTO、`*RPCDefinition` 与 `*RPCBinding`（对接 `com.nativerpc` + `NativeRPCSerialization`）。
4. **CLI 命令（`codegen/bin/native-rpc-codegen.js`）**：
   - `generate`：输出多端代码与 `native-rpc.manifest.json`。
   - `check`：只读漂移校验，适合 CI 门禁。
   - `scan`：输出包含 Git 元信息的 `Snapshot` JSON。
