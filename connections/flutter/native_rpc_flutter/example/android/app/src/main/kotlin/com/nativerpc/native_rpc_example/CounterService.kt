package com.nativerpc.native_rpc_example

import com.nativerpc.core.NativeRPCError
import com.nativerpc.core.NativeRPCService
import com.nativerpc.core.RPCServiceRegister
import com.nativerpc.dsl.NativeRPCBinaryCodec.Companion.LONG
import com.nativerpc.dsl.NativeRPCBinaryCodec.Companion.STRING
import com.nativerpc.dsl.NativeRPCBinaryCodec.Companion.UNIT
import com.nativerpc.dsl.serviceDefinition
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.serializer

@Serializable
data class AddParams(val value: Int)

@Serializable
data class SetValueParams(val value: Int)

@Serializable
data class GetValueDelayedParams(val delayMs: Long)

@Serializable
data class AddDelayedParams(val value: Int, val delayMs: Long)

@Serializable
data class DivideByParams(val divisor: Int)

@Serializable
data class MultiplyAsyncParams(val multiplier: Int)

@Serializable
data class RemoteValueResult(val remoteValue: Int, val timestamp: Long)

/**
 * Counter service automatically registered via KSP `@RPCServiceRegister`.
 */
@RPCServiceRegister("counter")
class CounterService : NativeRPCService() {
    private var count: Int = 0

    override fun definition() = serviceDefinition {
        CallerFunction<String>("getVersion", resultSerializer = serializer<String>(), binaryParamsCodec = UNIT, binaryResultCodec = STRING) { "1" }
        Constant("initialValue") { 0 }
        Constant("maxValue") { 1000 }

        Function<Int>("getValue") {
            count
        }

        Function<Long>("increment", binaryParamsCodec = UNIT, binaryResultCodec = LONG) {
            count++
            emit("countChanged", mapOf("count" to count))
            count.toLong()
        }

        Function<Int>("decrement") {
            count--
            emit("countChanged", mapOf("count" to count))
            count
        }

        Function<AddParams, Int>("add") { params ->
            count += params.value
            emit("countChanged", mapOf("count" to count))
            count
        }

        Function<Int>("reset") {
            count = 0
            emit("countChanged", mapOf("count" to count))
            count
        }

        Function<SetValueParams, Int>("setValue") { params ->
            count = params.value
            emit("countChanged", mapOf("count" to count))
            count
        }

        AsyncFunction<GetValueDelayedParams, Int>("getValueDelayed") { params ->
            delay(params.delayMs.coerceAtLeast(0))
            count
        }

        AsyncFunction<Int>("getValueOnMain") {
            count
        }

        AsyncFunction<AddDelayedParams, Int>("addDelayed") { params ->
            delay(params.delayMs.coerceAtLeast(0))
            count += params.value
            emit("countChanged", mapOf("count" to count))
            count
        }

        AsyncFunction<DivideByParams, Int>("divideBy") { params ->
            if (params.divisor == 0) {
                throw NativeRPCError.invalidParams("Cannot divide by zero")
            }
            delay(100)
            count / params.divisor
        }

        AsyncFunction<RemoteValueResult>("fetchRemoteValue") {
            delay(500)
            RemoteValueResult(
                remoteValue = count * 2,
                timestamp = System.currentTimeMillis(),
            )
        }

        AsyncFunction<MultiplyAsyncParams, Int>("multiplyAsync") { params ->
            delay(300)
            count * params.multiplier
        }

        Events("countChanged")

        OnCreate {
            println("[CounterService] Service created")
        }

        OnDestroy {
            println("[CounterService] Service destroyed")
        }
    }
}
