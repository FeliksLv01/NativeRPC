//
//  NativeRPCServiceAutoRegistrar.swift
//  NativeRPCKit
//

import Foundation

/// Automatically registers all services marked with `@RPCServiceRegister` macro
/// to `NativeRPCServiceCenter`.
///
/// The registrar scans the Mach-O `__DATA_CONST,__nrpc_service` section to find
/// all services registered at compile time via the `@RPCServiceRegister` macro,
/// then registers them with `NativeRPCServiceCenter.shared`.
enum NativeRPCServiceAutoRegistrar {
    
    private static let lock = NSLock()
    private nonisolated(unsafe) static var hasRegistered = false

    /// Scans and registers all services marked with `@RPCServiceRegister`.
    ///
    /// This method is idempotent and thread-safe — calling it multiple times
    /// after the first successful scan is a no-op until `NativeRPCServiceCenter.reset()`
    /// is invoked in tests.
    static func registerAll() {
        let shouldScan: Bool = lock.withLock {
            if hasRegistered {
                return false
            }
            hasRegistered = true
            return true
        }
        guard shouldScan else { return }

        let serviceTypes = NativeRPCServiceScanner.scan()
        for serviceType in serviceTypes {
            if let serviceClass = serviceType as? NativeRPCService.Type {
                NativeRPCServiceCenter.shared.register(serviceClass)
            }
        }
    }
    
    /// Resets the one-time scan flag (called by `NativeRPCServiceCenter.reset()`).
    static func resetForTesting() {
        lock.withLock {
            hasRegistered = false
        }
    }
}
