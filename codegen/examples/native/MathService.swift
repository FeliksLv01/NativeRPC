import NativeRPCKit

@RPCServiceRegister("math")
final class MathService: NativeRPCService {
    override func definition() -> ServiceDefinition {
        Function("version") { "1" }
        Function("sum") { (a: Int32, b: Int32) in a + b }
        AsyncFunction("echo") { (value: String) async -> String in value }
    }
}
