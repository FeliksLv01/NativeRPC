package com.nativerpc.example

import com.nativerpc.core.NativeRPCService
import com.nativerpc.core.RPCServiceRegister
import com.nativerpc.dsl.serviceDefinition

@RPCServiceRegister("math")
class MathService : NativeRPCService() {
    override fun definition() = serviceDefinition {
        Function("version") { "1" }
        Function("sum") { a: Int, b: Int -> a + b }
        AsyncFunction<String, String>("echo") { value -> value }
    }
}
