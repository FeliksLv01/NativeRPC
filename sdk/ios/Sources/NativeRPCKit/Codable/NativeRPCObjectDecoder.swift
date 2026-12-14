import CoreFoundation
import Foundation

// Only string leaves can be cast through Foundation collections without NSNumber coercions.
protocol StringTree {}
extension String: StringTree {}
extension Array: StringTree where Element: StringTree {}
extension Dictionary: StringTree where Key == String, Value: StringTree {}

/// Decodes the JSON object already produced by the transport without writing it back to JSON.
struct NativeRPCObjectDecoder: Decoder, SingleValueDecodingContainer {
    let value: Any
    var codingPath: [CodingKey] = []
    var userInfo: [CodingUserInfoKey: Any] { [:] }

    func container<Key: CodingKey>(keyedBy type: Key.Type) throws -> KeyedDecodingContainer<Key> {
        guard let object = value as? [String: Any] else { throw mismatch([String: Any].self) }
        return KeyedDecodingContainer(Keyed<Key>(object: object, codingPath: codingPath))
    }

    func unkeyedContainer() throws -> UnkeyedDecodingContainer {
        guard let array = value as? [Any] else { throw mismatch([Any].self) }
        return Unkeyed(array: array, codingPath: codingPath)
    }

    func singleValueContainer() -> SingleValueDecodingContainer { self }
    func decodeNil() -> Bool { value is NSNull }

    private func mismatch(_ type: Any.Type) -> DecodingError {
        let context = DecodingError.Context(codingPath: codingPath, debugDescription: "Expected \(type)")
        return decodeNil() ? .valueNotFound(type, context) : .typeMismatch(type, context)
    }

    func decode(_ type: String.Type) throws -> String {
        guard let text = value as? String else { throw mismatch(type) }
        return text
    }

    func decode(_ type: Bool.Type) throws -> Bool {
        guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { throw mismatch(type) }
        return number.boolValue
    }

    private func number<T>(_ type: T.Type) throws -> NSNumber {
        guard let number = value as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID() else { throw mismatch(type) }
        return number
    }

    private func integer<T: FixedWidthInteger & Decodable>(_ type: T.Type) throws -> T {
        let number = try number(type)
        if let exact = number as? T, !(number is NSDecimalNumber) { return exact }
        return try foundation(type)
    }

    func decode(_ type: Int.Type) throws -> Int { try integer(type) }
    func decode(_ type: Int8.Type) throws -> Int8 { try integer(type) }
    func decode(_ type: Int16.Type) throws -> Int16 { try integer(type) }
    func decode(_ type: Int32.Type) throws -> Int32 { try integer(type) }
    func decode(_ type: Int64.Type) throws -> Int64 { try integer(type) }
    func decode(_ type: UInt.Type) throws -> UInt { try integer(type) }
    func decode(_ type: UInt8.Type) throws -> UInt8 { try integer(type) }
    func decode(_ type: UInt16.Type) throws -> UInt16 { try integer(type) }
    func decode(_ type: UInt32.Type) throws -> UInt32 { try integer(type) }
    func decode(_ type: UInt64.Type) throws -> UInt64 { try integer(type) }

    func decode(_ type: Double.Type) throws -> Double {
        let result = try number(type).doubleValue
        guard result.isFinite else { throw mismatch(type) }
        return result
    }

    func decode(_ type: Float.Type) throws -> Float {
        let result = try number(type).floatValue
        guard result.isFinite else { throw mismatch(type) }
        return result
    }

    func decode<T: Decodable>(_ type: T.Type) throws -> T {
        if type is StringTree.Type, let typed = value as? T { return typed }
        // JSONDecoder has special representations for these types beyond their Decodable implementation.
        if type == Data.self || type == Date.self || type == URL.self || type == Decimal.self {
            return try foundation(type)
        }
        return try T(from: self)
    }

