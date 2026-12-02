// swift-tools-version: 6.0

import PackageDescription
import CompilerPluginSupport

let package = Package(
    name: "NativeRPCKit",
    platforms: [
        .iOS(.v15),
        .macOS(.v12),
        .tvOS(.v15),
        .watchOS(.v8)
    ],
    products: [
        .library(
            name: "NativeRPCKit",
            targets: ["NativeRPCKit"]
        ),
    ],
    dependencies: [
        .package(url: "https://github.com/swiftlang/swift-syntax.git", from: "600.0.0"),
    ],
    targets: [
        .macro(
            name: "NativeRPCKitMacros",
            dependencies: [
                .product(name: "SwiftSyntax", package: "swift-syntax"),
                .product(name: "SwiftSyntaxBuilder", package: "swift-syntax"),
                .product(name: "SwiftSyntaxMacros", package: "swift-syntax"),
                .product(name: "SwiftCompilerPlugin", package: "swift-syntax"),
            ],
            path: "sdk/ios/Sources/NativeRPCKitMacros"
        ),
        .target(
            name: "NativeRPCKit",
            dependencies: ["NativeRPCKitMacros"],
            path: "sdk/ios/Sources/NativeRPCKit",
            swiftSettings: [
                .enableExperimentalFeature("SymbolLinkageMarkers"),
            ]
        ),
        .testTarget(
            name: "NativeRPCKitTests",
            dependencies: ["NativeRPCKit"],
            path: "sdk/ios/Tests/NativeRPCKitTests",
            swiftSettings: [
                .enableExperimentalFeature("SymbolLinkageMarkers"),
            ]
        ),
        .testTarget(
            name: "NativeRPCKitMacrosTests",
            dependencies: [
                "NativeRPCKitMacros",
                .product(name: "SwiftSyntaxMacrosTestSupport", package: "swift-syntax"),
            ],
            path: "sdk/ios/Tests/NativeRPCKitMacrosTests"
        ),
    ]
)
