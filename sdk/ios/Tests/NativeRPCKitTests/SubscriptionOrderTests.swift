import XCTest
@testable import NativeRPCKit

private final class OrderedService: NativeRPCService {
    var changes = [String]()
    @ServiceDefinitionBuilder override func definition() -> ServiceDefinitionContainer {
        Events("ping")
        OnStartObserving("ping") { self.changes.append("start") }
        OnStopObserving("ping") { self.changes.append("stop") }
    }
}

final class SubscriptionOrderTests: XCTestCase {
    func testConcurrentAutoScanAndReset() {
        let center = NativeRPCServiceCenter.shared
        defer { center.reset() }
        for _ in 0..<10 {
            center.reset()
            DispatchQueue.concurrentPerform(iterations: 16) { _ in
                center.autoScan()
                XCTAssertTrue(center.isRegistered(name: "macroCounter"))
                XCTAssertTrue(center.isRegistered(name: "customInitService"))
            }
            center.unregister(name: "macroCounter")
            center.autoScan()
            XCTAssertFalse(center.isRegistered(name: "macroCounter"))
        }
    }

    @MainActor
    func testMixedFramesPreserveOrderAndOnlyNotifyFirstAndLastListener() async throws {
        let center = NativeRPCServiceCenter.shared
        center.register(OrderedService.self)
        defer { center.unregister(OrderedService.self) }
        let done = expectation(description: "all replies")
        done.expectedFulfillmentCount = 50
        let (frames, writer) = AsyncStream<String>.makeStream()
        let connection = CallbackConnection(connectionType: .webView) { frame in
            writer.yield(frame)
            done.fulfill()
        }
        defer { connection.close() }
        let stub = try XCTUnwrap(connection.stub)
        for i in 0..<50 {
            let action = i % 5 < 2 ? "subscribe" : "unsubscribe"
            let frame = #"{"id":"\#(i)","method":"rpc.\#(action)","params":{"event":"orderedService.ping"}}"#
            switch i % 3 {
            case 0: connection.handleReceivedString(frame)
            case 1: connection.handleReceivedJSON(try XCTUnwrap(JSONSerialization.jsonObject(with: Data(frame.utf8)) as? [String: Any]))
            default: stub.handleParsedMessage(try NativeRPCMessageParser.parse(Data(frame.utf8)))
            }
        }
        await fulfillment(of: [done], timeout: 5)
        writer.finish()
        var ids = [String]()
        for await frame in frames {
            let result = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(frame.utf8)) as? [String: Any])
            XCTAssertEqual(result["result"] as? Bool, true)
            ids.append(try XCTUnwrap(result["id"] as? String))
        }
        XCTAssertEqual(ids, (0..<50).map(String.init))
        let service = try XCTUnwrap(try stub.holder(named: "orderedService").service as? OrderedService)
        XCTAssertEqual(service.changes, Array(repeating: ["start", "stop"], count: 10).flatMap { $0 })
        XCTAssertTrue(connection.getActiveSubscriptions().isEmpty)
    }
}
