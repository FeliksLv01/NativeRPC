# NativeRPC

NativeRPC 是一个**协议优先、SDK 隔离的高性能跨端 RPC 框架**，提供独立的 iOS（纯 SwiftPM + Swift Macros）和 Android（Kotlin + KSP 自动注册）原生 SDK、可插拔连接层（Flutter FFI + `BasicMessageChannel`、React Native TurboModule + 可选 C++ JSI 二进制桥、WebView 桥接、自定义传输）以及基于 TypeScript 契约的代码生成器。

## 核心特性

- **协议优先 + 高性能二进制快路径**：语言无关的简化 JSON-RPC 2.0 协议（全连接单次 JSON 解析），并内置零依赖的**位置二进制 Codec**（Positional Binary），完整经过 `NativeRPCStub`、拦截器与服务生命周期
- **原生 SDK 独立**：iOS（`NativeRPCKit`）与 Android（`com.nativerpc`）零 Flutter/RN 运行时依赖
- **编译期服务自动注册**：
  - **iOS**：`@RPCServiceRegister` Swift Macro+ `NativeRPCServiceCenter.shared.autoScan()` Mach-O 段扫描
  - **Android**：`@RPCServiceRegister` + `@RPCServiceRegistryRoot` KSP 处理器自动生成 `NativeRPCGeneratedServiceRegistry.registerAll()`
- **可插拔连接层**：
  - **[Flutter](connections/flutter/native_rpc_flutter/README.md)**（`native_rpc_flutter`）：内置 `dart:ffi` + 位置二进制快路径（iOS SwiftPM 与 Android JNI/CMake 共用 6 个固定 C ABI 符号，支持同步/异步调用），无 FFI 符号时自动回退至 `BasicMessageChannel<String?>`（`native_rpc`），支持引用计数事件流、`waitForUser` 及 Android 权限与 ActivityResult 适配
  - **[React Native](connections/react-native/README.md)**（`@nativerpc/react-native`）：New Architecture TurboModule，支持同步调用、异步调用、页面级事件订阅、RN/FFI 统一 Scope，以及可选的单通道 **C++ JSI 二进制桥**（`__nativeRPCBinary`，带方法级 64-bit FNV-1a 布局指纹校验与自动 JSON 回退）
  - **WebView**（`@nativerpc/web` + `WebViewNativeRPCConnection` / `WebViewNativeRPCBridge`）：直连 `WKWebView` 与 Android `WebView`，支持 iframe `frameId` 路由
  - **自定义连接**：继承 `NativeRPCConnection` 即可接入 WebSocket 或自定义通道
- **声明式 DSL 与严格并发**：iOS 全面支持 Swift 6 严格并发（`Function` 在调用线程同步执行，`AsyncFunction` 默认使用 `@MainActor`），Android 支持 Kotlin 协程与 `kotlinx.serialization`
- **统一契约代码生成**（`nativerpc-codegen`）：从单一 TypeScript 契约生成 Dart、Swift、Kotlin、TypeScript 以及可选 C++17 Schema 描述符（`cpp`）与 JSON manifest（Dart/Swift/Kotlin 默认开启 `binaryCodec`）

## 安装与集成

当前 NativeRPC 尚未发布 Git Tag 版本，也未发布到 npm 或 pub.dev。请先在本地 clone 仓库，并按以下本地路径接入（下文中 `path/to/NativeRPC` 表示本地仓库目录）：

```bash
git clone https://github.com/FeliksLv01/NativeRPC.git
```

### iOS（纯 Swift Package Manager）

在 `Package.swift` 中以本地路径引入仓库根目录（Swift 6.0+，iOS 15+ / macOS 12+；也可直接指向独立 iOS 包 `sdk/ios/Package.swift`）：

```swift
dependencies: [
    .package(path: "path/to/NativeRPC")
]
```

在目标 target 中引入 `NativeRPCKit`（SwiftPM 会取 `.package(path:)` 路径的最后一级目录名作为包标识，例如 `path/to/NativeRPC` 对应 `"NativeRPC"`）；使用 `@RPCServiceRegister` 的 target 须开启 `SymbolLinkageMarkers`：

```swift
.target(
    name: "MyApp",
    dependencies: [
        .product(name: "NativeRPCKit", package: "NativeRPC"),
    ],
    swiftSettings: [
        .enableExperimentalFeature("SymbolLinkageMarkers"),
    ]
)
```

在本地仓库根目录（或 `sdk/ios`）运行测试验证：

```bash
swift test
```

### Android（Gradle + KSP）

在 `settings.gradle.kts` 中从本地仓库引入 SDK 与 KSP 处理器：

```kotlin
include(":nativerpc-sdk")
project(":nativerpc-sdk").projectDir = file("path/to/NativeRPC/sdk/android")

include(":nativerpc-processor")
project(":nativerpc-processor").projectDir = file("path/to/NativeRPC/sdk/android/processor")
```

在业务模块的 `build.gradle.kts` 中配置：

```kotlin
plugins {
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

dependencies {
    implementation(project(":nativerpc-sdk"))
    ksp(project(":nativerpc-processor"))
}
```

### Flutter（`native_rpc_flutter`）

在 `pubspec.yaml` 中通过本地 `path` 添加依赖：

```yaml
dependencies:
  native_rpc_flutter:
    path: path/to/NativeRPC/connections/flutter/native_rpc_flutter
```

- **iOS**：通过 Flutter SwiftPM 插件（`connections/flutter/native_rpc_flutter/ios/native_rpc_flutter/Package.swift`）以相对路径 `../../../../..` 直接依赖本地仓库根目录的 `NativeRPCKit`。
- **Android**：在宿主工程 `android/settings.gradle.kts` 中引入 `:nativerpc-sdk`（指向 `path/to/NativeRPC/sdk/android`；使用 KSP 自动注册时一并引入 `:nativerpc-processor`，指向 `path/to/NativeRPC/sdk/android/processor`），可参考 `connections/flutter/native_rpc_flutter/example/android/settings.gradle.kts`。

