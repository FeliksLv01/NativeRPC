// NativeRPCBinaryCodec.swift
// NativeRPC
//
// Zero-dependency positional binary codec for schema-driven codegen bindings.

import Foundation

// MARK: - Protocols

/// Implemented by generated or custom parameter types that support positional binary decoding.
public protocol NativeRPCBinaryDecodable {
    init(fromBinary reader: inout NativeRPCBinaryReader) throws
}

/// Implemented by generated or custom result types that support positional binary encoding.
public protocol NativeRPCBinaryEncodable {
    func encodeBinary(to writer: NativeRPCBinaryWriter)
}

/// Combined positional binary codec protocol.
public typealias NativeRPCBinaryCodable = NativeRPCBinaryDecodable & NativeRPCBinaryEncodable

// MARK: - Reader

/// Bounds-checked little-endian positional binary reader.
public struct NativeRPCBinaryReader {
    private let base: UnsafePointer<UInt8>?
    public let count: Int
    public private(set) var offset: Int = 0

    public init(buffer: UnsafeRawBufferPointer) {
        self.base = buffer.baseAddress?.assumingMemoryBound(to: UInt8.self)
        self.count = buffer.count
    }

    public init(data: Data) {
        // Only valid while caller keeps `data` alive via `withUnsafeBytes` in helper below.
        self.base = nil
        self.count = data.count
    }

    public static func withData<T>(_ data: Data, _ body: (inout NativeRPCBinaryReader) throws -> T) throws -> T {
        try data.withUnsafeBytes { raw in
            var reader = NativeRPCBinaryReader(buffer: raw)
            return try body(&reader)
        }
    }

    @inline(__always)
    private mutating func ensureAvailable(_ n: Int) throws -> UnsafePointer<UInt8> {
        guard n >= 0, offset + n <= count, let base else {
            throw NativeRPCError.invalidParams("Binary payload truncated: need \(n) bytes at offset \(offset) (total \(count))")
        }
        return base.advanced(by: offset)
    }

    @inline(__always)
    public mutating func readUInt8() throws -> UInt8 {
        let p = try ensureAvailable(1)
        offset += 1
        return p.pointee
    }

    @inline(__always)
    public mutating func readBool() throws -> Bool {
        try readUInt8() != 0
    }

    @inline(__always)
    public mutating func readInt32() throws -> Int32 {
        let p = try ensureAvailable(4)
        var raw: Int32 = 0
        memcpy(&raw, p, 4)
        offset += 4
        return Int32(littleEndian: raw)
    }

    @inline(__always)
    public mutating func readInt64() throws -> Int64 {
        let p = try ensureAvailable(8)
        var raw: Int64 = 0
        memcpy(&raw, p, 8)
        offset += 8
        return Int64(littleEndian: raw)
    }

    @inline(__always)
    public mutating func readDouble() throws -> Double {
        let p = try ensureAvailable(8)
        var bits: UInt64 = 0
        memcpy(&bits, p, 8)
        offset += 8
        return Double(bitPattern: UInt64(littleEndian: bits))
    }

    @inline(__always)
    public mutating func readString() throws -> String {
        let len = Int(try readInt32())
        if len == 0 { return "" }
        let p = try ensureAvailable(len)
        let slice = UnsafeBufferPointer(start: p, count: len)
        offset += len
        return String(decoding: slice, as: UTF8.self)
    }

    @inline(__always)
    public mutating func readBytes() throws -> Data {
        let len = Int(try readInt32())
        if len == 0 { return Data() }
        let p = try ensureAvailable(len)
        let data = Data(bytes: p, count: len)
        offset += len
        return data
    }

    @inline(__always)
    public mutating func readDoubleArray() throws -> [Double] {
        let count = Int(try readInt32())
        if count == 0 { return [] }
        let byteLen = count * 8
        let p = try ensureAvailable(byteLen)
        var result = [Double](repeating: 0, count: count)
        result.withUnsafeMutableBytes { dst in
            if let dstBase = dst.baseAddress {
                memcpy(dstBase, p, byteLen)
            }
        }
        offset += byteLen
        return result
    }

    @inline(__always)
    public mutating func readArray<T>(_ readElement: (inout NativeRPCBinaryReader) throws -> T) throws -> [T] {
        let count = Int(try readInt32())
        if count == 0 { return [] }
        var result: [T] = []
        result.reserveCapacity(count)
        for _ in 0..<count {
            result.append(try readElement(&self))
        }
        return result
    }

    @inline(__always)
    public mutating func readOptional<T>(_ readValue: (inout NativeRPCBinaryReader) throws -> T) throws -> T? {
        guard try readBool() else { return nil }
        return try readValue(&self)
    }
}

// MARK: - Writer

/// Little-endian positional binary writer.
public final class NativeRPCBinaryWriter {
    public private(set) var bytes: [UInt8]
    fileprivate var integerOverflow = false

