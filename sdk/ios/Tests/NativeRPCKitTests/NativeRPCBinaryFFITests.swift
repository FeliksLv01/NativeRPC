// NativeRPCBinaryFFITests.swift
// NativeRPCKitTests
//
// Tests & verifies that NativeRPCBinaryCodec + NativeRPCFFIRuntime route through
// NativeRPCStub and NativeRPCInterceptor without bypassing service lifecycle.

import XCTest
@_spi(Flutter) @testable import NativeRPCKit

// MARK: - Test-Only DTOs (conforming to BOTH Codable and NativeRPCBinaryCodable)

private struct TestAddParams: Codable, Sendable, NativeRPCBinaryCodable {
    let value: Double

    init(value: Double) { self.value = value }

    init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self.value = try reader.readDouble()
    }

    func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeDouble(value)
    }
}

private struct TestCounterStats: Codable, Sendable, Equatable, NativeRPCBinaryCodable {
    let count: Double
    let min: Double
    let max: Double
    let history: [Double]
    let operationCount: Double

    init(count: Double, min: Double, max: Double, history: [Double], operationCount: Double) {
        self.count = count
        self.min = min
        self.max = max
        self.history = history
        self.operationCount = operationCount
    }

    init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self.count = try reader.readDouble()
        self.min = try reader.readDouble()
        self.max = try reader.readDouble()
        self.history = try reader.readDoubleArray()
        self.operationCount = try reader.readDouble()
    }

    func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeDouble(count)
        writer.writeDouble(min)
        writer.writeDouble(max)
        writer.writeDoubleArray(history)
        writer.writeDouble(operationCount)
    }
}

private struct TestBlobParams: Codable, Sendable, Equatable, NativeRPCBinaryCodable {
    let tag: String
    let payload: Data

    init(tag: String, payload: Data) {
        self.tag = tag
        self.payload = payload
    }

    init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self.tag = try reader.readString()
        self.payload = try reader.readBytes()
    }

    func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeString(tag)
        writer.writeBytes(payload)
    }
}

// MARK: - Test-Only Service (NOT in package implementation)

private final class TestBinaryCounterService: NativeRPCService, @unchecked Sendable {
    override class var serviceName: String { "testBinaryCounter" }

    private let lock = NSLock()
    private var count: Double = 0
    private let history: [Double] = (0..<100).map { Double($0) * 1.5 }

    @ServiceDefinitionBuilder
    override func definition() -> ServiceDefinition {
        Events("updated")
        Function("callerThread") { String(pthread_mach_thread_np(pthread_self())) }
        Function("add") { [unowned self] (params: TestAddParams) -> Double in
            self.lock.lock()
            defer { self.lock.unlock() }
            self.count += params.value
            self.emit("updated", data: ["value": self.count])
            return self.count
        }

        Function("getStats") { [unowned self] () -> TestCounterStats in
            self.lock.lock()
            let current = self.count
            self.lock.unlock()
            return TestCounterStats(
                count: current,
                min: 0,
                max: 148.5,
                history: self.history,
                operationCount: 100
            )
        }

        Function("echoBlob") { (params: TestBlobParams) -> TestBlobParams in
            params
        }

        AsyncFunction("addAsync") { [unowned self] (params: TestAddParams) async throws -> Double in
            self.lock.withLock {
                self.count += params.value
                return self.count
            }
        }
    }
}

// MARK: - Test Interceptor

private final class RecordingInterceptor: NativeRPCInterceptor, @unchecked Sendable {
    private let lock = NSLock()
    private var _willCount = 0
    private var _didCount = 0
    private var _methods: [String] = []

    var willCount: Int { lock.withLock { _willCount } }
    var didCount: Int { lock.withLock { _didCount } }
    var methods: [String] { lock.withLock { _methods } }

    func willProcessRequest(_ request: NativeRPCRequestInfo, context: NativeRPCInterceptorContext) {
        lock.withLock {
            _willCount += 1
            _methods.append(request.method)
        }
    }

    func didProcessRequest(_ response: NativeRPCResponseInfo, for request: NativeRPCRequestInfo, context: NativeRPCInterceptorContext) {
        lock.withLock {
            _didCount += 1
        }
    }
}

// MARK: - Tests

final class NativeRPCBinaryFFITests: XCTestCase {

    override func setUp() {
        super.setUp()
        NativeRPCServiceCenter.shared.register(TestBinaryCounterService.self)
    }