在本地验证 Flutter 插件：

```bash
cd connections/flutter/native_rpc_flutter
flutter pub get
flutter analyze
flutter test
```

### Web（`@nativerpc/web`）

`@nativerpc/web` 尚未发布到 npm，位于本仓库根目录的 pnpm workspace（`pnpm-workspace.yaml` -> `connections/web`）中。在本地仓库根目录安装依赖、构建并验证：

```bash
pnpm install
pnpm --filter @nativerpc/web build
pnpm --filter @nativerpc/web test
pnpm --filter web-counter build
```

- **在 pnpm workspace 内使用**（参考 `examples/web-counter/package.json`）：配置 `"@nativerpc/web": "workspace:*"`。
- **在独立本地 Web 项目中使用**：先在仓库内执行 `pnpm --filter @nativerpc/web build` 生成 `connections/web/dist/`，再在业务项目的 `package.json` 中通过 `"@nativerpc/web": "file:path/to/NativeRPC/connections/web"` 引入。

## 快速上手

在 `@RPCServiceRegister("counter")` 中声明服务标识。注册表将标识关联到 Swift 服务类型或 Kotlin 工厂，无需提前创建服务实例。修改类名不会改变 RPC 路径。

**迁移已有服务时，请检查所有 `Function`。** 它现在允许从 RN 和 Flutter FFI 的调用线程同步执行。处理函数应短小、线程安全。UI 操作和依赖主线程的状态改用 `AsyncFunction`，耗时工作应异步调度。旧的 `CallerFunction` 仍可用。Swift 同步闭包为 `@Sendable`。

Android SDK 自带 `NativeRpcSyncMainThread` 规则，无需额外配置。运行 `:app:lintDebug` 时，Lint 会对 `Function` 或 `CallerFunction` 中直接调用的 `@MainThread`、`@UiThread` 方法报错。仅编译 Kotlin 不会触发该检查。规则不追踪未标注的封装方法或嵌套回调。

位置参数按声明顺序传数组，跨平台可用 0 到 8 个参数。单个 DTO 仍然传对象。基础类型自动匹配二进制编解码器，Swift `Int32` / `Int` 对应 Kotlin `Int`，`Int64` 对应 `Long`。复杂二进制 DTO 建议用合约生成。RN 使用 `openNativeRPC(viewTag, ['counter'])` 后可直接调用 `client.callSync<number>('counter.sum', [2, 3])`。Flutter 普通调用返回 Future，同步调用需要 FFI，开启二进制生成后的同步合约会提供 `xxxSync()`。

### 1. iOS 服务定义（Swift + Macro）

```swift
import NativeRPCKit

@RPCServiceRegister("counter")
final class CounterService: NativeRPCService {
    private var count = 0

    override func definition() -> ServiceDefinition {
        Function("getVersion") { "1" }
        Function("sum") { (a: Int32, b: Int32) in Int64(a) + Int64(b) }

        AsyncFunction("increment") {
            self.count += 1
            self.emit("countChanged", data: ["count": self.count])
            return self.count
        }
        Events("countChanged")
    }
}

// 启动时自动扫描注册：
NativeRPCServiceCenter.shared.autoScan()
```

### 2. Android 服务定义（Kotlin + KSP）

```kotlin
package com.example.app

import com.nativerpc.core.NativeRPCService
import com.nativerpc.core.RPCServiceRegister
import com.nativerpc.core.RPCServiceRegistryRoot
import com.nativerpc.dsl.serviceDefinition
import com.nativerpc.generated.NativeRPCGeneratedServiceRegistry

@RPCServiceRegister("counter")
class CounterService : NativeRPCService() {
    private var count = 0

    override fun definition() = serviceDefinition {
        Function("getVersion") { "1" }
        Function("sum") { a: Int, b: Int -> a.toLong() + b }

        AsyncFunction("increment") {
            count++
            emit("countChanged", mapOf("count" to count))
            count
        }
        Events("countChanged")
    }
}

@RPCServiceRegistryRoot
class AppRegistry {
    fun init() {
        NativeRPCGeneratedServiceRegistry.registerAll()
    }
}
```

### 3. Flutter 调用（Dart）

```dart
import 'package:native_rpc_flutter/native_rpc_flutter.dart';

final sum = await NativeRPC.call<int>('counter.sum', [2, 3]);
final next = await NativeRPC.call<int>('counter.increment');

final sub = NativeRPCClient.shared.events('counter.countChanged').listen((data) {
  print('Count changed: $data');
});

await sub.cancel();
await NativeRPCClient.shared.dispose();
```

### 4. WebView 调用（TypeScript）

```typescript
import { NativeRPC } from '@nativerpc/web';

await NativeRPC.ready();
const count = await NativeRPC.call<number>('counter.increment');
NativeRPC.on('counter.countChanged', (data) => console.log(data));
```

## 契约代码生成

```bash
cd codegen
pnpm install
pnpm run build
node bin/native-rpc-codegen.js generate --config examples/config.json
node bin/native-rpc-codegen.js check --config examples/config.json
```

已有原生服务时，可以直接用 [Swift 和 Kotlin 示例配置](codegen/examples/native/config.json) 生成客户端并检查双端签名。TypeScript 契约也支持 `sum(a: number, b: number): number` 这样的同步位置参数方法。

完整契约语法与 CLI 参数见 [codegen/README.md](codegen/README.md) 与 [codegen/README.zh-CN.md](codegen/README.zh-CN.md)。

## 许可证

MIT，详见 [LICENSE](LICENSE)。
