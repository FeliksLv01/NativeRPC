import Foundation
import NativeRPCKit

#if !targetEnvironment(simulator)
@RPCServiceRegister("counter")
#endif
final class CounterRPCService: NativeRPCService, @unchecked Sendable {
    #if targetEnvironment(simulator)
    override class var serviceName: String { "counter" }
    #endif

    private let lock = NSLock()
    private var value = 0
    private var count: Int { lock.withLock { value } }

    private func update(_ transform: (Int) -> Int) -> Int {
        let next = lock.withLock {
            value = transform(value)
            return value
        }
        emit("countChanged", data: ["count": next])
        return next
    }

    #if targetEnvironment(simulator)
    @ServiceDefinitionBuilder
    #endif
    override func definition() -> ServiceDefinition {
        Function("getVersion") { "1" }
        Function("sum") { (a: Int32, b: Int32) in Int64(a) + Int64(b) }
        Constant("initialValue", 0)

        Function("getValue") { self.count }
        Function("increment") { Int64(self.update { $0 + 1 }) }
        Function("decrement") { self.update { $0 - 1 } }
        Function("add") { (params: AddParams) in self.update { $0 + params.value } }
        Function("addTwo") { (params: AddTwoParams) in self.update { $0 + params.a + params.b } }
        Function("reset") { self.update { _ in 0 } }

        AsyncFunction("getValueDelayed") { (params: GetValueDelayedParams) async throws -> Int in
            try await Task.sleep(nanoseconds: UInt64(max(0, params.delayMs)) * 1_000_000)
            return self.count
        }

        AsyncFunction("getValueOnMain") { () async throws -> Int in
            self.count
        }

        AsyncFunction("addDelayed") { (params: AddDelayedParams) async throws -> Int in
            try await Task.sleep(nanoseconds: UInt64(max(0, params.delayMs)) * 1_000_000)
            return self.update { $0 + params.value }
        }

        AsyncFunction("divideBy") { (params: DivideByParams) async throws -> Int in
            guard params.divisor != 0 else {
                throw NativeRPCError.invalidParams("Cannot divide by zero")
            }
            try await Task.sleep(nanoseconds: 100_000_000)
            return self.count / params.divisor
        }

        AsyncFunction("fetchRemoteValue") { () async throws -> RemoteValueResult in
            try await Task.sleep(nanoseconds: 500_000_000)
            return RemoteValueResult(
                remoteValue: self.count * 2,
                timestamp: Date().timeIntervalSince1970 * 1000
            )
        }

        AsyncFunction("multiplyAsync") { (params: MultiplyAsyncParams) async throws -> Int in
            try await Task.sleep(nanoseconds: 300_000_000)
            return self.count * params.multiplier
        }

        Events("countChanged")

        OnCreate {
            NativeRPCLog.info("[CounterRPCService] created")
        }

        OnDestroy {
            NativeRPCLog.info("[CounterRPCService] destroyed")
        }
    }
}
