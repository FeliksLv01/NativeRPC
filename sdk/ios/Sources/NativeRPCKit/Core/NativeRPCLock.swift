import os

/// Keep a stable lock address across Swift exclusivity checks, including on iOS 15.
final class NativeRPCLock: @unchecked Sendable {
    private let storage = os_unfair_lock_t.allocate(capacity: 1)

    init() { storage.initialize(to: os_unfair_lock()) }
    deinit {
        storage.deinitialize(count: 1)
        storage.deallocate()
    }

    @inline(__always)
    func withLock<T>(_ body: () throws -> T) rethrows -> T {
        os_unfair_lock_lock(storage)
        defer { os_unfair_lock_unlock(storage) }
        return try body()
    }
}
