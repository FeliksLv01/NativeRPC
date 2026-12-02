// NativeRPCKit.swift
// NativeRPCKit v2
//
// Public API exports

// Re-export all public types for convenient importing

// Core
@_exported import struct Foundation.Data
@_exported import struct Foundation.UUID

// The module exports are automatic in Swift Package Manager
// All public types from the following files are available:

// Core/
// - NativeRPCMessage.swift: NativeRPCMessageType, NativeRPCRequest, NativeRPCResponse, NativeRPCEvent, NativeRPCSubscription, NativeRPCErrorInfo
// - NativeRPCError.swift: NativeRPCError
// - NativeRPCService.swift: NativeRPCServiceProtocol, NativeRPCService
// - NativeRPCServiceCenter.swift: NativeRPCServiceCenter
// - NativeRPCStub.swift: NativeRPCStub, NativeRPCStubDelegate
// - NativeRPCContext.swift: NativeRPCContext, NativeRPCConnectionType
// - NativeRPCInterceptor.swift: NativeRPCInterceptor, NativeRPCInterceptorChain, NativeRPCInterceptorContext,
//                               NativeRPCRequestInfo, NativeRPCResponseInfo, NativeRPCEventInfo,
//                               NativeRPCLoggingInterceptor

// DSL/
// - ServiceDefinition.swift: AnyDefinition, AnyServiceDefinitionElement, AnySyncFunction, AnyAsyncFunction, SyncFunctionDefinition, AsyncFunctionDefinition, ConstantDefinition, ServiceNameDefinition, EventsDefinition, EventObservingType, EventObservingDefinition, LifecycleType, LifecycleDefinition
// - ServiceDefinitionBuilder.swift: ServiceDefinitionContainer, ServiceDefinitionBuilder
// - DSLFactories.swift: Name(), Constant(), Function(), AsyncFunction(), BackgroundAsyncFunction(), Events(), OnStartObserving(), OnStopObserving(), OnCreate(), OnDestroy(), OnAppEntersForeground(), OnAppEntersBackground()
// - RPCServiceRegister.swift: RPCServiceRegister

// Codable/
// - RPCAnyCodable.swift: RPCAnyCodable

// Connection/
// - NativeRPCConnection.swift: NativeRPCConnection, CallbackConnection, InMemoryConnectionPair
// Note: NativeRPCFlutterPlugin is provided by the native_rpc_flutter package

// WebView/
// - WebViewNativeRPCBridge.swift: WebViewNativeRPCConnection (WKWebView support)
// Note: Only available when WebKit is available (iOS, macOS)
