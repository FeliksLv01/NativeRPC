import SwiftSyntaxMacros
import SwiftSyntaxMacrosTestSupport
import XCTest
import NativeRPCKitMacros

final class NativeRPCKitMacrosTests: XCTestCase {
    private let testMacros: [String: Macro.Type] = [
        "RPCServiceRegister": RPCServiceRegisterMacro.self,
    ]
    
    func testInternalServiceExpansion() {
        assertMacroExpansion(
            """
            @RPCServiceRegister("counter")
            final class CounterService: NativeRPCService {
                override func definition() -> ServiceDefinition {
                    Events("countChanged")
                }
            }
            """,
            expandedSource: """
            final class CounterService: NativeRPCService {
                @ServiceDefinitionBuilder
                override func definition() -> ServiceDefinition {
                    Events("countChanged")
                }

                override class var serviceName: String {
                    "counter"
                }

                required init(context: NativeRPCContext) {
                    super.init(context: context)
                }

                @used
                @section("__DATA_CONST,__nrpc_service")
                private static let _nrpc_service_item: @convention(c) () -> UnsafeRawPointer = __nrpc_service_getter_CounterService
            }

            @_cdecl("__nrpc_service_getter_CounterService")
            public func __nrpc_service_getter_CounterService() -> UnsafeRawPointer {
                unsafeBitCast(CounterService.self, to: UnsafeRawPointer.self)
            }
            """,
            macros: testMacros
        )
    }
    
    func testPublicServiceWithCustomInitSkipsGeneratedInit() {
        assertMacroExpansion(
            """
            @RPCServiceRegister("profile")
            public final class ProfileService: NativeRPCService {
                public required init(context: NativeRPCContext) {
                    super.init(context: context)
                }

                public override func definition() -> ServiceDefinition {
                    ProfileRPCBinding.definition(self)
                }
            }
            """,
            expandedSource: """
            public final class ProfileService: NativeRPCService {
                public required init(context: NativeRPCContext) {
                    super.init(context: context)
                }

                public override func definition() -> ServiceDefinition {
                    ProfileRPCBinding.definition(self)
                }

                public override class var serviceName: String {
                    "profile"
                }

                @used
                @section("__DATA_CONST,__nrpc_service")
                private static let _nrpc_service_item: @convention(c) () -> UnsafeRawPointer = __nrpc_service_getter_ProfileService
            }

            @_cdecl("__nrpc_service_getter_ProfileService")
            public func __nrpc_service_getter_ProfileService() -> UnsafeRawPointer {
                unsafeBitCast(ProfileService.self, to: UnsafeRawPointer.self)
            }
            """,
            macros: testMacros
        )
    }
    
    func testRejectsBlankServiceIdentifier() {
        let diagnostic = DiagnosticSpec(
            message: "@RPCServiceRegister requires a non-blank service name string literal.",
            line: 1, column: 1
        )
        assertMacroExpansion(
            """
            @RPCServiceRegister("  ")
            final class Counter: NativeRPCService {
            }
            """,
            expandedSource: """
            final class Counter: NativeRPCService {
            }
            """,
            diagnostics: [diagnostic, diagnostic],
            macros: testMacros
        )
    }

    func testRejectsStruct() {
        assertMacroExpansion(
            """
            @RPCServiceRegister("bad")
            struct BadService: NativeRPCService {
            }
            """,
            expandedSource: """
            struct BadService: NativeRPCService {
            }
            """,
            diagnostics: [
                DiagnosticSpec(message: "@RPCServiceRegister can only be applied to a class.", line: 1, column: 1),
                DiagnosticSpec(message: "@RPCServiceRegister can only be applied to a class.", line: 1, column: 1),
            ],
            macros: testMacros
        )
    }
    
    func testRejectsMissingInheritance() {
        assertMacroExpansion(
            """
            @RPCServiceRegister("bad")
            final class BadService {
            }
            """,
            expandedSource: """
            final class BadService {
            }
            """,
            diagnostics: [
                DiagnosticSpec(message: "@RPCServiceRegister requires the class to have an inheritance clause.", line: 1, column: 1),
                DiagnosticSpec(message: "@RPCServiceRegister requires the class to have an inheritance clause.", line: 1, column: 1),
            ],
            macros: testMacros
        )
    }
}
