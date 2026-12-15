// NativeRPCKitTests.swift
// NativeRPCKit
//
// Unit tests for NativeRPCKit (Swift 6 + SwiftPM + @RPCServiceRegister macros)

import MachO
import XCTest
@testable import NativeRPCKit

// MARK: - Test Parameter & Result Types

private struct AddParams: Codable, Sendable {
    let a: Int
    let b: Int
}

private struct GreetParams: Codable, Sendable {
    let name: String
}

private struct FetchParams: Codable, Sendable {
    let id: String
}

private struct FetchResult: Codable, Sendable, Equatable {
    let id: String
    let name: String
}

private struct EventFilterParams: Codable, Sendable {
    let topic: String
}

// MARK: - Macro-Registered Services

@RPCServiceRegister("macroCounter")
final class MacroCounterService: NativeRPCService {
    private var count = 0
    private(set) var lastObservedTopic: String?
    private(set) var didCreate = false
    private(set) var didDestroy = false

    override func definition() -> ServiceDefinition {
        Function("version") { "1" }
        Function("echo") { (message: String) in message }
        Function("sum") { (a: Int32, b: Int32) in a + b }
        Function("format") { (name: String, value: Int, enabled: Bool) in
            enabled ? name + String(value) : name
        }
        Constant("initialValue", 0)

        AsyncFunction("increment") { () -> Int in
            self.count += 1
            self.emit("countChanged", data: ["count": self.count])
            return self.count
        }
        
        AsyncFunction("add") { (params: AddParams) -> Int in
            self.count += params.a + params.b
            return self.count
        }
        
        AsyncFunction("fetch") { (params: FetchParams) async throws -> FetchResult in
            FetchResult(id: params.id, name: "Item-\(params.id)")
        }
        
        BackgroundAsyncFunction("compute") { (params: AddParams) async throws -> Int in
            params.a * params.b
        }
        
        Events("countChanged")
        
        OnStartObserving("countChanged") { (params: [String: Any]?) in
            self.lastObservedTopic = params?["topic"] as? String
        }
        
        OnCreate {
            self.didCreate = true
        }
        
        OnDestroy {
            self.didDestroy = true
        }
    }
}

@RPCServiceRegister("customInitService")
public final class CustomInitService: NativeRPCService {
    public let marker: String
    
    public required init(context: NativeRPCContext) {
        self.marker = "initialized"
        super.init(context: context)
    }
    
    @ServiceDefinitionBuilder
    public override func definition() -> ServiceDefinition {
        Function("marker") { [marker] in
            marker
        }
    }
}

private final class RecordingInterceptor: NativeRPCInterceptor, @unchecked Sendable {
    private let lock = NSLock()
    private var _events: [String] = []
    
    var events: [String] {
        lock.withLock { _events }
    }
    
    func didConnect(context: NativeRPCInterceptorContext) {
        lock.withLock { _events.append("connect") }
    }
    
    func didCreateService(_ serviceName: String, context: NativeRPCInterceptorContext) {
        lock.withLock { _events.append("create:\(serviceName)") }
    }
    
    func willProcessRequest(_ request: NativeRPCRequestInfo, context: NativeRPCInterceptorContext) {
        lock.withLock { _events.append("req:\(request.type.rawValue):\(request.method)") }
    }
    
    func didProcessRequest(_ response: NativeRPCResponseInfo, for request: NativeRPCRequestInfo, context: NativeRPCInterceptorContext) {
        lock.withLock { _events.append("res:\(request.method):\(response.isSuccess)") }
    }
    
    func didSendEvent(_ event: NativeRPCEventInfo, context: NativeRPCInterceptorContext) {
        lock.withLock { _events.append("evt:\(event.event)") }
    }
    
    func didDestroyService(_ serviceName: String, context: NativeRPCInterceptorContext) {
        lock.withLock { _events.append("destroy:\(serviceName)") }
    }
    
    func didDisconnect(context: NativeRPCInterceptorContext) {
        lock.withLock { _events.append("disconnect") }
    }
}

// MARK: - Tests

final class NativeRPCKitTests: XCTestCase {
    
    override func setUp() {
        super.setUp()
        NativeRPCServiceCenter.shared.reset()
    }
    
    override func tearDown() {
        NativeRPCServiceCenter.shared.reset()
        super.tearDown()
    }
    
    // MARK: - Macro Auto-Registration

    func testScannerSkipsOnlySharedCacheImages() {
        let cached = UInt32(MH_DYLIB_IN_CACHE)
        let otherFlags = UInt32(MH_DYLDLINK | MH_TWOLEVEL)

        XCTAssertTrue(NativeRPCServiceScanner.shouldScanImage(flags: 0))
        XCTAssertTrue(NativeRPCServiceScanner.shouldScanImage(flags: otherFlags))
        XCTAssertFalse(NativeRPCServiceScanner.shouldScanImage(flags: cached))
        XCTAssertFalse(NativeRPCServiceScanner.shouldScanImage(flags: cached | otherFlags))
    }

