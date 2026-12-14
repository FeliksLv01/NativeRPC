// NativeRPCFFIRuntime.swift
// NativeRPC
//
// Generic C ABI bridge for Flutter FFI (dart:ffi) and other native FFI clients.
// Exposes a fixed set of C functions shared across ALL registered services —
// every call still routes through NativeRPCConnection + NativeRPCStub + Interceptors.

import Foundation

/// The Flutter transport may attach after the first synchronous FFI call.
private final class FlutterScopeConnection: NativeRPCConnection, @unchecked Sendable {
    @MainActor var deliver: (@MainActor @Sendable (String) -> Void)?

    override func send(_ jsonString: String) {
        DispatchQueue.main.async { [weak self] in
            guard let self, self.isActive else { return }
            self.deliver?(jsonString)
        }
    }
}

/// Manages FFI connection scopes backed by real `NativeRPCConnection` + `NativeRPCStub`.
public final class NativeRPCFFIRuntime: @unchecked Sendable {
    public static let shared = NativeRPCFFIRuntime()

    private let lock = NativeRPCLock()
    private struct Scope {
        let connection: NativeRPCConnection
        let syncMethods: Set<String>?
    }
    private var connections: [String: Scope] = [:]

    private init() {}

    /// Opens a new FFI-backed connection scope and pre-warms `syncServices` on MainActor
    /// so subsequent caller-thread synchronous calls can execute without MainActor hops.
    @MainActor
    public func open(
        connectionType: NativeRPCConnectionType = .flutter,
        syncServices: [String] = []
    ) throws -> String {
        let scope = UUID().uuidString
        let connection = FlutterScopeConnection(connectionType: connectionType)
        do {
            for name in Set(syncServices) where !name.isEmpty {
                _ = try connection.stub?.holder(named: name)
            }
        } catch {
            connection.close()
            throw error
        }
        lock.withLock { connections[scope] = Scope(connection: connection, syncMethods: nil) }
        return scope
    }

    /// Bind the engine's BasicMessageChannel once. The FFI scope owns the connection.
    @_spi(Flutter) @MainActor
    public func bindFlutter(scope: String, send: @escaping @MainActor @Sendable (String) -> Void) throws -> NativeRPCConnection {
        guard let connection = lock.withLock({ connections[scope]?.connection }) as? FlutterScopeConnection,
              connection.connectionType == .flutter, connection.isActive, connection.deliver == nil else {
            throw NativeRPCError.connectionError("Unavailable Flutter scope")
        }
        connection.deliver = send
        return connection
    }

    private func syncStub(scope: String, service: String, method: String) throws -> NativeRPCStub {
        let (stub, isFlutter) = try lock.withLock {
            guard let entry = connections[scope], entry.connection.isActive, let stub = entry.connection.stub else {
                throw NativeRPCError.connectionError("Connection closed")
            }
            if let allowed = entry.syncMethods, !allowed.contains("\(service).\(method)") {
                throw NativeRPCError.methodNotFound("\(service).\(method)")
            }
            return (stub, entry.syncMethods == nil && entry.connection.connectionType == .flutter)
        }
        if isFlutter && stub.cachedHolder(named: service) == nil {
            // Only a cold lookup needs the main actor. Never hold the scope lock during a hop.
            if Thread.isMainThread {
                _ = try MainActor.assumeIsolated { try stub.holder(named: service) }
            } else {
                _ = try DispatchQueue.main.sync { try stub.holder(named: service) }
            }
        }
        return stub
    }

    /// Synchronous binary RPC call routed through the stub and its interceptors.
    public func callBinarySync(
        scope: String,
        service: String,
        method: String,
        payload: UnsafeRawBufferPointer
    ) throws -> Data {
        let stub = try syncStub(scope: scope, service: service, method: method)
        return try stub.handleBinaryCallSync(service: service, method: method, payload: payload)
    }

    /// Asynchronous binary RPC call routed through `NativeRPCStub` and its interceptors.
    public func callBinaryAsync(
        scope: String,
        service: String,
        method: String,
        payload: Data
    ) async throws -> Data {
        let stub: NativeRPCStub = try lock.withLock {
            guard let entry = connections[scope], entry.connection.isActive, let stub = entry.connection.stub else {
                throw NativeRPCError.connectionError("Connection closed")
            }
            return stub
        }
        return try await stub.handleBinaryCallAsync(service: service, method: method, payload: payload)
    }