    @MainActor
    func testSyncDispatchStaysOnCallingThread() async throws {
        let runtime = NativeRPCJSRuntime()
        let scope = try runtime.open(type: .reactNative, syncServices: ["testBinaryCounter"]) { _, _ in }
        defer { runtime.close(scope) }
        try await Task.detached {
            let caller = String(pthread_mach_thread_np(pthread_self()))
            let frame = runtime.dispatch(
                scope: scope, frame: #"{"id":"t","method":"testBinaryCounter.callerThread"}"#, synchronous: true
            )
            let response = try JSONSerialization.jsonObject(with: Data(frame.utf8)) as? [String: Any]
            XCTAssertEqual(response?["result"] as? String, caller)
            let data = try Data().withUnsafeBytes {
                try NativeRPCFFIRuntime.shared.callBinarySync(scope: scope, service: "testBinaryCounter", method: "callerThread", payload: $0)
            }
            XCTAssertEqual(try NativeRPCBinaryReader.withData(data) { try $0.readString() }, caller)
        }.value
    }

    @MainActor
    func testSameServiceServesBothJSONAndBinaryThroughStubAndInterceptors() throws {
        let interceptor = RecordingInterceptor()
        NativeRPCServiceCenter.shared.addInterceptor(interceptor)
        defer { NativeRPCServiceCenter.shared.interceptors.removeAll() }

        let scope = try NativeRPCFFIRuntime.shared.open(
            connectionType: .flutter,
            syncServices: ["testBinaryCounter"]
        )
        defer { NativeRPCFFIRuntime.shared.close(scope) }

        // 1. Call via Binary FFI path: add(10.5) -> 10.5
        let addWriter = NativeRPCBinaryWriter()
        TestAddParams(value: 10.5).encodeBinary(to: addWriter)
        let binResultData = try addWriter.bytes.withUnsafeBytes { raw in
            try NativeRPCFFIRuntime.shared.callBinarySync(
                scope: scope,
                service: "testBinaryCounter",
                method: "add",
                payload: raw
            )
        }
        let binCount: Double = try NativeRPCBinaryReader.withData(binResultData) { try $0.readDouble() }
        XCTAssertEqual(binCount, 10.5, accuracy: 1e-9)

        // 2. Call the EXACT SAME service instance via JSON path: add(4.5) -> 15.0
        let jsonReq = Data(#"{"value":4.5}"#.utf8)
        let jsonResp = try NativeRPCFFIRuntime.shared.callJSONSync(
            scope: scope,
            service: "testBinaryCounter",
            method: "add",
            jsonData: jsonReq
        )
        let jsonObj = try XCTUnwrap(JSONSerialization.jsonObject(with: jsonResp) as? [String: Any])
        XCTAssertEqual(jsonObj["result"] as? Double ?? -1, 15.0, accuracy: 1e-9)

        // 3. Read back structured DTO via Binary path -> reflects cumulative state 15.0!
        let statsData = try UnsafeRawBufferPointer(start: nil, count: 0).withDummy { raw in
            try NativeRPCFFIRuntime.shared.callBinarySync(
                scope: scope,
                service: "testBinaryCounter",
                method: "getStats",
                payload: raw
            )
        }
        let stats: TestCounterStats = try NativeRPCBinaryReader.withData(statsData) {
            try TestCounterStats(fromBinary: &$0)
        }
        XCTAssertEqual(stats.count, 15.0, accuracy: 1e-9)
        XCTAssertEqual(stats.history.count, 100)

        // 4. Verify interceptor observed ALL 3 calls through NativeRPCStub
        XCTAssertEqual(interceptor.willCount, 3)
        XCTAssertEqual(interceptor.didCount, 3)
        XCTAssertEqual(interceptor.methods, [
            "testBinaryCounter.add",
            "testBinaryCounter.add",
            "testBinaryCounter.getStats"
        ])
    }

    @MainActor
    func testFlutterBindingSharesStateEventsAndClose() async throws {
        let runtime = NativeRPCFFIRuntime.shared
        let scope = try runtime.open()
        defer { runtime.close(scope) }
        let subscribed = expectation(description: "channel subscribed")
        let event = expectation(description: "FFI emission received over channel")
        let connection = try runtime.bindFlutter(scope: scope) { frame in
            if frame.contains(#""result":true"#) { subscribed.fulfill() }
            if frame.contains("testBinaryCounter.updated") { event.fulfill() }
        }
        XCTAssertThrowsError(try runtime.bindFlutter(scope: scope) { _ in })
        let writer = NativeRPCBinaryWriter()
        TestAddParams(value: 3).encodeBinary(to: writer)
        _ = try await runtime.callBinaryAsync(scope: scope, service: "testBinaryCounter", method: "addAsync", payload: writer.toData())
        connection.handleReceivedString(#"{"id":"s","method":"rpc.subscribe","params":{"event":"testBinaryCounter.updated"}}"#)
        await fulfillment(of: [subscribed], timeout: 3)
        let result = try writer.bytes.withUnsafeBytes {
            try runtime.callBinarySync(scope: scope, service: "testBinaryCounter", method: "add", payload: $0)
        }
        XCTAssertEqual(try NativeRPCBinaryReader.withData(result) { try $0.readDouble() }, 6)
        await fulfillment(of: [event], timeout: 3)
        runtime.close(scope)
        XCTAssertFalse(connection.isActive)
        XCTAssertTrue(connection.getActiveSubscriptions().isEmpty)
        XCTAssertThrowsError(try runtime.bindFlutter(scope: scope) { _ in })
    }

    @MainActor
    func testFirstSyncCallToAnotherServiceWarmsOnlyThatService() async throws {
        NativeRPCServiceCenter.shared.register(OtherCounter.self)
        defer { NativeRPCServiceCenter.shared.unregister(OtherCounter.self) }
        let runtime = NativeRPCFFIRuntime.shared
        let scope = try runtime.open()
        defer { runtime.close(scope) }
        let writer = NativeRPCBinaryWriter()
        TestAddParams(value: 2).encodeBinary(to: writer)
        _ = try await runtime.callBinaryAsync(scope: scope, service: "testBinaryCounter", method: "addAsync", payload: writer.toData())
        let bytes = try await Task.detached {
            try Data().withUnsafeBytes {
                try runtime.callBinarySync(scope: scope, service: "otherCounter", method: "version", payload: $0)
            }
        }.value
        XCTAssertEqual(try NativeRPCBinaryReader.withData(bytes) { try $0.readString() }, "ok")
    }

    @MainActor
    func testCABIFunctionsAndCloseLifecycle() throws {
        let scopeCStr = try XCTUnwrap("testBinaryCounter".withCString { nrpc_ffi_open($0) })
        defer { nrpc_ffi_free_cstr(scopeCStr) }

        let writer = NativeRPCBinaryWriter()
        TestAddParams(value: 7.0).encodeBinary(to: writer)

        var outLen: Int32 = 0
        var outStatus: Int32 = -1
        let resPtr: UnsafeMutablePointer<UInt8>? = "testBinaryCounter".withCString { svc in
            "add".withCString { method in
                writer.bytes.withUnsafeBufferPointer { buf in
                    nrpc_ffi_call_binary_sync(scopeCStr, svc, method, buf.baseAddress, Int32(buf.count), &outLen, &outStatus)
                }
            }
        }
        defer { nrpc_ffi_free(resPtr) }

        XCTAssertEqual(outStatus, 0)
        XCTAssertEqual(outLen, 8)
        let data = Data(bytes: try XCTUnwrap(resPtr), count: Int(outLen))
        let val: Double = try NativeRPCBinaryReader.withData(data) { try $0.readDouble() }
        XCTAssertEqual(val, 7.0, accuracy: 1e-9)

        // Close scope -> subsequent call must fail with connection closed error
        nrpc_ffi_close(scopeCStr)
        var errLen: Int32 = 0
        var errStatus: Int32 = 0
        let errPtr: UnsafeMutablePointer<UInt8>? = "testBinaryCounter".withCString { svc in
            "add".withCString { method in
                writer.bytes.withUnsafeBufferPointer { buf in
                    nrpc_ffi_call_binary_sync(scopeCStr, svc, method, buf.baseAddress, Int32(buf.count), &errLen, &errStatus)
                }
            }
        }
        defer { nrpc_ffi_free(errPtr) }
        XCTAssertNotEqual(errStatus, 0)
    }

    @MainActor
    func testAsyncBinaryCallLazilyCreatesServiceThroughStub() async throws {
        // Open WITHOUT pre-warming any sync services — async binary call must lazily create holder!
        let scope = try NativeRPCFFIRuntime.shared.open(connectionType: .flutter, syncServices: [])
        defer { NativeRPCFFIRuntime.shared.close(scope) }

        let writer = NativeRPCBinaryWriter()
        TestAddParams(value: 21.5).encodeBinary(to: writer)

        let resData = try await NativeRPCFFIRuntime.shared.callBinaryAsync(
            scope: scope,
            service: "testBinaryCounter",
            method: "addAsync",
            payload: writer.toData()
        )
        let value: Double = try NativeRPCBinaryReader.withData(resData) { try $0.readDouble() }
        XCTAssertEqual(value, 21.5, accuracy: 1e-9)
    }

    @MainActor
    func testJSRuntimeSyncRoutesThroughStubInterceptorsAndPreservesErrorId() throws {
        let interceptor = RecordingInterceptor()
        NativeRPCServiceCenter.shared.addInterceptor(interceptor)
        defer { NativeRPCServiceCenter.shared.interceptors.removeAll() }

        let runtime = NativeRPCJSRuntime()
        let scope = try runtime.open(type: .reactNative, syncServices: ["testBinaryCounter"]) { _, _ in }

        let raw = runtime.dispatch(
            scope: scope,
            frame: #"{"id":"sync-1","method":"testBinaryCounter.add","params":{"value":3.5}}"#,
            synchronous: true
        )
        let obj = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(raw.utf8)) as? [String: Any])
        XCTAssertEqual(obj["id"] as? String, "sync-1")
        XCTAssertEqual(obj["result"] as? Double ?? -1, 3.5, accuracy: 1e-9)
        XCTAssertEqual(interceptor.willCount, 1)
        XCTAssertEqual(interceptor.didCount, 1)
        XCTAssertEqual(interceptor.methods, ["testBinaryCounter.add"])

        runtime.close(scope)
        let closedRaw = runtime.dispatch(
            scope: scope,
            frame: #"{"id":"sync-2","method":"testBinaryCounter.add","params":{"value":1}}"#,
            synchronous: true
        )
        let closedObj = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(closedRaw.utf8)) as? [String: Any])
        XCTAssertEqual(closedObj["id"] as? String, "sync-2")
        XCTAssertNotNil(closedObj["error"])
    }

    @MainActor
    func testLazyBinaryServiceKeepsRNSyncAllowlist() async throws {
        let runtime = NativeRPCJSRuntime()
        let scope = try runtime.open(type: .reactNative, syncServices: []) { _, _ in }
        defer { runtime.close(scope) }
        let writer = NativeRPCBinaryWriter()
        TestAddParams(value: 1).encodeBinary(to: writer)
        let ffi = NativeRPCFFIRuntime.shared
        _ = try await ffi.callBinaryAsync(scope: scope, service: "testBinaryCounter", method: "addAsync", payload: writer.toData())
        XCTAssertThrowsError(try writer.bytes.withUnsafeBytes {
            try ffi.callBinarySync(scope: scope, service: "testBinaryCounter", method: "add", payload: $0)
        }) { error in
            XCTAssertEqual((error as? NativeRPCError)?.code, NativeRPCErrorCode.methodNotFound)
        }
    }

    @MainActor
    func testJSRuntimeAndFFIRuntimeShareUnifiedScopeAndServiceState() throws {
        let runtime = NativeRPCJSRuntime()
        let scope = try runtime.open(type: .reactNative, syncServices: ["testBinaryCounter"]) { _, _ in }

        // Mutate via Binary FFI on the RN scope: +6.0 -> 6.0
        let writer = NativeRPCBinaryWriter()
        TestAddParams(value: 6.0).encodeBinary(to: writer)
        let binOut = try writer.bytes.withUnsafeBytes { raw in
            try NativeRPCFFIRuntime.shared.callBinarySync(
                scope: scope,
                service: "testBinaryCounter",
                method: "add",
                payload: raw
            )
        }
        let afterBin: Double = try NativeRPCBinaryReader.withData(binOut) { try $0.readDouble() }
        XCTAssertEqual(afterBin, 6.0, accuracy: 1e-9)

        // Mutate via JSON JSRuntime on the EXACT SAME scope: +4.0 -> 10.0
        let jsonOut = runtime.dispatch(
            scope: scope,
            frame: #"{"id":"mix-1","method":"testBinaryCounter.add","params":{"value":4.0}}"#,
            synchronous: true
        )
        let jsonObj = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(jsonOut.utf8)) as? [String: Any])
        XCTAssertEqual(jsonObj["result"] as? Double ?? -1, 10.0, accuracy: 1e-9)

        // Closing RN scope detaches and invalidates FFI binary calls too
        runtime.close(scope)
        XCTAssertThrowsError(
            try writer.bytes.withUnsafeBytes { raw in
                try NativeRPCFFIRuntime.shared.callBinarySync(
                    scope: scope,
                    service: "testBinaryCounter",
                    method: "add",
                    payload: raw
                )
            }
        )
    }
}

private extension UnsafeRawBufferPointer {
    func withDummy<T>(_ body: (UnsafeRawBufferPointer) throws -> T) rethrows -> T {
        try body(self)
    }
}

private final class OtherCounter: NativeRPCService {
    @ServiceDefinitionBuilder override func definition() -> ServiceDefinition {
        Function("version") { "ok" }
    }
}
