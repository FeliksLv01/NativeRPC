import SwiftCompilerPlugin
import SwiftSyntax
import SwiftSyntaxBuilder
import SwiftSyntaxMacros

public struct RPCServiceRegisterMacro: MemberMacro, PeerMacro {

    // MARK: - MemberMacro

    public static func expansion(
        of node: AttributeSyntax,
        providingMembersOf declaration: some DeclGroupSyntax,
        in context: some MacroExpansionContext
    ) throws -> [DeclSyntax] {
        let (classDecl, serviceName) = try validate(node: node, declaration: declaration)
        let className = classDecl.name.text
        let accessPrefix = publicAccessPrefix(for: classDecl)

        var members: [DeclSyntax] = [
            """
            \(raw: accessPrefix)override class var serviceName: String {
                "\(raw: serviceName)"
            }
            """
        ]

        if !hasContextInitializer(in: classDecl) {
            members.append(
                """
                \(raw: accessPrefix)required init(context: NativeRPCContext) {
                    super.init(context: context)
                }
                """
            )
        }

        members.append(
            """
            @used
            @section("__DATA_CONST,__nrpc_service")
            private static let _nrpc_service_item: @convention(c) () -> UnsafeRawPointer = __nrpc_service_getter_\(raw: className)
            """
        )

        return members
    }

    // MARK: - PeerMacro

    public static func expansion(
        of node: AttributeSyntax,
        providingPeersOf declaration: some DeclSyntaxProtocol,
        in context: some MacroExpansionContext
    ) throws -> [DeclSyntax] {
        guard let declGroup = declaration.asProtocol(DeclGroupSyntax.self) else {
            throw RPCServiceRegisterMacroError.notAClass
        }
        let (classDecl, _) = try validate(node: node, declaration: declGroup)
        let className = classDecl.name.text

        return [
            """
            @_cdecl("__nrpc_service_getter_\(raw: className)")
            public func __nrpc_service_getter_\(raw: className)() -> UnsafeRawPointer {
                unsafeBitCast(\(raw: className).self, to: UnsafeRawPointer.self)
            }
            """
        ]
    }

    // MARK: - Validation & Helpers

    private static func validate(
        node: AttributeSyntax,
        declaration: some DeclGroupSyntax
    ) throws -> (ClassDeclSyntax, String) {
        guard let classDecl = declaration.as(ClassDeclSyntax.self) else {
            throw RPCServiceRegisterMacroError.notAClass
        }

        guard let inheritanceClause = classDecl.inheritanceClause else {
            throw RPCServiceRegisterMacroError.missingInheritance
        }

        let hasConformance = inheritanceClause.inheritedTypes.contains { inherited in
            if let identifierType = inherited.type.as(IdentifierTypeSyntax.self) {
                let name = identifierType.name.text
                return name == "NativeRPCService" || name == "NativeRPCServiceRegistrable"
            }
            if let memberType = inherited.type.as(MemberTypeSyntax.self) {
                let name = memberType.name.text
                return name == "NativeRPCService" || name == "NativeRPCServiceRegistrable"
            }
            return false
        }

        if !hasConformance {
            throw RPCServiceRegisterMacroError.missingNativeRPCServiceConformance
        }

        guard case .argumentList(let arguments) = node.arguments,
              let firstArg = arguments.first,
              let stringLiteral = firstArg.expression.as(StringLiteralExprSyntax.self),
              stringLiteral.segments.count == 1,
              let segment = stringLiteral.segments.first?.as(StringSegmentSyntax.self),
              !segment.content.text.isEmpty else {
            throw RPCServiceRegisterMacroError.missingServiceName
        }

        return (classDecl, segment.content.text)
    }

    private static func publicAccessPrefix(for classDecl: ClassDeclSyntax) -> String {
        let isPublicOrOpen = classDecl.modifiers.contains { modifier in
            switch modifier.name.tokenKind {
            case .keyword(.public), .keyword(.open):
                return true
            default:
                return false
            }
        }
        return isPublicOrOpen ? "public " : ""
    }

    private static func hasContextInitializer(in classDecl: ClassDeclSyntax) -> Bool {
        for member in classDecl.memberBlock.members {
            guard let initDecl = member.decl.as(InitializerDeclSyntax.self) else { continue }
            let params = initDecl.signature.parameterClause.parameters
            if params.count == 1,
               let firstParam = params.first,
               firstParam.firstName.text == "context" {
                return true
            }
        }
        return false
    }
}

// MARK: - Errors

enum RPCServiceRegisterMacroError: Error, CustomStringConvertible {
    case notAClass
    case missingInheritance
    case missingNativeRPCServiceConformance
    case missingServiceName

    var description: String {
        switch self {
        case .notAClass:
            return "@RPCServiceRegister can only be applied to a class."
        case .missingInheritance:
            return "@RPCServiceRegister requires the class to have an inheritance clause."
        case .missingNativeRPCServiceConformance:
            return "@RPCServiceRegister requires the class to inherit from NativeRPCService or conform to NativeRPCServiceRegistrable."
        case .missingServiceName:
            return "@RPCServiceRegister requires a service name argument, e.g. @RPCServiceRegister(\"counter\")."
        }
    }
}
