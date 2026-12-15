import Foundation

@attached(memberAttribute)
@attached(member, names: named(serviceName), named(init), named(_nrpc_service_item))
@attached(peer, names: prefixed(__nrpc_service_getter_))
public macro RPCServiceRegister(_ name: String) = #externalMacro(module: "NativeRPCKitMacros", type: "RPCServiceRegisterMacro")
