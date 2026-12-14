//
//  NativeRPCServiceScanner.swift
//  NativeRPCKit
//

import Foundation
import MachO

/// Function pointer type stored in Mach-O section.
/// Returns the service metatype as UnsafeRawPointer.
private typealias ServiceMetatypeGetter = @convention(c) () -> UnsafeRawPointer

/// Scans the Mach-O `__DATA_CONST,__nrpc_service` section to discover services
/// registered with the `@RPCServiceRegister` macro.
///
/// - Note: Internal implementation detail. Use `NativeRPCServiceCenter.shared.autoScan()` instead.
enum NativeRPCServiceScanner {
    
    /// Scans loaded Mach-O images for registered service types.
    ///
    /// Scans 64-bit images outside the dyld shared cache, including the main
    /// executable, `.debug.dylib`, dynamic frameworks and XCTest bundles.
    ///
    /// - Returns: A deduplicated array of service metatypes
    static func scan() -> [Any.Type] {
        var results: [Any.Type] = []
        var seen = Set<ObjectIdentifier>()
        
        let imageCount = _dyld_image_count()
        for idx in 0..<imageCount {
            guard let rawHeader = _dyld_get_image_header(idx),
                  rawHeader.pointee.magic == MH_MAGIC_64,
                  shouldScanImage(flags: rawHeader.pointee.flags) else { continue }
            let header = UnsafeRawPointer(rawHeader).assumingMemoryBound(to: mach_header_64.self)

            for serviceType in readSection(header: header) {
                let id = ObjectIdentifier(serviceType)
                if seen.insert(id).inserted {
                    results.append(serviceType)
                }
            }
        }
        
        return results
    }
    
    static func shouldScanImage(flags: UInt32) -> Bool {
        // System images in the dyld shared cache cannot contain app service registrations.
        (flags & UInt32(MH_DYLIB_IN_CACHE)) == 0
    }

    // MARK: - Private
    
    private static func readSection(header: UnsafePointer<mach_header_64>) -> [Any.Type] {
        var size: UInt = 0
        guard let sectionData = getsectiondata(header, "__DATA_CONST", "__nrpc_service", &size),
              size > 0 else {
            return []
        }
        
        // Each entry is a raw function pointer
        let itemSize = MemoryLayout<ServiceMetatypeGetter>.stride
        let count = Int(size) / itemSize
        let rawPtr = UnsafeRawPointer(sectionData)
        
        var results: [Any.Type] = []
        results.reserveCapacity(count)
        
        for idx in 0..<count {
            let getter = rawPtr.load(fromByteOffset: idx * itemSize, as: ServiceMetatypeGetter.self)
            let typePtr = getter()
            let serviceType = unsafeBitCast(typePtr, to: Any.Type.self)
            results.append(serviceType)
        }
        
        return results
    }
}