    /// Synchronous JSON RPC call routed through `NativeRPCStub` and its interceptors.
    public func callJSONSync(
        scope: String,
        service: String,
        method: String,
        jsonData: Data
    ) throws -> Data {
        let stub = try syncStub(scope: scope, service: service, method: method)
        return try stub.handleJSONCallSync(service: service, method: method, jsonData: jsonData)
    }

    /// Attaches an externally owned connection (e.g., from `NativeRPCJSRuntime`) under `scope`
    /// so JSON, events, and binary FFI/JSI calls share the exact same `NativeRPCStub` and service state.
    internal func attachConnection(scope: String, connection: NativeRPCConnection, syncMethods: Set<String>) {
        lock.withLock { connections[scope] = Scope(connection: connection, syncMethods: syncMethods) }
    }

    /// Detaches an externally owned connection without closing it (owner handles teardown).
    internal func detachConnection(scope: String) {
        lock.withLock { _ = connections.removeValue(forKey: scope) }
    }

    public func close(_ scope: String) {
        guard let conn = lock.withLock({ connections.removeValue(forKey: scope)?.connection }) else { return }
        if Thread.isMainThread {
            MainActor.assumeIsolated { conn.close() }
        } else {
            Task { @MainActor in conn.close() }
        }
    }
}

// MARK: - Fixed C ABI Exports (5 symbols total for all services)

private func allocateBytes(_ data: Data, outLen: UnsafeMutablePointer<Int32>) -> UnsafeMutablePointer<UInt8>? {
    outLen.pointee = Int32(data.count)
    guard !data.isEmpty else { return nil }
    let buf = UnsafeMutablePointer<UInt8>.allocate(capacity: data.count)
    data.copyBytes(to: buf, count: data.count)
    return buf
}

private func allocateError(_ error: Error, outLen: UnsafeMutablePointer<Int32>, outStatus: UnsafeMutablePointer<Int32>) -> UnsafeMutablePointer<UInt8>? {
    let rpc = error as? NativeRPCError ?? NativeRPCError.internalError(error.localizedDescription)
    outStatus.pointee = Int32(rpc.code)
    let data = Data(rpc.message.utf8)
    return allocateBytes(data, outLen: outLen)
}

/// Opens an FFI session. `syncServicesCsv` is an optional comma-separated list of service names to pre-warm.
/// Returns a newly allocated UTF-8 C string (free with `nrpc_ffi_free_cstr`), or NULL on error.
@_cdecl("nrpc_ffi_open")
public func nrpc_ffi_open(_ syncServicesCsv: UnsafePointer<CChar>?) -> UnsafeMutablePointer<CChar>? {
    let names: [String]
    if let syncServicesCsv {
        names = String(cString: syncServicesCsv)
            .split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
    } else {
        names = []
    }

    let scope: String?
    if Thread.isMainThread {
        scope = MainActor.assumeIsolated {
            try? NativeRPCFFIRuntime.shared.open(connectionType: .flutter, syncServices: names)
        }
    } else {
        scope = DispatchQueue.main.sync {
            MainActor.assumeIsolated {
                try? NativeRPCFFIRuntime.shared.open(connectionType: .flutter, syncServices: names)
            }
        }
    }
    guard let scope else { return nil }
    return strdup(scope)
}

/// Executes a synchronous binary RPC call through `NativeRPCStub`.
/// Sets `outStatus` to `0` on success (returned buffer is binary result), or non-zero error code (returned buffer is UTF-8 error message).
@_cdecl("nrpc_ffi_call_binary_sync")
public func nrpc_ffi_call_binary_sync(
    _ scopePtr: UnsafePointer<CChar>,
    _ servicePtr: UnsafePointer<CChar>,
    _ methodPtr: UnsafePointer<CChar>,
    _ inPtr: UnsafePointer<UInt8>?,
    _ inLen: Int32,
    _ outLen: UnsafeMutablePointer<Int32>,
    _ outStatus: UnsafeMutablePointer<Int32>
) -> UnsafeMutablePointer<UInt8>? {
    let scope = String(cString: scopePtr)
    let service = String(cString: servicePtr)
    let method = String(cString: methodPtr)
    let raw = UnsafeRawBufferPointer(start: inPtr, count: max(0, Int(inLen)))
    do {
        let result = try NativeRPCFFIRuntime.shared.callBinarySync(
            scope: scope,
            service: service,
            method: method,
            payload: raw
        )
        outStatus.pointee = 0
        return allocateBytes(result, outLen: outLen)
    } catch {
        return allocateError(error, outLen: outLen, outStatus: outStatus)
    }
}

