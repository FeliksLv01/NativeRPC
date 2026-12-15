import Foundation

/// A cursor over one invocation. Binary values are consumed in declaration order.
private struct Arguments {
    private let values: [Any]
    private var index = 0
    private var reader: NativeRPCBinaryReader?

    init(_ values: [Any], count: Int) throws {
        guard values.count == count else { throw NativeRPCError.invalidParams("Wrong argument count") }
        self.values = values
    }

    init(_ payload: UnsafeRawBufferPointer) {
        values = []
        reader = NativeRPCBinaryReader(buffer: payload)
    }

    mutating func next<T: Decodable>(_ type: T.Type) throws -> T {
        if var binaryReader = reader {
            defer { reader = binaryReader }
            guard let binary = type as? any NativeRPCBinaryDecodable.Type,
                  let value = try binary.init(fromBinary: &binaryReader) as? T else {
                throw NativeRPCError.internalError("Missing binary decoder for \(type)")
            }
            return value
        }
        defer { index += 1 }
        do {
            return try NativeRPCObjectDecoder(value: values[index]).decode(type)
        } catch let error as DecodingError {
            throw NativeRPCError.invalidParams("Argument \(index + 1): \(describeDecodingError(error))")
        }
    }
}

private struct PositionalFunction<R: Encodable>: AnySyncFunction {
    let name: String
    let argumentsCount: Int
    let allowsCallerSync = true
    let requiresMainActor = false
    let invoke: (inout Arguments) throws -> R

    func call(args: [Any]) throws -> Any? {
        var arguments = try Arguments(args, count: argumentsCount)
        return try encodeResult(invoke(&arguments))
    }

    func callBinary(payload: UnsafeRawBufferPointer) throws -> Data? {
        guard R.self is any NativeRPCBinaryEncodable.Type else { return nil }
        var arguments = Arguments(payload)
        guard let result = try invoke(&arguments) as? any NativeRPCBinaryEncodable else { return nil }
        return try NativeRPCBinaryWriter.encodeResult(result)
    }
}

private func arity<each T>(_ types: repeat (each T).Type) -> Int {
    var count = 0
    for _ in repeat each types { count += 1 }
    return count
}

/// A JSON array supplies positional arguments. Objects remain single DTO arguments.
public func Function<A: Decodable, B: Decodable, each P: Decodable, R: Encodable>(
    _ name: String, @_implicitSelfCapture _ body: @escaping @Sendable (A, B, repeat each P) throws -> R
) -> some AnySyncFunction {
    PositionalFunction(name: name, argumentsCount: 2 + arity(repeat (each P).self)) { args in
        try body(args.next(A.self), args.next(B.self), repeat args.next((each P).self))
    }
}

public func Function<A: Decodable, B: Decodable, each P: Decodable>(
    _ name: String, @_implicitSelfCapture _ body: @escaping @Sendable (A, B, repeat each P) throws -> Void
) -> some AnySyncFunction {
    PositionalFunction(name: name, argumentsCount: 2 + arity(repeat (each P).self)) { args in
        try body(args.next(A.self), args.next(B.self), repeat args.next((each P).self))
        return VoidResult()
    }
}

private struct PositionalAsyncFunction<R: Encodable & Sendable>: AnyAsyncFunction, Sendable {
    let name: String
    let argumentsCount: Int
    let requiresMainActor: Bool
    var queue: DispatchQueue? { nil }

    // Decode before hopping to MainActor. Never carry a borrowed binary buffer across await.
    typealias Action = @Sendable () async throws -> R
    let prepare: @Sendable (inout Arguments) throws -> Action

    func call(args: [Any]) async throws -> Any? {
        var arguments = try Arguments(args, count: argumentsCount)
        let action = try prepare(&arguments)
        return try encodeResult(await action())
    }

    func callBinary(payload: Data) async throws -> Data? {
        guard R.self is any NativeRPCBinaryEncodable.Type else { return nil }
        let action = try payload.withUnsafeBytes { raw in
            var arguments = Arguments(raw)
            return try prepare(&arguments)
        }
        guard let result = try await action() as? any NativeRPCBinaryEncodable else { return nil }
        return try NativeRPCBinaryWriter.encodeResult(result)
    }
}

public func AsyncFunction<A: Decodable & Sendable, B: Decodable & Sendable, each P: Decodable & Sendable, R: Encodable & Sendable>(
    _ name: String, @_implicitSelfCapture _ body: @escaping @MainActor @Sendable (A, B, repeat each P) async throws -> R
) -> some AnyAsyncFunction {
    PositionalAsyncFunction(name: name, argumentsCount: 2 + arity(repeat (each P).self), requiresMainActor: true) { args in
        let a = try args.next(A.self)
        let b = try args.next(B.self)
        let rest = (repeat try args.next((each P).self))
        return { try await body(a, b, repeat each rest) }
    }
}

public func AsyncFunction<A: Decodable & Sendable, B: Decodable & Sendable, each P: Decodable & Sendable>(
    _ name: String, @_implicitSelfCapture _ body: @escaping @MainActor @Sendable (A, B, repeat each P) async throws -> Void
) -> some AnyAsyncFunction {
    PositionalAsyncFunction(name: name, argumentsCount: 2 + arity(repeat (each P).self), requiresMainActor: true) { args in
        let a = try args.next(A.self)
        let b = try args.next(B.self)
        let rest = (repeat try args.next((each P).self))
        return {
            try await body(a, b, repeat each rest)
            return VoidResult()
        }
    }
}

public func BackgroundAsyncFunction<A: Decodable & Sendable, B: Decodable & Sendable, each P: Decodable & Sendable, R: Encodable & Sendable>(
    _ name: String, @_implicitSelfCapture _ body: @escaping @Sendable (A, B, repeat each P) async throws -> R
) -> some AnyAsyncFunction {
    PositionalAsyncFunction(name: name, argumentsCount: 2 + arity(repeat (each P).self), requiresMainActor: false) { args in
        let a = try args.next(A.self)
        let b = try args.next(B.self)
        let rest = (repeat try args.next((each P).self))
        return { try await body(a, b, repeat each rest) }
    }
}

public func BackgroundAsyncFunction<A: Decodable & Sendable, B: Decodable & Sendable, each P: Decodable & Sendable>(
    _ name: String, @_implicitSelfCapture _ body: @escaping @Sendable (A, B, repeat each P) async throws -> Void
) -> some AnyAsyncFunction {
    PositionalAsyncFunction(name: name, argumentsCount: 2 + arity(repeat (each P).self), requiresMainActor: false) { args in
        let a = try args.next(A.self)
        let b = try args.next(B.self)
        let rest = (repeat try args.next((each P).self))
        return {
            try await body(a, b, repeat each rest)
            return VoidResult()
        }
    }
}
