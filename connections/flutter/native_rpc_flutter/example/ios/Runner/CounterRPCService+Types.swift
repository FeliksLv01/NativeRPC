import Foundation

extension CounterRPCService {
    struct AddParams: Codable, Sendable {
        let value: Int
    }

    struct AddTwoParams: Codable, Sendable {
        let a: Int
        let b: Int
    }

    struct GetValueDelayedParams: Codable, Sendable {
        let delayMs: Int
    }

    struct AddDelayedParams: Codable, Sendable {
        let value: Int
        let delayMs: Int
    }

    struct DivideByParams: Codable, Sendable {
        let divisor: Int
    }

    struct MultiplyAsyncParams: Codable, Sendable {
        let multiplier: Int
    }

    struct RemoteValueResult: Codable, Sendable {
        let remoteValue: Int
        let timestamp: Double
    }
}