/// Callback signature for asynchronous FFI calls (compatible with Dart `NativeCallable.listener`).
/// Parameters: (requestId, status, dataPtr, dataLen). Caller must free `dataPtr` via `nrpc_ffi_free`.
public typealias NativeRPCFFIAsyncCallback = @convention(c) (
    Int64,
    Int32,
    UnsafeMutablePointer<UInt8>?,
    Int32
) -> Void

private struct SendableFFICallback: @unchecked Sendable {
    let fn: NativeRPCFFIAsyncCallback
}

/// Executes an asynchronous binary RPC call through `NativeRPCStub`.
/// Copies `inPtr` immediately so the caller may free/reuse its input buffer upon return.
/// Invokes `callback(requestId, status, outPtr, outLen)` when the async Swift operation completes.
@_cdecl("nrpc_ffi_call_binary_async")
public func nrpc_ffi_call_binary_async(
    _ scopePtr: UnsafePointer<CChar>,
    _ servicePtr: UnsafePointer<CChar>,
    _ methodPtr: UnsafePointer<CChar>,
    _ inPtr: UnsafePointer<UInt8>?,
    _ inLen: Int32,
    _ requestId: Int64,
    _ callback: NativeRPCFFIAsyncCallback
) {
    let scope = String(cString: scopePtr)
    let service = String(cString: servicePtr)
    let method = String(cString: methodPtr)
    let payload: Data = (inPtr != nil && inLen > 0) ? Data(bytes: inPtr!, count: Int(inLen)) : Data()
    let boxedCallback = SendableFFICallback(fn: callback)

    Task {
        var outLen: Int32 = 0
        var outStatus: Int32 = 0
        do {
            let result = try await NativeRPCFFIRuntime.shared.callBinaryAsync(
                scope: scope,
                service: service,
                method: method,
                payload: payload
            )
            let ptr = allocateBytes(result, outLen: &outLen)
            boxedCallback.fn(requestId, 0, ptr, outLen)
        } catch {
            let ptr = allocateError(error, outLen: &outLen, outStatus: &outStatus)
            boxedCallback.fn(requestId, outStatus, ptr, outLen)
        }
    }
}

/// Executes a synchronous JSON RPC call through `NativeRPCStub` (same Stub & Interceptors).
@_cdecl("nrpc_ffi_call_json_sync")
public func nrpc_ffi_call_json_sync(
    _ scopePtr: UnsafePointer<CChar>,
    _ servicePtr: UnsafePointer<CChar>,
    _ methodPtr: UnsafePointer<CChar>,
    _ inPtr: UnsafePointer<UInt8>?,
    _ inLen: Int32,
    _ outLen: UnsafeMutablePointer<Int32>,
    _ outStatus: UnsafeMutablePointer<Int32>
) -> UnsafeMutablePointer<UInt8>? {
    let scope = String(cString: scopePtr)
    let service = String(cString: servicePtr)
    let method = String(cString: methodPtr)
    let input: Data
    if let inPtr, inLen > 0 {
        input = Data(bytes: inPtr, count: Int(inLen))
    } else {
        input = Data()
    }
    do {
        let result = try NativeRPCFFIRuntime.shared.callJSONSync(
            scope: scope,
            service: service,
            method: method,
            jsonData: input
        )
        outStatus.pointee = 0
        return allocateBytes(result, outLen: outLen)
    } catch {
        return allocateError(error, outLen: outLen, outStatus: outStatus)
    }
}

/// Closes an FFI session and destroys all services owned by its `NativeRPCStub`.
@_cdecl("nrpc_ffi_close")
public func nrpc_ffi_close(_ scopePtr: UnsafePointer<CChar>) {
    let scope = String(cString: scopePtr)
    NativeRPCFFIRuntime.shared.close(scope)
}

/// Frees a buffer returned by `nrpc_ffi_call_*_sync`.
@_cdecl("nrpc_ffi_free")
public func nrpc_ffi_free(_ ptr: UnsafeMutablePointer<UInt8>?) {
    ptr?.deallocate()
}

/// Frees a C string returned by `nrpc_ffi_open`.
@_cdecl("nrpc_ffi_free_cstr")
public func nrpc_ffi_free_cstr(_ ptr: UnsafeMutablePointer<CChar>?) {
    free(ptr)
}
