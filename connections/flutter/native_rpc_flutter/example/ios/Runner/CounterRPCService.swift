import Foundation
import NativeRPCKit

#if !targetEnvironment(simulator)
@RPCServiceRegister("counter")
#endif
final class CounterRPCService: NativeRPCService, @unchecked Sendable {
    #if targetEnvironment(simulator)
    override class var serviceName: String { "counter" }
    #endif

    private var count: Int = 0

    @ServiceDefinitionBuilder
    override func definition() -> ServiceDefinitionContainer {
        CallerFunction("getVersion") { "1" }
        Constant("initialValue", 0)

        Function("getValue") { () -> Int in
            self.count
        }

        Function("increment") { () -> Int64 in
            self.count += 1
            self.emit("countChanged", data: ["count": self.count])
            return Int64(self.count)
        }

        Function("decrement") { () -> Int in
            self.count -= 1
            self.emit("countChanged", data: ["count": self.count])
            return self.count
        }

        Function("add") { (params: AddParams) -> Int in
            self.count += params.value
            self.emit("countChanged", data: ["count": self.count])
            return self.count
        }

        Function("addTwo") { (params: AddTwoParams) -> Int in
            self.count += params.a + params.b
            self.emit("countChanged", data: ["count": self.count])
            return self.count
        }

        Function("reset") { () -> Int in
            self.count = 0
            self.emit("countChanged", data: ["count": self.count])
            return self.count
        }

        AsyncFunction("getValueDelayed") { (params: GetValueDelayedParams) async throws -> Int in
            try await Task.sleep(nanoseconds: UInt64(max(0, params.delayMs)) * 1_000_000)
            return self.count
        }

        AsyncFunction("getValueOnMain") { () async throws -> Int in
            self.count
        }

        AsyncFunction("addDelayed") { (params: AddDelayedParams) async throws -> Int in
            try await Task.sleep(nanoseconds: UInt64(max(0, params.delayMs)) * 1_000_000)
            self.count += params.value
            self.emit("countChanged", data: ["count": self.count])
            return self.count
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
