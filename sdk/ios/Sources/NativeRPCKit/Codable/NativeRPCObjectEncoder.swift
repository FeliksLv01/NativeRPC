import Foundation

/// Builds JSON-compatible RPC results without a JSONEncoder -> Data -> JSONSerialization round trip.
/// Containers retain child encoders so nested containers and superEncoder can be written incrementally.
final class NativeRPCObjectEncoder: Encoder, SingleValueEncodingContainer {
    let codingPath: [CodingKey]
    var userInfo: [CodingUserInfoKey: Any] { [:] }
    private var scalar: Any?
    private var fields: [String: NativeRPCObjectEncoder]?
    private var elements: [NativeRPCObjectEncoder]?

    private init(path: [CodingKey]) { codingPath = path }

    static func object<T: Encodable>(_ value: T) throws -> Any {
        let root = NativeRPCObjectEncoder(path: [])
        try root.encode(value)
        guard root.scalar != nil || root.fields != nil || root.elements != nil else {
            throw EncodingError.invalidValue(value, .init(codingPath: [], debugDescription: "No value encoded"))
        }
        return root.object
    }

    private var object: Any {
        if let fields { return fields.mapValues { $0.object } }
        if let elements { return elements.map { $0.object } }
        return scalar ?? [String: Any]()
    }

    func container<Key: CodingKey>(keyedBy type: Key.Type) -> KeyedEncodingContainer<Key> {
        if fields == nil { fields = [:] }
        return KeyedEncodingContainer(Keyed<Key>(parent: self))
    }

    func unkeyedContainer() -> UnkeyedEncodingContainer {
        if elements == nil { elements = [] }
        return Unkeyed(parent: self)
    }

    func singleValueContainer() -> SingleValueEncodingContainer { self }
    func encodeNil() { scalar = NSNull() }

    func encode<T: Encodable>(_ value: T) throws {
        if value is StringTree {
            scalar = value
        } else if value is Date || value is Data || value is URL || value is Decimal {
            let data = try JSONEncoder().encode(value)
            scalar = try JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed)
        } else if let number = value as? NSNumber {
            guard number.doubleValue.isFinite else {
                throw EncodingError.invalidValue(value, .init(codingPath: codingPath, debugDescription: "Non-finite number"))
            }
            scalar = value
        } else {
            try value.encode(to: self)
        }
    }

    private struct Keyed<Key: CodingKey>: KeyedEncodingContainerProtocol {
        let parent: NativeRPCObjectEncoder
        var codingPath: [CodingKey] { parent.codingPath }
        private func child(_ key: CodingKey) -> NativeRPCObjectEncoder {
            let encoder = NativeRPCObjectEncoder(path: codingPath + [key])
            parent.fields?[key.stringValue] = encoder
            return encoder
        }
        func encodeNil(forKey key: Key) { child(key).encodeNil() }
        func encode<T: Encodable>(_ value: T, forKey key: Key) throws { try child(key).encode(value) }
        func nestedContainer<N: CodingKey>(keyedBy type: N.Type, forKey key: Key) -> KeyedEncodingContainer<N> {
            child(key).container(keyedBy: type)
        }
        func nestedUnkeyedContainer(forKey key: Key) -> UnkeyedEncodingContainer { child(key).unkeyedContainer() }
        func superEncoder() -> Encoder { child(PathKey(stringValue: "super")) }
        func superEncoder(forKey key: Key) -> Encoder { child(key) }
    }

    private struct Unkeyed: UnkeyedEncodingContainer {
        let parent: NativeRPCObjectEncoder
        var codingPath: [CodingKey] { parent.codingPath }
        var count: Int { parent.elements?.count ?? 0 }
        private func child() -> NativeRPCObjectEncoder {
            let encoder = NativeRPCObjectEncoder(path: codingPath + [PathKey(intValue: count)])
            parent.elements?.append(encoder)
            return encoder
        }
        func encodeNil() { child().encodeNil() }
        func encode<T: Encodable>(_ value: T) throws { try child().encode(value) }
        func nestedContainer<N: CodingKey>(keyedBy type: N.Type) -> KeyedEncodingContainer<N> {
            child().container(keyedBy: type)
        }
        func nestedUnkeyedContainer() -> UnkeyedEncodingContainer { child().unkeyedContainer() }
        func superEncoder() -> Encoder { child() }
    }
}
