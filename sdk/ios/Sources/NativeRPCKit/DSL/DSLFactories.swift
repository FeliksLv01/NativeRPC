// DSLFactories.swift
// NativeRPC v2
//
// Factory functions for DSL syntax

import Foundation

// MARK: - Service Name

/// Defines the name of the service
///
/// - Note: **Deprecated in v2.2** - Service name is now automatically set from the
///   `serviceName` class property. You no longer need to call `Name()` in your definition.
@available(*, deprecated, message: "Name() is no longer needed. Service name is automatically set from the serviceName class property.")
public func Name(_ name: String) -> ServiceNameDefinition {
    ServiceNameDefinition(name: name)
}

// MARK: - Constants

/// Defines a constant value
public func Constant(_ name: String, _ value: Any?) -> ConstantDefinition {
    ConstantDefinition(name: name) { value }
}

/// Defines a lazily-evaluated constant value
public func Constant(_ name: String, @_implicitSelfCapture _ provider: @escaping () -> Any?) -> ConstantDefinition {
    ConstantDefinition(name: name, valueProvider: provider)
}

// MARK: - Sync Functions

/// Creates a synchronous function with no parameters
public func Function<R: Encodable>(_ name: String, @_implicitSelfCapture _ body: @escaping () throws -> R) -> SyncFunctionDefinition<VoidParams, R> {
    SyncFunctionDefinition(name: name, argumentsCount: 0) { _ in try body() }
}

/// Creates a synchronous function returning Void (no return value)
public func Function(_ name: String, @_implicitSelfCapture _ body: @escaping () throws -> Void) -> SyncFunctionDefinition<VoidParams, VoidResult> {
    SyncFunctionDefinition(name: name, argumentsCount: 0) { _ in
        try body()
        return VoidResult()
    }
}

/// Creates a synchronous function with Codable parameters
public func Function<Params: Decodable, R: Encodable>(_ name: String, @_implicitSelfCapture _ body: @escaping (Params) throws -> R) -> SyncFunctionDefinition<Params, R> {
    SyncFunctionDefinition(name: name, argumentsCount: 1, body: body)
}

/// Creates a synchronous function with Codable parameters returning Void
public func Function<Params: Decodable>(_ name: String, @_implicitSelfCapture _ body: @escaping (Params) throws -> Void) -> SyncFunctionDefinition<Params, VoidResult> {
    SyncFunctionDefinition(name: name, argumentsCount: 1) { params in
        try body(params)
        return VoidResult()
    }
}

// MARK: - Functions safe for direct invocation on a JS caller thread

public func CallerFunction<R: Encodable>(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping () throws -> R) -> SyncFunctionDefinition<VoidParams, R> {
    let function = SyncFunctionDefinition<VoidParams, R>(name: name, argumentsCount: 0) { _ in try body() }
    function.allowsCallerSync = true
    return function.runInBackground()
}

/// Creates a synchronous function returning Void (no return value)
public func CallerFunction(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping () throws -> Void) -> SyncFunctionDefinition<VoidParams, VoidResult> {
    let function = SyncFunctionDefinition<VoidParams, VoidResult>(name: name, argumentsCount: 0) { _ in
        try body()
        return VoidResult()
    }
    function.allowsCallerSync = true
    return function.runInBackground()
}

/// Creates a synchronous function with Codable parameters
public func CallerFunction<Params: Decodable, R: Encodable>(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping (Params) throws -> R) -> SyncFunctionDefinition<Params, R> {
    let function = SyncFunctionDefinition(name: name, argumentsCount: 1, body: body)
    function.allowsCallerSync = true
    return function.runInBackground()
}

/// Creates a synchronous function with Codable parameters returning Void
public func CallerFunction<Params: Decodable>(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping (Params) throws -> Void) -> SyncFunctionDefinition<Params, VoidResult> {
    let function = SyncFunctionDefinition<Params, VoidResult>(name: name, argumentsCount: 1) { params in
        try body(params)
        return VoidResult()
    }
    function.allowsCallerSync = true
    return function.runInBackground()
}

// MARK: - Async Functions (Swift Concurrency, MainActor by default)

/// Creates an asynchronous function with no parameters (Swift async/await)
///
/// The body runs on MainActor by default for UI safety.
/// Use `BackgroundAsyncFunction` for CPU-intensive operations that don't touch UI.
public func AsyncFunction<R: Encodable & Sendable>(_ name: String, @_implicitSelfCapture _ body: @MainActor @Sendable @escaping () async throws -> R) -> AsyncFunctionDefinition<VoidParams, R> {
    AsyncFunctionDefinition(name: name, argumentsCount: 0) { _ in
        try await body()
    }
}

/// Creates an asynchronous function with no parameters returning Void
///
/// The body runs on MainActor by default for UI safety.
public func AsyncFunction(_ name: String, @_implicitSelfCapture _ body: @MainActor @Sendable @escaping () async throws -> Void) -> AsyncFunctionDefinition<VoidParams, VoidResult> {
    AsyncFunctionDefinition(name: name, argumentsCount: 0) { _ in
        try await body()
        return VoidResult()
    }
}