    private func foundation<T: Decodable>(_ type: T.Type) throws -> T {
        let data = try JSONSerialization.data(withJSONObject: value, options: .fragmentsAllowed)
        // Preserve the containing field in invalidParams errors for nested Foundation values.
        do {
            return try JSONDecoder().decode(type, from: data)
        } catch DecodingError.typeMismatch, DecodingError.valueNotFound {
            throw mismatch(type)
        } catch DecodingError.dataCorrupted(let context) {
            throw DecodingError.dataCorrupted(.init(codingPath: codingPath, debugDescription: context.debugDescription))
        }
    }

    private struct Keyed<Key: CodingKey>: KeyedDecodingContainerProtocol {
        let object: [String: Any]
        let codingPath: [CodingKey]
        var allKeys: [Key] { object.keys.compactMap(Key.init(stringValue:)) }
        func contains(_ key: Key) -> Bool { object[key.stringValue] != nil }

        private func child(_ key: Key) throws -> NativeRPCObjectDecoder {
            guard let value = object[key.stringValue] else {
                throw DecodingError.keyNotFound(key, .init(codingPath: codingPath, debugDescription: "Missing key"))
            }
            return NativeRPCObjectDecoder(value: value, codingPath: codingPath + [key])
        }

        func decodeNil(forKey key: Key) throws -> Bool { try child(key).decodeNil() }
        func decode<T: Decodable>(_ type: T.Type, forKey key: Key) throws -> T { try child(key).decode(type) }
        func nestedContainer<N: CodingKey>(keyedBy type: N.Type, forKey key: Key) throws -> KeyedDecodingContainer<N> {
            try child(key).container(keyedBy: type)
        }
        func nestedUnkeyedContainer(forKey key: Key) throws -> UnkeyedDecodingContainer { try child(key).unkeyedContainer() }
        func superDecoder() -> Decoder {
            NativeRPCObjectDecoder(value: object["super"] ?? NSNull(), codingPath: codingPath + [PathKey(stringValue: "super")])
        }
        func superDecoder(forKey key: Key) -> Decoder {
            NativeRPCObjectDecoder(value: object[key.stringValue] ?? NSNull(), codingPath: codingPath + [key])
        }
    }

    private struct Unkeyed: UnkeyedDecodingContainer {
        let array: [Any]
        let codingPath: [CodingKey]
        var currentIndex = 0
        var count: Int? { array.count }
        var isAtEnd: Bool { currentIndex == array.count }

        private mutating func next<T>(_ read: (NativeRPCObjectDecoder) throws -> T) throws -> T {
            let path = codingPath + [PathKey(intValue: currentIndex)]
            guard !isAtEnd else {
                throw DecodingError.valueNotFound(T.self, .init(codingPath: path, debugDescription: "End of array"))
            }
            let result = try read(NativeRPCObjectDecoder(value: array[currentIndex], codingPath: path))
            currentIndex += 1
            return result
        }

        mutating func decodeNil() throws -> Bool {
            if !isAtEnd && !(array[currentIndex] is NSNull) { return false }
            return try next { $0.decodeNil() }
        }
        mutating func decode<T: Decodable>(_ type: T.Type) throws -> T { try next { try $0.decode(type) } }
        mutating func nestedContainer<N: CodingKey>(keyedBy type: N.Type) throws -> KeyedDecodingContainer<N> {
            try next { try $0.container(keyedBy: type) }
        }
        mutating func nestedUnkeyedContainer() throws -> UnkeyedDecodingContainer { try next { try $0.unkeyedContainer() } }
        mutating func superDecoder() throws -> Decoder { try next { $0 } }
    }
}

struct PathKey: CodingKey {
    let stringValue: String
    let intValue: Int?
    init(stringValue: String) {
        self.stringValue = stringValue
        intValue = nil
    }
    init(intValue: Int) {
        self.intValue = intValue
        stringValue = "Index \(intValue)"
    }
}