    func testMacroAutoScanRegistersServices() {
        XCTAssertFalse(NativeRPCServiceCenter.shared.isRegistered(name: "macroCounter"))
        XCTAssertFalse(NativeRPCServiceCenter.shared.isRegistered(name: "customInitService"))
        
        NativeRPCServiceCenter.shared.autoScan()
        
        XCTAssertEqual(MacroCounterService.serviceName, "macroCounter")
        XCTAssertEqual(CustomInitService.serviceName, "customInitService")
        XCTAssertTrue(NativeRPCServiceCenter.shared.isRegistered(name: "macroCounter"))
        XCTAssertTrue(NativeRPCServiceCenter.shared.isRegistered(name: "customInitService"))
    }
    
    // MARK: - End-to-End Connection Calls, Events, Interceptors & Cleanup
    
    @MainActor
    func testReactSurfaceIsolationAndSynchronousFunctions() throws {
        NativeRPCServiceCenter.shared.autoScan()
        let runtime = NativeRPCJSRuntime()
        let first = try runtime.open(type: .reactNative, syncServices: ["macroCounter"]) { _, _ in }
        let second = try runtime.open(type: .reactNative, syncServices: ["macroCounter"]) { _, _ in }
        defer { runtime.closeAll() }

        func call(_ scope: String, _ method: String) throws -> [String: Any] {
            let request = #"{"id":"1","method":"macroCounter.\#(method)"}"#
            let frame = runtime.dispatch(scope: scope, frame: request, synchronous: true)
            return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(frame.utf8)) as? [String: Any])
        }
        XCTAssertEqual(try call(first, "version")["result"] as? String, "1")
        XCTAssertNotNil(try call(first, "increment")["error"])
        func invoke(_ method: String, _ params: String) throws -> [String: Any] {
            let frame = #"{"id":"2","method":"macroCounter.\#(method)","params":\#(params)}"#
            let response = runtime.dispatch(scope: first, frame: frame, synchronous: true)
            return try XCTUnwrap(JSONSerialization.jsonObject(with: Data(response.utf8)) as? [String: Any])
        }
        XCTAssertEqual(try invoke("echo", #"["hello"]"#)["result"] as? String, "hello")
        XCTAssertEqual(try invoke("sum", "[2,3]")["result"] as? Int, 5)
        XCTAssertEqual(try invoke("format", #"["v",2,true]"#)["result"] as? String, "v2")
        for invalid in ["[2]", "[1,2,3]", "[true,2]"] {
            let error = try invoke("sum", invalid)["error"] as? [String: Any]
            XCTAssertEqual(error?["code"] as? Int, NativeRPCErrorCode.invalidParams)
        }
        let data = try Data([2, 0, 0, 0, 3, 0, 0, 0]).withUnsafeBytes {
            try NativeRPCFFIRuntime.shared.callBinarySync(scope: first, service: "macroCounter", method: "sum", payload: $0)
        }
        XCTAssertEqual(data, Data([5, 0, 0, 0]))
        runtime.close(first)
        XCTAssertNotNil(try call(first, "version")["error"])
        XCTAssertEqual(try call(second, "version")["result"] as? String, "1")
    }

    func testEndToEndCallSubscribeEmitAndClose() async throws {
        NativeRPCServiceCenter.shared.autoScan()

        let interceptor = RecordingInterceptor()
        NativeRPCServiceCenter.shared.addInterceptor(interceptor)

        let receivedLock = NSLock()
        var receivedMessages: [String] = []
        let expectedCount = expectation(description: "receive responses and event")
        expectedCount.expectedFulfillmentCount = 5

        let connection = CallbackConnection(connectionType: .custom) { jsonString in
            receivedLock.withLock {
                receivedMessages.append(jsonString)
            }
            expectedCount.fulfill()
        }
        
        // 1. Subscribe with params
        connection.handleReceivedString(#"{"id":"1","method":"rpc.subscribe","params":{"event":"macroCounter.countChanged","topic":"updates"}}"#)
        // 2. MainActor call that emits event (produces 1 response + 1 notification)
        connection.handleReceivedString(#"{"id":"2","method":"macroCounter.increment"}"#)
        // 3. Async call with Codable params & result
        connection.handleReceivedString(#"{"id":"3","method":"macroCounter.fetch","params":{"id":"42"}}"#)
        // 4. BackgroundAsyncFunction call
        connection.handleReceivedString(#"{"id":"4","method":"macroCounter.compute","params":{"a":6,"b":7}}"#)

        await fulfillment(of: [expectedCount], timeout: 5.0)

        let messages = receivedLock.withLock { receivedMessages }
        let parsed = messages.compactMap { msg -> [String: Any]? in
            guard let data = msg.data(using: .utf8) else { return nil }
            return try? JSONSerialization.jsonObject(with: data) as? [String: Any]
        }
        
        let response2 = parsed.first { ($0["id"] as? String) == "2" }
        XCTAssertEqual(response2?["result"] as? Int, 1)
        
        let response3 = parsed.first { ($0["id"] as? String) == "3" }
        let result3 = response3?["result"] as? [String: Any]
        XCTAssertEqual(result3?["id"] as? String, "42")
        XCTAssertEqual(result3?["name"] as? String, "Item-42")
        
        let response4 = parsed.first { ($0["id"] as? String) == "4" }
        XCTAssertEqual(response4?["result"] as? Int, 42)
        
        let notification = parsed.first { ($0["method"] as? String) == "macroCounter.countChanged" }
        let eventParams = notification?["params"] as? [String: Any]
        XCTAssertEqual(eventParams?["count"] as? Int, 1)

        // Close on MainActor and verify cleanup
        await MainActor.run {
            connection.close()
        }
        XCTAssertFalse(connection.isActive)
        XCTAssertTrue(connection.getActiveServiceNames().isEmpty)
        XCTAssertTrue(connection.getActiveSubscriptions().isEmpty)

        let recorded = interceptor.events
        XCTAssertTrue(recorded.contains("connect"))
        XCTAssertTrue(recorded.contains("create:macroCounter"))
        XCTAssertTrue(recorded.contains("evt:macroCounter.countChanged"))
        XCTAssertTrue(recorded.contains("destroy:macroCounter"))
        XCTAssertTrue(recorded.contains("disconnect"))
    }
    
    // MARK: - RPCAnyCodable Bool vs Int Regression Test
    
    func testRPCAnyCodablePreservesBoolAndNumbers() throws {
        let json = #"{"flagTrue":true,"flagFalse":false,"zero":0,"one":1,"pi":3.5,"text":"ok"}"#
        let data = try XCTUnwrap(json.data(using: .utf8))
        let object = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])

        let encoded = try JSONEncoder().encode(RPCAnyCodable(object))
        let roundTrip = try XCTUnwrap(String(data: encoded, encoding: .utf8))
        let decoded = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(roundTrip.utf8)) as? [String: Any])

        XCTAssertEqual(decoded["flagTrue"] as? Bool, true)
        XCTAssertEqual(decoded["flagFalse"] as? Bool, false)
        // Ensure 0 and 1 encoded as numbers, not booleans
        XCTAssertTrue(roundTrip.contains(#""zero":0"#))
        XCTAssertTrue(roundTrip.contains(#""one":1"#))
        XCTAssertTrue(roundTrip.contains(#""flagTrue":true"#))
        XCTAssertTrue(roundTrip.contains(#""flagFalse":false"#))
    }
    
    // MARK: - Context Storage & Host Update
    
    func testContextStorageAndUpdateHost() {
        let connection = CallbackConnection(connectionType: .webView) { _ in }
        connection.context?.set("token", value: "abc")
        XCTAssertEqual(connection.context?.get("token") as String?, "abc")

        connection.updateHost(rootView: nil, rootViewController: nil)
        XCTAssertEqual(connection.context?.get("token") as String?, "abc")
    }
    
    // MARK: - Error & Logging Interceptor
    
    func testMethodNotFoundAndLoggingInterceptor() async throws {
        NativeRPCServiceCenter.shared.autoScan()
        
        let logLock = NSLock()
        var logged: [String] = []
        NativeRPCLog.handler = { _, message in
            logLock.withLock { logged.append(message) }
        }
        defer { NativeRPCLog.handler = nil }
        
        NativeRPCServiceCenter.shared.addInterceptor(NativeRPCLoggingInterceptor(logLevel: .debug))
        
        let exp = expectation(description: "receive error response")
        var responseJson: String?
        let connection = CallbackConnection(connectionType: .custom) { json in
            responseJson = json
            exp.fulfill()
        }
        
        connection.handleReceivedString(#"{"id":"err1","method":"macroCounter.missing"}"#)
        await fulfillment(of: [exp], timeout: 3.0)
        
        let data = try XCTUnwrap(responseJson?.data(using: .utf8))
        let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let err = try XCTUnwrap(parsed["error"] as? [String: Any])
        XCTAssertEqual(err["code"] as? Int, NativeRPCErrorCode.methodNotFound)
        
        let messages = logLock.withLock { logged }
        XCTAssertTrue(messages.contains { $0.contains("macroCounter.missing") })
        
        await MainActor.run {
            connection.close()
        }
    }
}