    static func encodeResult(_ value: any NativeRPCBinaryEncodable) throws -> Data {
        let writer = NativeRPCBinaryWriter()
        value.encodeBinary(to: writer)
        guard !writer.integerOverflow else {
            throw NativeRPCError.internalError("Int result exceeds the 32-bit wire range. Use Int64 / Long.")
        }
        return writer.toData()
    }

    public init(capacity: Int = 128) {
        self.bytes = []
        self.bytes.reserveCapacity(capacity)
    }

    public func toData() -> Data {
        Data(bytes)
    }

    @inline(__always)
    public func writeUInt8(_ value: UInt8) {
        bytes.append(value)
    }

    @inline(__always)
    public func writeBool(_ value: Bool) {
        bytes.append(value ? 1 : 0)
    }

    @inline(__always)
    public func writeInt32(_ value: Int32) {
        var le = value.littleEndian
        withUnsafeBytes(of: &le) { bytes.append(contentsOf: $0) }
    }

    @inline(__always)
    public func writeInt64(_ value: Int64) {
        var le = value.littleEndian
        withUnsafeBytes(of: &le) { bytes.append(contentsOf: $0) }
    }

    @inline(__always)
    public func writeDouble(_ value: Double) {
        var le = value.bitPattern.littleEndian
        withUnsafeBytes(of: &le) { bytes.append(contentsOf: $0) }
    }

    @inline(__always)
    public func writeString(_ value: String) {
        let utf8 = value.utf8
        writeInt32(Int32(utf8.count))
        bytes.append(contentsOf: utf8)
    }

    @inline(__always)
    public func writeBytes(_ value: Data) {
        writeInt32(Int32(value.count))
        bytes.append(contentsOf: value)
    }

    @inline(__always)
    public func writeDoubleArray(_ values: [Double]) {
        writeInt32(Int32(values.count))
        values.withUnsafeBytes { bytes.append(contentsOf: $0) }
    }

    @inline(__always)
    public func writeArray<T>(_ values: [T], _ writeElement: (T, NativeRPCBinaryWriter) -> Void) {
        writeInt32(Int32(values.count))
        for element in values {
            writeElement(element, self)
        }
    }

    @inline(__always)
    public func writeOptional<T>(_ value: T?, _ writeValue: (T, NativeRPCBinaryWriter) -> Void) {
        if let value {
            writeBool(true)
            writeValue(value, self)
        } else {
            writeBool(false)
        }
    }
}

// MARK: - Standard Conformances

extension VoidParams: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self.init()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {}
}

extension VoidResult: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self.init()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {}
}

extension Bool: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = try reader.readBool()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeBool(self)
    }
}

/// Match Kotlin Int on the wire. Use Int64 / Long for wider values.
extension Int: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = Int(try reader.readInt32())
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        guard let value = Int32(exactly: self) else {
            writer.integerOverflow = true
            return
        }
        writer.writeInt32(value)
    }
}

extension Int32: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = try reader.readInt32()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeInt32(self)
    }
}

extension Int64: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = try reader.readInt64()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeInt64(self)
    }
}

extension Double: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = try reader.readDouble()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeDouble(self)
    }
}

extension String: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = try reader.readString()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeString(self)
    }
}

extension Data: NativeRPCBinaryCodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = try reader.readBytes()
    }
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeBytes(self)
    }
}

extension Optional: NativeRPCBinaryDecodable where Wrapped: NativeRPCBinaryDecodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        self = try reader.readOptional { try Wrapped(fromBinary: &$0) }
    }
}

extension Optional: NativeRPCBinaryEncodable where Wrapped: NativeRPCBinaryEncodable {
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeOptional(self) { value, w in value.encodeBinary(to: w) }
    }
}

extension Array: NativeRPCBinaryDecodable where Element: NativeRPCBinaryDecodable {
    public init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        if Element.self == Double.self {
            self = try reader.readDoubleArray() as! [Element]
        } else {
            self = try reader.readArray { try Element(fromBinary: &$0) }
        }
    }
}

extension Array: NativeRPCBinaryEncodable where Element: NativeRPCBinaryEncodable {
    public func encodeBinary(to writer: NativeRPCBinaryWriter) {
        if let doubles = self as? [Double] {
            writer.writeDoubleArray(doubles)
        } else {
            writer.writeArray(self) { element, w in element.encodeBinary(to: w) }
        }
    }
}

public extension NativeRPCBinaryDecodable where Self: RawRepresentable, RawValue == String {
    init(fromBinary reader: inout NativeRPCBinaryReader) throws {
        let raw = try reader.readString()
        guard let value = Self(rawValue: raw) else {
            throw NativeRPCError.invalidParams("Unknown enum value: \(raw)")
        }
        self = value
    }
}

public extension NativeRPCBinaryEncodable where Self: RawRepresentable, RawValue == String {
    func encodeBinary(to writer: NativeRPCBinaryWriter) {
        writer.writeString(rawValue)
    }
}
