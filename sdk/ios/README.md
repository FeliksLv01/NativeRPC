# NativeRPCKit (iOS / macOS Swift SDK)

Standalone, pure Swift Package Manager implementation of NativeRPC for Apple platforms (Swift 6.0+, iOS 15+ / macOS 12+ / tvOS 15+ / watchOS 8+).

## Installation (SwiftPM)

Add the root repository package in your `Package.swift`:

```swift
dependencies: [
    .package(url: "https://github.com/FeliksLv01/NativeRPC.git", from: "2.0.0")
]
```

Link `NativeRPCKit` to your target and enable `SymbolLinkageMarkers` if your target uses `@RPCServiceRegister`:

```swift
.target(
    name: "YourApp",
    dependencies: [
        .product(name: "NativeRPCKit", package: "NativeRPC"),
    ],
    swiftSettings: [
        .enableExperimentalFeature("SymbolLinkageMarkers"),
    ]
)
```

## Defining Services with `@RPCServiceRegister`

```swift
import NativeRPCKit

struct AddParams: Codable, Sendable {
    let value: Int
}

@RPCServiceRegister("counter")
final class CounterService: NativeRPCService {
    private var count = 0

    @ServiceDefinitionBuilder
    override func definition() -> ServiceDefinitionContainer {
        Function("increment") { () -> Int in
            self.count += 1
            self.emit("countChanged", data: ["count": self.count])
            return self.count
        }

        AsyncFunction("add") { (params: AddParams) async throws -> Int in
            self.count += params.value
            return self.count
        }

        BackgroundAsyncFunction("compute") { (params: AddParams) async throws -> Int in
            params.value * 2
        }

        Events("countChanged")
    }
}
```

At startup, invoke:

```swift
NativeRPCServiceCenter.shared.autoScan()
```

Manual registration is also supported via `NativeRPCServiceCenter.shared.register(CounterService.self)`.

## WebView Connection

```swift
import WebKit
import NativeRPCKit

let connection = WebViewNativeRPCConnection(
    webView: webView,
    handlerName: "nativeRPC",
    rootViewController: self
)

// On teardown (@MainActor):
connection.close()
```

## Logging & Interceptors

```swift
NativeRPCLog.handler = { level, message in
    print("[\(level)] \(message)")
}
NativeRPCServiceCenter.shared.addInterceptor(NativeRPCLoggingInterceptor(logLevel: .info))
```

## Running Tests

```bash
swift test
```

## License

MIT — see [LICENSE](LICENSE).
