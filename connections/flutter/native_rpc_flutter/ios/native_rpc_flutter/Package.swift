// swift-tools-version: 6.0

import PackageDescription

let package = Package(
    name: "native_rpc_flutter",
    platforms: [
        .iOS(.v15),
    ],
    products: [
        .library(
            name: "native-rpc-flutter",
            targets: ["native_rpc_flutter"]
        ),
    ],
    dependencies: [
        .package(name: "FlutterFramework", path: "../FlutterFramework"),
        .package(name: "NativeRPCKit", path: "../../../../.."),
    ],
    targets: [
        .target(
            name: "native_rpc_flutter",
            dependencies: [
                .product(name: "FlutterFramework", package: "FlutterFramework"),
                .product(name: "NativeRPCKit", package: "NativeRPCKit"),
            ],
            resources: [
                .process("Resources/PrivacyInfo.xcprivacy"),
            ]
        ),
    ]
)
