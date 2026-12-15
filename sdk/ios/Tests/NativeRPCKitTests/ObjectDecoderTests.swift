import Foundation
import XCTest

@testable import NativeRPCKit

final class ObjectDecoderTests: XCTestCase {
    private struct Input: Codable, Equatable, Sendable {
        struct Item: Codable, Equatable, Sendable {
            let count: Int
            let enabled: Bool
            let label: String?
        }
        let items: [Item?]
        let attributes: [[String: String]]
        enum CodingKeys: String, CodingKey {
            case items = "data"
            case attributes
        }
    }

    func testPositionalFunctions() async throws {
        let join = AsyncFunction("join") { (prefix: String, first: Int, last: Int) in
            MainActor.assertIsolated()
            return "\(prefix)\(first + last)"
        }
        let output = try await join.call(args: ["sum", 1, 2])
        XCTAssertEqual(output as? String, "sum3")
        let writer = NativeRPCBinaryWriter()
        writer.writeString("sum")
        writer.writeInt32(1)
        writer.writeInt32(2)
        let bytes = try await join.callBinary(payload: writer.toData())
        let data = try XCTUnwrap(bytes)
        XCTAssertEqual(try NativeRPCBinaryReader.withData(data) { try $0.readString() }, "sum3")

        let noop = Function("noop") { (_: Int, _: String) in }
        XCTAssertTrue(try noop.call(args: [1, "two"]) is NSNull)
        let eight = Function("eight") { (a: Int, b: Int, c: Int, d: Int, e: Int, f: Int, g: Int, h: Int) in
            [a, b, c, d, e, f, g, h]
        }
        XCTAssertEqual(try eight.call(args: Array(1...8)) as? [Int], Array(1...8))
        let overflow = Function("overflow") { Int.max }
        XCTAssertThrowsError(try Data().withUnsafeBytes { try overflow.callBinary(payload: $0) })
    }

    func testSyncAndAsyncMatchJSONDecoder() async throws {
        let data = Data(
            #"{"data":[null,{"count":0,"enabled":true},{"count":1,"enabled":false,"label":null}],"attributes":[{"name":"测试"}]}"#
                .utf8)
        let expected = try JSONDecoder().decode(Input.self, from: data)
        let args = try JSONSerialization.jsonObject(with: data)
        let sync = SyncFunctionDefinition<Input, Bool>(name: "check", argumentsCount: 1) { $0 == expected }
        let async = AsyncFunctionDefinition<Input, Bool>(name: "check", argumentsCount: 1, backgroundBody: { $0 == expected })
        XCTAssertEqual(try sync.call(args: [args]) as? Bool, true)
        let result = try await async.call(args: [args])
        XCTAssertEqual(result as? Bool, true)
    }

    func testWrongPrimitiveTypesAndMissingFieldsPreserveParameterErrors() {
        let method = SyncFunctionDefinition<Input, Bool>(name: "check", argumentsCount: 1) { _ in true }
        for (item, key) in [
            (["count": true, "enabled": false] as [String: Any], "count"),
            (["count": 2, "enabled": 1], "enabled"),
            (["count": NSNull(), "enabled": false], "count"),
            (["count": 2], "enabled"),
        ] {
            let args: [String: Any] = ["data": [item], "attributes": []]
            XCTAssertThrowsError(try method.call(args: [args])) { error in
                let rpc = error as? NativeRPCError
                XCTAssertEqual(rpc?.code, NativeRPCErrorCode.invalidParams)
                XCTAssertTrue(rpc?.message.contains(key) == true, "\(error)")
            }
        }
    }

    func testNumbersAndFoundationValuesMatchJSONDecoder() throws {
        struct Params: Decodable, Equatable {
            let max: UInt64
            let min: Int64
            let date: Date
            let decimal: Decimal
            let url: URL
            let data: Data
            let values: [Float]
        }
        let json = Data(
            """
            {"max":18446744073709551615,"min":-9223372036854775808,"date":3.5,"decimal":0.125,
             "url":"https://example.com","data":"YQ==","values":[0.1,1,2.25]}
            """.utf8)
        let object = try JSONSerialization.jsonObject(with: json)
        let expected = try JSONDecoder().decode(Params.self, from: json)
        XCTAssertEqual(try NativeRPCObjectDecoder(value: object).decode(Params.self), expected)
    }

    func testRejectsOverflowAndFractionalInteger() {
        struct Params: Decodable { let field: UInt8 }
        for invalid in [-1.0, 0.5, 256.0] {
            XCTAssertThrowsError(try NativeRPCObjectDecoder(value: ["field": invalid]).decode(Params.self))
        }
    }

    func testScalarAndNestedResultsUseJSONRepresentations() async throws {
        enum State: String, Codable, Sendable { case ready }
        struct Row: Codable, Equatable {
            let index: Int64
            let flag: Bool
            let states: [State?]
            let blob: Data
            let time: Date
        }
        let scalar = SyncFunctionDefinition<VoidParams, Int64>(name: "number", argumentsCount: 0) { _ in 42 }
        XCTAssertEqual(try scalar.call(args: []) as? Int64, 42)
        let method = AsyncFunctionDefinition<VoidParams, State>(name: "state", argumentsCount: 0, backgroundBody: { _ in .ready })
        let result = try await method.call(args: [])
        XCTAssertEqual(result as? String, "ready")
        let rows = [Row(index: 1, flag: false, states: [.ready, nil], blob: Data([1, 2]), time: Date(timeIntervalSinceReferenceDate: 10))]
        let encoded = try NativeRPCObjectEncoder.object(rows)
        XCTAssertTrue(JSONSerialization.isValidJSONObject(encoded))
        let json = try JSONEncoder().encode(RPCAnyCodable(encoded))
        XCTAssertEqual(try JSONDecoder().decode([Row].self, from: json), rows)
        XCTAssertThrowsError(try NativeRPCObjectEncoder.object([Double.infinity]))
    }
}