/// Creates an asynchronous function with Codable parameters (Swift async/await)
///
/// The body runs on MainActor by default for UI safety.
public func AsyncFunction<Params: Decodable & Sendable, R: Encodable & Sendable>(_ name: String, @_implicitSelfCapture _ body: @MainActor @Sendable @escaping (Params) async throws -> R) -> AsyncFunctionDefinition<Params, R> {
    AsyncFunctionDefinition(name: name, argumentsCount: 1, body: body)
}

/// Creates an asynchronous function with Codable parameters returning Void
///
/// The body runs on MainActor by default for UI safety.
public func AsyncFunction<Params: Decodable & Sendable>(_ name: String, @_implicitSelfCapture _ body: @MainActor @Sendable @escaping (Params) async throws -> Void) -> AsyncFunctionDefinition<Params, VoidResult> {
    AsyncFunctionDefinition(name: name, argumentsCount: 1) { params in
        try await body(params)
        return VoidResult()
    }
}

// MARK: - Background Async Functions (No actor isolation)

/// Creates a background asynchronous function with no parameters
///
/// The body runs on the cooperative thread pool without actor isolation.
/// Use this for CPU-intensive operations that don't touch UI.
public func BackgroundAsyncFunction<R: Encodable & Sendable>(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping () async throws -> R) -> AsyncFunctionDefinition<VoidParams, R> {
    AsyncFunctionDefinition(name: name, argumentsCount: 0, backgroundBody: { _ in try await body() })
}

/// Creates a background asynchronous function with no parameters returning Void
///
/// The body runs on the cooperative thread pool without actor isolation.
public func BackgroundAsyncFunction(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping () async throws -> Void) -> AsyncFunctionDefinition<VoidParams, VoidResult> {
    AsyncFunctionDefinition(name: name, argumentsCount: 0, backgroundBody: { _ in
        try await body()
        return VoidResult()
    })
}

/// Creates a background asynchronous function with Codable parameters
///
/// The body runs on the cooperative thread pool without actor isolation.
public func BackgroundAsyncFunction<Params: Decodable & Sendable, R: Encodable & Sendable>(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping (Params) async throws -> R) -> AsyncFunctionDefinition<Params, R> {
    AsyncFunctionDefinition(name: name, argumentsCount: 1, backgroundBody: body)
}

/// Creates a background asynchronous function with Codable parameters returning Void
///
/// The body runs on the cooperative thread pool without actor isolation.
public func BackgroundAsyncFunction<Params: Decodable & Sendable>(_ name: String, @_implicitSelfCapture _ body: @Sendable @escaping (Params) async throws -> Void) -> AsyncFunctionDefinition<Params, VoidResult> {
    AsyncFunctionDefinition(name: name, argumentsCount: 1, backgroundBody: { params in
        try await body(params)
        return VoidResult()
    })
}

// MARK: - Events

/// Declares the events that this service can emit
public func Events(_ names: String...) -> EventsDefinition {
    EventsDefinition(names: names)
}

/// Declares the events that this service can emit
public func Events(_ names: [String]) -> EventsDefinition {
    EventsDefinition(names: names)
}

// MARK: - Event Observing

/// Called when a listener starts observing any event
public func OnStartObserving(@_implicitSelfCapture _ body: @escaping () -> Void) -> EventObservingDefinition {
    EventObservingDefinition(type: .startObserving, event: nil, body: body)
}

/// Called when a listener starts observing a specific event
public func OnStartObserving(_ event: String, @_implicitSelfCapture _ body: @escaping () -> Void) -> EventObservingDefinition {
    EventObservingDefinition(type: .startObserving, event: event, body: body)
}

/// Called when a listener starts observing a specific event, receiving subscription params
public func OnStartObserving(_ event: String, @_implicitSelfCapture _ body: @escaping ([String: Any]?) -> Void) -> EventObservingWithParamsDefinition {
    EventObservingWithParamsDefinition(type: .startObserving, event: event, body: body)
}

/// Called when a listener stops observing any event
public func OnStopObserving(@_implicitSelfCapture _ body: @escaping () -> Void) -> EventObservingDefinition {
    EventObservingDefinition(type: .stopObserving, event: nil, body: body)
}

/// Called when a listener stops observing a specific event
public func OnStopObserving(_ event: String, @_implicitSelfCapture _ body: @escaping () -> Void) -> EventObservingDefinition {
    EventObservingDefinition(type: .stopObserving, event: event, body: body)
}

// MARK: - Lifecycle

/// Called when the service is created
public func OnCreate(@_implicitSelfCapture _ body: @escaping () -> Void) -> LifecycleDefinition {
    LifecycleDefinition(type: .create, body: body)
}

/// Called when the service is destroyed
public func OnDestroy(@_implicitSelfCapture _ body: @escaping () -> Void) -> LifecycleDefinition {
    LifecycleDefinition(type: .destroy, body: body)
}

/// Called when the app enters foreground
public func OnAppEntersForeground(@_implicitSelfCapture _ body: @escaping () -> Void) -> LifecycleDefinition {
    LifecycleDefinition(type: .appEntersForeground, body: body)
}

/// Called when the app enters background
public func OnAppEntersBackground(@_implicitSelfCapture _ body: @escaping () -> Void) -> LifecycleDefinition {
    LifecycleDefinition(type: .appEntersBackground, body: body)
}
