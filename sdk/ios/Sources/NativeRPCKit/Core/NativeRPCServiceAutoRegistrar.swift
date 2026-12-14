/// Serialize scans and test resets. A concurrent caller must wait until all services are published.
enum NativeRPCServiceAutoRegistrar {
    private static let lock = NativeRPCLock()
    private nonisolated(unsafe) static var complete = false

    static func registerAll(in center: NativeRPCServiceCenter) {
        lock.withLock {
            guard !complete else { return }
            for case let service as NativeRPCService.Type in NativeRPCServiceScanner.scan() {
                center.register(service)
            }
            complete = true
        }
    }

    static func resetForTesting(_ clear: () -> Void) {
        lock.withLock {
            clear()
            complete = false
        }
    }
}
